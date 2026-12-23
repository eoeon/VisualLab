package com.example.visuallab.ui.select

import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.compose.ui.*
import androidx.compose.ui.unit.dp
import com.example.visuallab.ui.*
import com.example.visuallab.ui.common.*

@Composable
fun SelectScreen(
    state: WorkUiState, onCandidate: (Int) -> Unit, photoSelection: PhotoSelectionViewModel,
    exampleAllowed: Boolean = true,
    hasImportedReferences: Boolean, referencePosition: Int = 0,
    onThumbnailLab: () -> Unit = {},
    onCompose: () -> Unit,
    reference: @Composable (Boolean, @Composable (com.example.visuallab.ui.discover.ReferencePhoto?) -> Unit) -> Unit
) {
    val selection by photoSelection.state.collectAsStateWithLifecycle()
    val ready = selection.photos.any { it.state is PhotoState.Ready }
    val footer: (@Composable () -> Unit)? = if (selection.photos.isEmpty()) null else ({
        val coverIndex = selection.photos.indexOfFirst { it.uri == selection.choice.cover }
        val count = selection.choice.included.size
        val valid = selection.ordered() != null
        val stateLabel = when {
            count < 2 -> "포함 ${count}장  ·  두 장 이상 선택하세요"
            coverIndex < 0 -> "포함 ${count}장  ·  표지를 지정하세요"
            !valid -> "선택한 사진의 분석 상태를 확인하세요"
            else -> "포함 ${count}장  ·  표지 ${coverIndex + 1}번"
        }
        Caption(stateLabel)
        PrimaryAction("구성 확정  →  Compose", valid, onCompose)
    })
    Page("Select", action = {
        if (ready) TextButton(onClick = onThumbnailLab) { Text("썸네일 실험") }
    }, footer = footer) {
        SelectedPhotos(photoSelection, exampleAllowed, hasImportedReferences, reference, referencePosition) {
            PhotoExamples(state, onCandidate)
        }
    }
}

@Composable
private fun PhotoExamples(state: WorkUiState, onCandidate: (Int) -> Unit) {
        if (Examples.photos.isEmpty()) {
            Caption("선택한 사진이 없습니다.")
            return
        }
        val goal = Examples.goals[state.goal]
        val reference = Examples.photos[goal.values.indices.maxBy { goal.values[it] }]
        val candidates = Examples.photos.drop(3) + Examples.photos.take(3)
        val candidate = candidates[state.candidate]
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            listOf(reference, candidate).forEachIndexed { index, photo ->
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Caption(if (index == 0) goal.label + " 참고작" else "후보 %02d".format(state.candidate + 1))
                    PhotoTile(photo, Modifier.fillMaxWidth().aspectRatio(.8f))
                    Text(photo.title, style = MaterialTheme.typography.titleMedium)
                }
            }
        }
        HorizontalDivider()
        Text("비교할 사진", style = MaterialTheme.typography.titleMedium)
        Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            candidates.forEachIndexed { index, photo ->
                PhotoTile(photo, Modifier.width(70.dp).aspectRatio(.8f),
                    active = state.candidate == index, onTap = { onCandidate(index) })
            }
        }
        Caption("예시 사진을 누르면 오른쪽 후보가 바뀝니다.")
}
