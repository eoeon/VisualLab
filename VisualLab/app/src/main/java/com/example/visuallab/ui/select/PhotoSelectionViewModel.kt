package com.example.visuallab.ui.select

import android.net.Uri
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import com.example.visuallab.analysis.PhotoException
import com.example.visuallab.analysis.PhotoFailure
import com.example.visuallab.data.AnalyzedPhoto
import com.example.visuallab.data.PhotoRepository
import com.example.visuallab.domain.CarouselChoice
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import java.io.FileNotFoundException

sealed interface PhotoState {
    data object Waiting : PhotoState
    data object Analyzing : PhotoState
    data class Ready(val result: AnalyzedPhoto) : PhotoState
    data class Failed(val reason: PhotoFailure) : PhotoState
}

data class SelectedPhoto(val uri: Uri, val state: PhotoState = PhotoState.Waiting)
data class ComposeSelection(val ordered: List<Uri>, val goal: String)
data class PhotoSelection(
    val photos: List<SelectedPhoto> = emptyList(),
    val current: Int = 0,
    val reference: Int? = null,
    val choice: CarouselChoice<Uri> = CarouselChoice(),
    val committed: ComposeSelection? = null,
    val orderHint: List<Uri> = emptyList(),
    val preferImported: Boolean = true
) {
    fun ordered(): List<Uri>? = choice.ordered(
        orderHint + photos.map { it.uri },
        photos.filter { it.state is PhotoState.Ready }.mapTo(mutableSetOf()) { it.uri }
    )
}

class PhotoSelectionViewModel(private val photos: PhotoRepository) : ViewModel() {
    private val selection = MutableStateFlow(PhotoSelection())
    val state = selection.asStateFlow()
    private var batch: Job? = null
    private var accessCheck: Job? = null

    fun select(uris: List<Uri>) {
        // An empty result from the picker is cancel and preserves the current work.
        if (uris.isEmpty()) return
        batch?.cancel()
        accessCheck?.cancel()
        selection.value = PhotoSelection(uris.distinct().take(LIMIT).map { SelectedPhoto(it) })
        start()
    }

    fun focus(index: Int) {
        selection.update { if (index in it.photos.indices) it.copy(current = index) else it }
    }

    fun retry(index: Int) {
        val status = selection.value.photos.getOrNull(index)?.state
        if (status !is PhotoState.Failed &&
            (status as? PhotoState.Ready)?.result?.faces != com.example.visuallab.analysis.FaceResult.Failed) return
        replace(index, PhotoState.Waiting)
        start()
    }

    fun toggleReference() {
        selection.update { current ->
            if (current.photos.getOrNull(current.current)?.state !is PhotoState.Ready) current
            else current.copy(reference = current.current.takeUnless { it == current.reference })
        }
    }

    fun referenceSource(imported: Boolean) {
        selection.update { it.copy(preferImported = imported) }
    }

    fun include(uri: Uri) = editChoice(uri) { toggle(uri) }

    fun cover(uri: Uri) = editChoice(uri) { chooseCover(uri) }

    private fun editChoice(uri: Uri, change: CarouselChoice<Uri>.() -> CarouselChoice<Uri>) {
        selection.update { current ->
            val photo = current.photos.firstOrNull { it.uri == uri }
            if (photo?.state is PhotoState.Ready || uri in current.choice.included) {
                current.copy(choice = current.choice.change(), committed = null)
            } else current
        }
    }

    fun confirm(goal: String): Boolean {
        val current = selection.value
        val order = current.ordered() ?: return false
        selection.value = current.copy(committed = ComposeSelection(order, goal), orderHint = order)
        return true
    }

    fun replaceFailed(index: Int, uri: Uri) {
        val current = selection.value
        val failed = current.photos.getOrNull(index) ?: return
        if (failed.state !is PhotoState.Failed || current.photos.any { it.uri == uri && it != failed }) return
        val updated = current.photos.toMutableList()
        updated[index] = SelectedPhoto(uri)
        val choice = current.choice
        selection.value = current.copy(photos = updated, committed = null,
            choice = choice.copy(included = choice.included - failed.uri,
                cover = choice.cover.takeUnless { it == failed.uri }),
            orderHint = current.orderHint.map { if (it == failed.uri) uri else it })
        start()
    }

    fun syncEditedOrder(uris: List<Uri>) {
        selection.update { current ->
            val committed = current.committed ?: return@update current
            if (uris == committed.ordered || uris.size != committed.ordered.size ||
                uris.toSet() != committed.ordered.toSet()) return@update current
            current.copy(choice = current.choice.chooseCover(uris.first()), orderHint = uris,
                committed = committed.copy(ordered = uris))
        }
    }

    fun recheckAccess() {
        accessCheck?.cancel()
        accessCheck = viewModelScope.launch {
            selection.value.photos.forEachIndexed { index, photo ->
                if (photo.state is PhotoState.Ready && !photos.canRead(photo.uri) &&
                    selection.value.photos.getOrNull(index) == photo) {
                    replace(index, PhotoState.Failed(PhotoFailure.ACCESS))
                }
            }
        }
    }

    private fun start() {
        if (batch?.isActive == true) return
        batch = viewModelScope.launch {
            while (true) {
                val items = selection.value.photos
                val next = items.indexOfFirst { it.state == PhotoState.Waiting }
                if (next < 0) break
                replace(next, PhotoState.Analyzing)
                val outcome = try {
                    PhotoState.Ready(photos.analyze(items[next].uri))
                } catch (e: CancellationException) {
                    throw e
                } catch (e: PhotoException) {
                    PhotoState.Failed(e.failure)
                } catch (_: SecurityException) {
                    PhotoState.Failed(PhotoFailure.ACCESS)
                } catch (_: FileNotFoundException) {
                    PhotoState.Failed(PhotoFailure.ACCESS)
                } catch (_: java.io.IOException) {
                    PhotoState.Failed(PhotoFailure.FORMAT)
                } catch (_: Exception) {
                    PhotoState.Failed(PhotoFailure.ANALYSIS)
                }
                ensureActive()
                replace(next, outcome)
            }
        }
    }

    private fun replace(index: Int, status: PhotoState) {
        selection.update { current ->
            val updated = current.copy(photos = current.photos.mapIndexed { i, photo ->
                if (i == index) photo.copy(state = status) else photo
            })
            if (updated.committed != null && updated.ordered() == null) updated.copy(committed = null)
            else updated
        }
    }

    companion object {
        const val LIMIT = 12
        fun factory(repository: PhotoRepository): ViewModelProvider.Factory =
            viewModelFactory { initializer { PhotoSelectionViewModel(repository) } }
    }
}
