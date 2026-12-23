package com.example.visuallab.ui.source

import android.content.ContentResolver
import android.content.Context
import com.example.visuallab.data.SessionVault
import androidx.lifecycle.ViewModelProvider.AndroidViewModelFactory.Companion.APPLICATION_KEY
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import com.example.visuallab.data.ImportResult
import com.example.visuallab.data.InsightRepository
import com.example.visuallab.data.source.*
import com.example.visuallab.ui.common.Caption
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.time.Duration
import java.time.Instant

class SnapshotImportViewModel(private val repository: InsightRepository, context: Context? = null) : ViewModel() {
    internal val link = InstagramLink(repository, viewModelScope, vault = context?.let { SessionVault(it) })
    val session = repository.session
    private val mutableStatus = MutableStateFlow("")
    val status = mutableStatus.asStateFlow()
    private val mutableConfirmation = MutableStateFlow(false)
    val confirmation = mutableConfirmation.asStateFlow()
    private var pending: SnapshotV1? = null
    private var pendingExpiry: Job? = null
    private var reading: Job? = null

    fun open(resolver: ContentResolver, uri: Uri) {
        if (link.state.value.active) return
        reading?.cancel()
        cancelReplace()
        mutableStatus.value = "파일 확인 중"
        reading = viewModelScope.launch {
            try {
                val bundle = withContext(Dispatchers.IO) {
                    resolver.openInputStream(uri)?.use { repository.read(it, Transport.SNAPSHOT) }
                        ?: throw SnapshotException(SnapshotIssue.READ)
                }
                if (repository.apply(bundle, Transport.SNAPSHOT) == ImportResult.REPLACE_REQUIRED) {
                    pending = bundle
                    mutableConfirmation.value = true
                    mutableStatus.value = ""
                    pendingExpiry = launch {
                        delay(Duration.between(Instant.now(), bundle.expiresAt).toMillis().coerceAtLeast(0))
                        pending = null
                        mutableConfirmation.value = false
                        mutableStatus.value = "새 스냅샷이 만료되었습니다."
                    }
                } else {
                    mutableStatus.value = "가져오기 확인 완료"
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: SnapshotException) {
                mutableStatus.value = "가져오기 실패 · " + when (e.issue) {
                    SnapshotIssue.EXPIRED -> "만료된 스냅샷"
                    SnapshotIssue.DUPLICATE -> "중복 항목"
                    SnapshotIssue.TIME -> "잘못된 시각"
                    SnapshotIssue.RELATION, SnapshotIssue.ORDER -> "계정·게시물 관계 또는 사진 순서 오류"
                    SnapshotIssue.VERSION -> "지원하지 않는 버전"
                    SnapshotIssue.SIZE -> "파일 크기 초과"
                    else -> "지원하는 스냅샷 파일을 선택하세요"
                }
            } catch (_: Exception) {
                mutableStatus.value = "가져오기 실패 · 파일을 읽을 수 없거나 내용이 충돌합니다."
            }
        }
    }

    fun cancelReplace() {
        pendingExpiry?.cancel()
        pending = null
        mutableConfirmation.value = false
    }

    fun replace() {
        val candidate = pending ?: return
        cancelReplace()
        mutableStatus.value = try {
            repository.apply(candidate, Transport.SNAPSHOT, replace = true)
            "새 스냅샷으로 교체했습니다."
        } catch (_: SnapshotException) {
            "새 스냅샷을 다시 선택하세요."
        }
    }

    fun discard() {
        reading?.cancel()
        cancelReplace()
        repository.discard()
        mutableStatus.value = ""
    }

    companion object {
        fun factory(repository: InsightRepository): ViewModelProvider.Factory =
            viewModelFactory { initializer { SnapshotImportViewModel(repository, checkNotNull(this[APPLICATION_KEY])) } }
    }
}

@Composable
fun SnapshotImport(viewModel: SnapshotImportViewModel) {
    val context = androidx.compose.ui.platform.LocalContext.current
    val session by viewModel.session.collectAsStateWithLifecycle()
    val status by viewModel.status.collectAsStateWithLifecycle()
    val confirmation by viewModel.confirmation.collectAsStateWithLifecycle()
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) viewModel.open(context.contentResolver, uri)
    }

    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        val connection by viewModel.link.state.collectAsStateWithLifecycle()
        if (session == null || connection.active) InstagramPanel(viewModel.link, status != "파일 확인 중" && !confirmation)
        if (!connection.active)
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedButton(onClick = { picker.launch(arrayOf("application/json", "application/octet-stream")) }) {
                Text("스냅샷 가져오기")
            }
            if (session != null) TextButton(onClick = viewModel::discard) { Text("세션 지우기") }
        }
        if (status.isNotEmpty() && status != "가져오기 확인 완료" &&
                status != "새 스냅샷으로 교체했습니다.") Caption(status)
        session?.let { bundle ->
            val usable = bundle.observations.count { it.state == ObservationState.VALUE }
            val source = if (bundle.source == Source.API) "Instagram API · ${bundle.apiVersion}" else "가상 데이터"
            Caption("$source  /  유효 지표 ${usable}개" + if (!connection.active) " · 게시물 ${bundle.parents.size}건" else "")
            if (!connection.active) Caption("수집 ${bundle.collectedAt}")
        }
    }
    if (confirmation) {
        AlertDialog(onDismissRequest = viewModel::cancelReplace,
            title = { Text("현재 세션을 교체할까요?") },
            text = { Text("새 스냅샷을 열면 현재 세션의 실적이 지워집니다.") },
            confirmButton = { TextButton(onClick = viewModel::replace) { Text("교체") } },
            dismissButton = { TextButton(onClick = viewModel::cancelReplace) { Text("취소") } })
    }
}
