package com.example.visuallab.ui.library

import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.Alignment
import androidx.compose.ui.platform.LocalContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.visuallab.data.DraftRepository
import com.example.visuallab.data.db.DraftSummary
import com.example.visuallab.ui.common.Caption
import com.example.visuallab.ui.common.Page
import com.example.visuallab.ui.select.FacePreview
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale

internal fun dateText(time: Long) = Instant.ofEpochMilli(time).atZone(ZoneId.systemDefault())
    .format(DateTimeFormatter.ofPattern("yyyy.MM.dd HH:mm", Locale.KOREA))

@Composable
fun LibraryScreen(viewModel: LibraryViewModel, keep: Set<Uri>, requestOpen: (String, () -> Unit) -> Unit,
                  openEditor: () -> Unit) {
    val entries by viewModel.library.collectAsStateWithLifecycle()
    val message by viewModel.message.collectAsStateWithLifecycle()
    val busy by viewModel.busy.collectAsStateWithLifecycle()
    var deleteId by rememberSaveable { mutableStateOf<String?>(null) }
    Page("작업 보관함") {
        val drafts = entries
        if (message.isNotEmpty()) Caption(message)
        when {
            drafts == null -> Caption("저장된 작업을 읽을 수 없습니다.")
            drafts.isEmpty() -> Caption("저장된 작업이 없습니다. Compose에서 작업을 만들 수 있어요.")
            else -> drafts.forEach { row ->
                key(row.draftId, row.revision, row.coverUri) {
                    LibraryRow(row, busy, open = { requestOpen(row.draftId) { viewModel.open(row.draftId, openEditor) } },
                        delete = { deleteId = row.draftId })
                }
            }
        }
        drafts?.firstOrNull { it.draftId == deleteId }?.let { row ->
            AlertDialog(onDismissRequest = { deleteId = null }, title = { Text("작업을 삭제할까요?") },
                text = { Text(row.title) },
                confirmButton = { TextButton(onClick = {
                    viewModel.delete(row.draftId, row.revision, keep)
                    deleteId = null
                }) { Text("삭제") } },
                dismissButton = { TextButton(onClick = { deleteId = null }) { Text("취소") } })
        }
    }
}

@Composable
private fun LibraryRow(row: DraftSummary, busy: Boolean, open: () -> Unit, delete: () -> Unit) {
    val resolver = LocalContext.current.contentResolver
    var generation by remember { mutableIntStateOf(0) }
    LifecycleResumeEffect(row.coverUri) {
        generation++
        onPauseOrDispose {}
    }
    val canLoad = android.os.Build.VERSION.SDK_INT >= 29
    var preview by remember { mutableStateOf<android.graphics.Bitmap?>(null) }
    var checked by remember { mutableStateOf(false) }
    LaunchedEffect(generation) {
        val uri = row.coverUri?.let(Uri::parse)
        preview = null
        checked = false
        if (uri?.scheme == "content" && android.os.Build.VERSION.SDK_INT >= 29) {
            preview = withContext(Dispatchers.IO) {
                try { resolver.loadThumbnail(uri, android.util.Size(260, 325), null) }
                catch (_: java.io.IOException) { null }
                catch (_: SecurityException) { null }
                catch (_: IllegalArgumentException) { null }
                catch (_: UnsupportedOperationException) { null }
            }
        }
        checked = true
    }
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(14.dp)) {
        Box(Modifier.width(92.dp).height(115.dp).clip(MaterialTheme.shapes.extraSmall)
            .background(MaterialTheme.colorScheme.surfaceVariant), contentAlignment = Alignment.Center) {
            val photo = preview
            if (photo != null) Image(photo.asImageBitmap(), "작업 표지", Modifier.fillMaxSize(), contentScale = ContentScale.Crop)
            else Caption(if (checked) "표지 없음" else "불러오는 중")
        }
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text(row.title, style = MaterialTheme.typography.titleLarge)
            Text("${row.goal} · 사진 ${row.photoCount}장", style = MaterialTheme.typography.bodyLarge)
            Caption("${dateText(row.updatedAt)} · 버전 ${row.revision}")
            if (checked && canLoad && preview == null) Caption("표지 확인 불가 · 작업을 열어 원본을 확인하세요.")
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedButton(onClick = open, enabled = !busy) { Text("작업 열기") }
            TextButton(onClick = delete, enabled = !busy) { Text("삭제") }
        }
        }
    }
    HorizontalDivider()
}
