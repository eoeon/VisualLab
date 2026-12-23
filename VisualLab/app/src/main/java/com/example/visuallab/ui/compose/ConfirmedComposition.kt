package com.example.visuallab.ui.compose

import android.net.Uri
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.example.visuallab.ui.common.Caption
import com.example.visuallab.ui.select.FacePreview
import com.example.visuallab.ui.select.PhotoSelection
import com.example.visuallab.ui.select.PhotoState

@Composable
fun ConfirmedComposition(selection: PhotoSelection, onCover: (Uri) -> Unit) {
    val plan = selection.committed ?: return
    var selected by rememberSaveable { mutableStateOf<String?>(null) }
    Caption("${plan.goal} 목표 · 사진 ${plan.ordered.size}장 · Select에서 확정")
    plan.ordered.chunked(3).forEachIndexed { row, uris ->
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            uris.forEachIndexed { index, uri ->
                val position = row * 3 + index
                val result = selection.photos.firstOrNull { it.uri == uri }?.state as? PhotoState.Ready
                Column(Modifier.weight(1f)) {
                    if (result != null) FacePreview(result.result, "구성 사진 ${position + 1}",
                        Modifier.fillMaxWidth().height(104.dp).background(MaterialTheme.colorScheme.surfaceVariant),
                        showOverlay = false, crop = true)
                    TextButton(onClick = { selected = uri.toString() }) {
                        Text(if (position == 0) "1 · 표지" else "${position + 1}번 사진")
                    }
                }
            }
            repeat(3 - uris.size) { Spacer(Modifier.weight(1f)) }
        }
    }
    val index = plan.ordered.indexOfFirst { it.toString() == selected }
    if (index > 0) OutlinedButton(onClick = { onCover(plan.ordered[index]) }) { Text("${index + 1}번을 표지로") }
}
