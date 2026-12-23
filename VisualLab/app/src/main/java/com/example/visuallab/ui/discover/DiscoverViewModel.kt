package com.example.visuallab.ui.discover

import android.content.ContentResolver
import android.net.Uri
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import com.example.visuallab.data.AnalyzedPhoto
import com.example.visuallab.data.InsightRepository
import com.example.visuallab.data.PhotoRepository
import com.example.visuallab.data.source.*
import com.example.visuallab.domain.CohortFilter
import com.example.visuallab.domain.PostContext
import com.example.visuallab.domain.DiscoverMode
import com.example.visuallab.domain.DisplayUnit
import com.example.visuallab.domain.TrendFeature
import com.example.visuallab.analysis.FaceResult
import com.example.visuallab.analysis.PhotoException
import com.example.visuallab.analysis.PhotoFailure
import com.example.visuallab.analysis.Similarity
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import com.example.visuallab.data.LinkError
import com.example.visuallab.domain.SequenceEngine
import com.example.visuallab.domain.SequencePhoto
import com.example.visuallab.domain.SequenceSlot
import java.util.UUID
import java.time.Instant
import com.example.visuallab.analysis.SlideCandidate
import com.example.visuallab.domain.ReviewedSlide
import com.example.visuallab.domain.SlideObservation
import com.example.visuallab.domain.confirm

data class OrderedPhotos(val slots: Map<Int, Uri> = emptyMap(), val confirmed: Boolean = false) {
    fun put(index: Int, uri: Uri, size: Int): OrderedPhotos {
        require(index in 0 until size)
        return copy(slots = slots + (index to uri), confirmed = false)
    }

    fun confirm(size: Int): OrderedPhotos? =
        if (size > 0 && slots.keys == (0 until size).toSet()) copy(confirmed = true) else null
}

data class DiscoverSession(
    val snapshot: SnapshotV1? = null,
    val photos: Map<UUID, OrderedPhotos> = emptyMap(),
    val expired: Boolean = false,
    val cleared: Boolean = false,
    val filter: CohortFilter = CohortFilter(),
    val unit: DisplayUnit = DisplayUnit.COUNT,
    val references: List<UUID> = emptyList(),
    val processed: Set<Uri> = emptySet(),
    val failedImages: Set<Uri> = emptySet(),
    val selectedReference: UUID? = null,
    val postContexts: Map<UUID, PostContext> = emptyMap(),
    val seriesNames: Map<UUID, String> = emptyMap(),
    val mode: DiscoverMode = DiscoverMode.HISTORY,
    val slideObservations: Map<UUID, Map<Instant, SlideObservation>> = emptyMap(),
    val referenceSlides: Map<UUID, Int> = emptyMap()
) {
    fun withPostContexts(bundle: SnapshotV1) = bundle.copy(parents = bundle.parents.map { parent ->
        postContexts[parent.parentKey]?.applyTo(parent) ?: parent
    })
}

enum class ReferenceFailure(val label: String) {
    ACCESS("사진에 접근할 수 없습니다."),
    DOWNLOAD("사진 다운로드 실패"),
    DECODE("사진 디코딩 실패"),
    ANALYSIS("사진 분석 실패")
}
sealed interface ReferencePhoto {
    data object Loading : ReferencePhoto
    data class Ready(val analysis: AnalyzedPhoto) : ReferencePhoto
    data class Failed(val reason: ReferenceFailure) : ReferencePhoto
}

// User-confirmed positional mapping is session-only and independent of API response order.
class DiscoverViewModel(
    private val insights: InsightRepository,
    private val repositoryFactory: () -> PhotoRepository
) : ViewModel() {
    private var analysisRepository: PhotoRepository? = null
    private var photoScope: CoroutineScope? = null
    private val gate = Mutex()
    private val remoteFailures = mutableMapOf<Uri, ReferencePhoto.Failed>()
    private val previews = object : android.util.LruCache<Uri, AnalyzedPhoto>(18 * 1024 * 1024) {
        override fun sizeOf(key: Uri, value: AnalyzedPhoto) = value.preview.allocationByteCount + 4096
    }
    private val mutableState = MutableStateFlow(DiscoverSession())
    val state = mutableState.asStateFlow()

    init {
        viewModelScope.launch {
            insights.session.collect { next ->
                val previous = mutableState.value.snapshot
                if (next != null && previous?.bundleKey == next.bundleKey) {
                    // A validated append keeps session-owned photos, labels, and selection.
                    mutableState.update { it.copy(snapshot = next) }
                    continueSessionPhotos(next, next.parents.drop(previous.parents.size))
                    return@collect
                }
                clearPhotoSession()
                analysisRepository = if (next == null) null else repositoryFactory()
                if (next != null) {
                    photoScope = CoroutineScope(viewModelScope.coroutineContext +
                        SupervisorJob(viewModelScope.coroutineContext[Job]))
                }
                val ended = next == null && previous != null
                val expired = ended && insights.expired
                val mapping = if (next != null && next.transport == Transport.OAUTH && insights.remote?.images == true)
                    next.parents.associate { parent ->
                        parent.parentKey to OrderedPhotos(parent.children.filter { it.mediaType == MediaType.IMAGE }
                            .associate { it.responsePosition to Uri.parse("vlimage://${next.bundleKey}/${it.childKey}") })
                    } else emptyMap()
                mutableState.value = DiscoverSession(next, photos = mapping, expired = expired, cleared = ended && !expired)
                if (next != null && mapping.isNotEmpty()) {
                    val queue = mapping.values.flatMap { it.slots.toSortedMap().values }
                    photoScope?.launch { queue.forEach { analyze(next.bundleKey, it) } }
                }
            }
        }
    }

    private fun continueSessionPhotos(bundle: SnapshotV1, parents: List<Parent>) {
        if (insights.remote?.images != true) return
        val mapping = parents.associate { parent ->
            parent.parentKey to OrderedPhotos(parent.children.filter { it.mediaType == MediaType.IMAGE }
                .associate { it.responsePosition to Uri.parse("vlimage://${bundle.bundleKey}/${it.childKey}") })
        }
        mutableState.update { it.copy(photos = it.photos + mapping) }
        photoScope?.launch {
            mapping.values.flatMap { it.slots.toSortedMap().values }.forEach { analyze(bundle.bundleKey, it) }
        }
    }

    private fun clearPhotoSession() {
        photoScope?.cancel()
        photoScope = null
        previews.evictAll()
        remoteFailures.clear()
        analysisRepository?.closeSession()
        analysisRepository = null
    }

    override fun onCleared() {
        clearPhotoSession()
        super.onCleared()
    }

    fun expireIfNeeded() = insights.expireIfNeeded()

    fun filter(value: CohortFilter) = mutableState.update { it.copy(filter = value) }
    fun unit(value: DisplayUnit) = mutableState.update { it.copy(unit = value) }
    fun mode(value: DiscoverMode) = mutableState.update { it.copy(mode = value) }

    fun confirmContext(bundleKey: UUID, parentKey: UUID, context: PostContext, seriesName: String) {
        expireIfNeeded()
        if (insights.session.value?.bundleKey != bundleKey) return
        mutableState.update { session ->
            val bundle = session.snapshot ?: return@update session
            if (bundle.bundleKey != bundleKey || bundle.parents.none { it.parentKey == parentKey }) return@update session
            val name = seriesName.trim().take(40)
            val series = if (name.isBlank()) context.seriesKey?.takeUnless { it in session.seriesNames } else session.seriesNames.entries
                .firstOrNull { it.value.equals(name, ignoreCase = true) }?.key ?: UUID.randomUUID()
            session.copy(postContexts = session.postContexts + (parentKey to context.copy(seriesKey = series)),
                seriesNames = if (series == null || name.isBlank()) session.seriesNames else session.seriesNames + (series to name))
        }
    }

    fun toggleReference(bundleKey: UUID, parentKey: UUID) {
        expireIfNeeded()
        if (insights.session.value?.bundleKey != bundleKey) return
        mutableState.update { current ->
            if (current.snapshot?.bundleKey != bundleKey ||
                current.snapshot.parents.none { it.parentKey == parentKey }) return@update current
            val adding = parentKey !in current.references
            val list = if (adding) current.references + parentKey else current.references - parentKey
            current.copy(references = list, selectedReference = if (adding) parentKey
                else current.selectedReference?.takeIf { it in list } ?: list.firstOrNull())
        }
    }

    fun chooseReference(bundleKey: UUID, parentKey: UUID) {
        expireIfNeeded()
        if (insights.session.value?.bundleKey != bundleKey) return
        mutableState.update {
            if (it.snapshot?.bundleKey == bundleKey && parentKey in it.references)
                it.copy(selectedReference = parentKey) else it
        }
    }

    internal fun confirmSlide(bundle: UUID, parent: UUID, binding: OrderedPhotos, time: Instant,
                              slot: Int, value: Long, candidate: SlideCandidate?, replace: Boolean): Boolean {
        insights.expireIfNeeded()
        val current = state.value
        val live = insights.session.value ?: return false
        if (live.bundleKey != bundle || live.source != Source.API || current.snapshot?.bundleKey != bundle ||
            current.photos[parent] != binding || !binding.confirmed || slot !in binding.slots ||
            time > Instant.now() || value < 0) return false
        val groups = current.slideObservations[parent].orEmpty()
        val group = groups[time] ?: SlideObservation(time)
        val revised = group.confirm(slot, ReviewedSlide(value, candidate?.text, candidate?.likes, Instant.now()), replace)
            ?: return false
        mutableState.value = current.copy(slideObservations =
            current.slideObservations + (parent to (groups + (time to revised))))
        return true
    }

    internal fun useSlideReference(bundle: UUID, parent: UUID, slot: Int) {
        insights.expireIfNeeded()
        if (insights.session.value?.bundleKey != bundle) return
        mutableState.update { current ->
            val photos = current.photos[parent]
            if (current.snapshot?.bundleKey != bundle || photos?.confirmed != true || slot !in photos.slots)
                return@update current
            current.copy(selectedReference = parent, references = (current.references + parent).distinct(),
                referenceSlides = current.referenceSlides + (parent to slot))
        }
    }

    fun attach(bundleKey: UUID, parentKey: UUID, position: Int, uri: Uri) {
        if (uri.scheme != ContentResolver.SCHEME_CONTENT) return
        val parent = state.value.snapshot?.parents?.find { it.parentKey == parentKey } ?: return
        if (!parent.isPhotoPosition(position)) return
        update(bundleKey, parentKey) { existing, size ->
            if (position in 0 until size) existing.put(position, uri, size) else existing
        }
    }

    fun confirm(bundleKey: UUID, parentKey: UUID) =
        update(bundleKey, parentKey) { existing, size ->
            if (existing.slots.values.any { it.scheme == "vlimage" && it !in state.value.processed }) existing
            else existing.confirm(size) ?: existing
        }

    fun retryFailed(only: Uri? = null) {
        val current = state.value
        val key = current.snapshot?.bundleKey ?: return
        photoScope?.launch {
            current.failedImages.filter { uri ->
                (only == null || uri == only) && current.photos.values.any { uri in it.slots.values }
            }.forEach { uri ->
                gate.withLock { remoteFailures.remove(uri) }
                analyze(key, uri)
            }
        }
    }

    private suspend fun remotePhoto(bundle: UUID, uri: Uri, repository: PhotoRepository): ReferencePhoto = gate.withLock {
        val link = insights.remote ?: return ReferencePhoto.Failed(ReferenceFailure.ACCESS)
        if (uri.authority != bundle.toString() || insights.session.value?.bundleKey != bundle ||
            state.value.photos.values.none { uri in it.slots.values }) return ReferencePhoto.Failed(ReferenceFailure.ACCESS)
        previews.get(uri)?.let { return ReferencePhoto.Ready(it) }
        remoteFailures[uri]?.let { return it }
        var downloaded = false
        val result = try {
            val bytes = link.image(UUID.fromString(uri.lastPathSegment))
            downloaded = true
            val image = try { repository.analyzeWithPolicy(link.faces) { bytes.inputStream() } }
                finally { bytes.fill(0) }
            currentCoroutineContext().ensureActive()
            insights.expireIfNeeded()
            if (insights.remote !== link || insights.session.value?.bundleKey != bundle)
                return ReferencePhoto.Failed(ReferenceFailure.ACCESS)
            previews.put(uri,image)
            ReferencePhoto.Ready(image)
        } catch (e: CancellationException) { throw e }
        catch (e: Exception) {
            val status = (e as? LinkError)?.status
            if (status == 401) insights.revokeIfCurrent(link)
            if (insights.remote !== link || insights.session.value?.bundleKey != bundle)
                return ReferencePhoto.Failed(ReferenceFailure.ACCESS)
            invalidatePhoto(bundle,uri)
            ReferencePhoto.Failed(when {
                status in setOf(401, 403, 404, 410) -> ReferenceFailure.ACCESS
                !downloaded -> ReferenceFailure.DOWNLOAD
                e is PhotoException && e.failure in setOf(PhotoFailure.FORMAT, PhotoFailure.SIZE) -> ReferenceFailure.DECODE
                else -> ReferenceFailure.ANALYSIS
            }).also { remoteFailures[uri] = it }
        }
        mutableState.update { old ->
            if (old.snapshot?.bundleKey != bundle) old
            else if (result is ReferencePhoto.Ready) old.copy(processed=old.processed+uri, failedImages=old.failedImages-uri)
            else old.copy(processed=old.processed-uri, failedImages=old.failedImages+uri)
        }
        result
    }

    suspend fun albumSummary(bundleKey: UUID, mapping: OrderedPhotos): AlbumSummary? {
        if (!mapping.confirmed || mapping.slots.size !in 2..20) return null
        val photos = mapping.slots.toSortedMap().values.map { uri ->
            val photo = (analyze(bundleKey, uri) as? ReferencePhoto.Ready)?.analysis ?: return null
            SequencePhoto(photo.analysisVersion, photo.fingerprint, photo.pixels.luminance, photo.pixels.saturation)
        }
        return summarizeAlbum(photos)
    }

    internal suspend fun trendFeature(bundleKey: UUID, mapping: OrderedPhotos, feature: TrendFeature): Double? {
        if (!mapping.confirmed || mapping.slots.size !in 2..20) return null
        val photos = mapping.slots.toSortedMap().values.map { uri ->
            (analyze(bundleKey, uri) as? ReferencePhoto.Ready)?.analysis ?: return null
        }
        if (photos.any { it.analysisVersion != photos.first().analysisVersion }) return null
        if (feature == TrendFeature.COLOR_SIMILARITY) return photos.drop(1).map {
            Similarity.compare(photos.first().fingerprint, it.fingerprint).colorIntersection
        }.average()
        val values = photos.map { photo ->
            when (feature) {
                TrendFeature.LUMINANCE -> photo.pixels.luminance
                TrendFeature.SATURATION -> photo.pixels.saturation
                TrendFeature.CONTRAST -> photo.pixels.contrast
                TrendFeature.COLOR_DIVERSITY -> photo.pixels.entropy
                TrendFeature.FACE_COVERAGE -> when (val faces = photo.faces) {
                    is FaceResult.Detected -> faces.coverage
                    FaceResult.NoFaces -> 0.0
                    FaceResult.Failed, FaceResult.Withheld -> return null
                }
                TrendFeature.COLOR_SIMILARITY -> error("color similarity compares photo pairs")
            }
        }
        return values.first() - values.drop(1).average()
    }

    private fun update(bundleKey: UUID, parentKey: UUID, change: (OrderedPhotos, Int) -> OrderedPhotos) {
        insights.expireIfNeeded()
        if (insights.session.value?.bundleKey != bundleKey) return
        mutableState.update { current ->
            val bundle = current.snapshot?.takeIf { it.bundleKey == bundleKey } ?: return@update current
            val parent = bundle.parents.firstOrNull { it.parentKey == parentKey } ?: return@update current
            val mapping = change(current.photos[parentKey] ?: OrderedPhotos(), parent.photoSlotCount())
            val changed = current.photos[parentKey]?.slots != mapping.slots
            current.copy(photos = current.photos + (parentKey to mapping),
                slideObservations = if (changed) current.slideObservations - parentKey else current.slideObservations,
                referenceSlides = if (changed) current.referenceSlides - parentKey else current.referenceSlides)
        }
    }

    suspend fun analyze(bundleKey: UUID, uri: Uri): ReferencePhoto = withContext(Dispatchers.Main.immediate) {
        insights.expireIfNeeded()
        val repository = analysisRepository
        val scope = photoScope
        if (scope == null || repository == null || mutableState.value.snapshot?.bundleKey != bundleKey ||
            insights.session.value?.bundleKey != bundleKey) {
            return@withContext ReferencePhoto.Failed(ReferenceFailure.ACCESS)
        }
        val result = try {
            scope.async {
                if (uri.scheme == "vlimage") remotePhoto(bundleKey, uri, repository)
                else localPhoto(bundleKey, uri, repository)
            }.await()
        } catch (e: CancellationException) {
            currentCoroutineContext().ensureActive()
            if (scope.isActive) throw e
            ReferencePhoto.Failed(ReferenceFailure.ACCESS)
        }
        if (insights.session.value?.bundleKey == bundleKey) result else ReferencePhoto.Failed(ReferenceFailure.ACCESS)
    }

    private suspend fun localPhoto(bundleKey: UUID, uri: Uri, repository: PhotoRepository): ReferencePhoto {
        return try {
            if (!repository.canRead(uri)) {
                invalidatePhoto(bundleKey, uri)
                return ReferencePhoto.Failed(ReferenceFailure.ACCESS)
            }
            val photo = repository.analyze(uri)
            insights.expireIfNeeded()
            if (insights.session.value?.bundleKey == bundleKey) ReferencePhoto.Ready(photo)
            else ReferencePhoto.Failed(ReferenceFailure.ACCESS)
        } catch (e: CancellationException) {
            throw e
        } catch (_: SecurityException) {
            invalidatePhoto(bundleKey, uri)
            ReferencePhoto.Failed(ReferenceFailure.ACCESS)
        } catch (_: java.io.FileNotFoundException) {
            invalidatePhoto(bundleKey, uri)
            ReferencePhoto.Failed(ReferenceFailure.ACCESS)
        } catch (e: PhotoException) {
            invalidatePhoto(bundleKey, uri)
            ReferencePhoto.Failed(when (e.failure) {
                PhotoFailure.ACCESS -> ReferenceFailure.ACCESS
                PhotoFailure.FORMAT, PhotoFailure.SIZE -> ReferenceFailure.DECODE
                PhotoFailure.ANALYSIS -> ReferenceFailure.ANALYSIS
            })
        } catch (_: Exception) {
            invalidatePhoto(bundleKey, uri)
            ReferencePhoto.Failed(ReferenceFailure.ANALYSIS)
        }
    }

    private fun invalidatePhoto(bundleKey: UUID, uri: Uri) {
        mutableState.update { current ->
            if (current.snapshot?.bundleKey != bundleKey) current else current.copy(photos =
                current.photos.mapValues { (_, mapping) ->
                    if (uri in mapping.slots.values) mapping.copy(confirmed = false) else mapping
                })
        }
    }

    companion object {
        fun factory(insights: InsightRepository, repositoryFactory: () -> PhotoRepository): ViewModelProvider.Factory =
            viewModelFactory { initializer { DiscoverViewModel(insights, repositoryFactory) } }
    }
}

data class AlbumSummary(val coverDelta: Double, val averageColor: Double)

internal fun summarizeAlbum(photos: List<SequencePhoto>): AlbumSummary? {
    if (photos.size < 2 || photos.any { it.version != photos.first().version }) return null
    val result = SequenceEngine().evaluate(photos.mapIndexed { index, photo -> SequenceSlot(index.toString(), photo) })
    return AlbumSummary(photos.first().luminance - photos.drop(1).map { it.luminance }.average(),
        result.summary?.averageColor ?: return null)
}

internal fun Parent.isPhotoPosition(index: Int): Boolean {
    if (index !in 0 until photoSlotCount()) return false
    if (children.all { it.mediaType == MediaType.IMAGE }) return true
    return children.any { it.displayPosition == index && it.mediaType == MediaType.IMAGE }
}

internal fun Parent.photoSlotCount(): Int = when {
    mediaType == MediaType.IMAGE -> 1
    mediaType == MediaType.CAROUSEL_ALBUM -> children.size
    else -> 0
}

internal fun SnapshotV1.latestMetrics(parent: UUID): Map<Metric, Observation> =
    observations.asSequence().filter { it.parentKey == parent }.groupBy { it.metric }
        .mapValues { (_, rows) -> rows.maxWith(compareBy({ it.observedAt }, { it.collectedAt })) }

internal fun Observation?.displayValue(): String = when (this?.state) {
    ObservationState.VALUE -> java.text.NumberFormat.getIntegerInstance(java.util.Locale.KOREA).format(value)
    ObservationState.UNSUPPORTED -> "미지원"
    ObservationState.ERROR -> "조회 오류"
    ObservationState.PENDING -> "확인 대기"
    ObservationState.MISSING, null -> "결측"
}
