package com.example.visuallab.ui.compose

import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.*
import androidx.compose.ui.unit.dp
import com.example.visuallab.ui.*
import com.example.visuallab.ui.common.*

@Composable
fun ComposeScreen(state: WorkUiState, onFrame: (Int) -> Unit) {
    Page("Compose") {
        if (Examples.photos.isEmpty()) {
            Caption("구성에 추가한 사진이 없습니다.")
            return@Page
        }
        val photos = listOf(3, 5, 6, 1, 2).map { Examples.photos[it] }
        Caption("캐러셀 예시 · 사진 ${photos.size}장")
        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
            photos.indices.chunked(3).forEach { group ->
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    group.forEach { index ->
                        PhotoTile(photos[index], Modifier.weight(1f).aspectRatio(.8f),
                            label = if (index == 0) "표지" else "%02d".format(index + 1),
                            active = state.frame == index, onTap = { onFrame(index) })
                    }
                    repeat(3 - group.size) { Spacer(Modifier.weight(1f)) }
                }
            }
        }
        Text("${state.frame + 1} / ${photos.size}　${photos[state.frame].title}",
            style = MaterialTheme.typography.titleMedium)
        HorizontalDivider()
        Caption(state.storage)
    }
}
