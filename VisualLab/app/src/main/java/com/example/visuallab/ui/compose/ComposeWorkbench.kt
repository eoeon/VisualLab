package com.example.visuallab.ui.compose

import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.*
import androidx.compose.foundation.gestures.detectDragGesturesAfterLongPress
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.*
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.boundsInRoot
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.visuallab.data.DraftRepository
import com.example.visuallab.data.DraftSlot
import com.example.visuallab.domain.*
import com.example.visuallab.ui.common.Caption
import com.example.visuallab.ui.common.Page
import com.example.visuallab.ui.library.DraftEditor
import com.example.visuallab.ui.library.LibraryViewModel
import com.example.visuallab.ui.library.dateText
import com.example.visuallab.ui.select.FacePreview
import java.util.Locale

@Composable
fun ComposeWorkbench(model: LibraryViewModel, keep: Set<Uri>, reference: @Composable () -> Unit = {}) {
    val editor by model.editor.collectAsStateWithLifecycle()
    val message by model.message.collectAsStateWithLifecycle()
    val busy by model.busy.collectAsStateWithLifecycle()
    val focus = LocalFocusManager.current
    val id = editor?.draft?.id
    var selected by rememberSaveable(id) { mutableStateOf<String?>(null) }
    var replacement by rememberSaveable(id) { mutableStateOf<String?>(null) }
    var showGoal by remember { mutableStateOf(false) }
    var showAnalysis by rememberSaveable(id) { mutableStateOf(false) }
    var showBefore by rememberSaveable(id) { mutableStateOf(false) }
    var discard by rememberSaveable(id) { mutableStateOf(false) }
    val addPicker = rememberLauncherForActivityResult(ActivityResultContracts.PickMultipleVisualMedia(12)) {
        model.add(it)
    }
    val replacePicker = rememberLauncherForActivityResult(ActivityResultContracts.PickVisualMedia()) { uri ->
        if (uri != null) replacement?.let { model.replace(it, uri) }
        replacement = null
    }
    val request = PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly)
    LifecycleResumeEffect(model) {
        model.recheck()
        onPauseOrDispose {}
    }

    var saveOpen by rememberSaveable(id) { mutableStateOf(false) }
    val footer: (@Composable () -> Unit)? = if (editor == null) null else ({
        val current = editor
        if (current != null) {
            if (message.isNotBlank()) Caption(message)
            if (busy) LinearProgressIndicator(Modifier.fillMaxWidth())
            com.example.visuallab.ui.common.PrimaryAction(
                if (current.draft.revision == 0L) "최종안 저장" else "변경 저장",
                !busy && current.draft.slots.isNotEmpty()
            ) { saveOpen = true }
        }
    })
    Page("Compose", footer = footer) {
        reference()
        val state = editor
        if (state == null) {
            Caption("Select에서 사진과 표지를 확정하거나 보관함에서 작업을 여세요.")
            return@Page
        }
        val draft = state.draft
        val index = draft.slots.indexOfFirst { it.id == selected }.takeIf { it >= 0 } ?: 0
        val active = draft.slots.getOrNull(index)
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically) {
            Caption("사진 ${draft.slots.size}장 · " + if (state.dirty) "저장 전 변경 있음" else "버전 ${draft.revision}")
            TextButton(onClick = model::undo, enabled = state.previous != null && !busy) { Text("실행 취소") }
        }
        if (draft.slots.isEmpty()) Caption("사진을 추가해 구성을 시작하세요.")
        if (active != null) {
            PhotoGrid(state, active.id, enabled = !busy, select = { selected = it }, move = model::move)
            val photo = state.photo(active)
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween) {
                Text(if (index == 0) "01  ·  표지" else "사진 %02d".format(index + 1),
                    style = MaterialTheme.typography.titleMedium)
                if (draft.slots.size < 12) TextButton(onClick = { addPicker.launch(request) }, enabled = !busy) {
                    Text("＋ 사진 추가")
                }
            }
            Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                OutlinedButton({ model.move(active.id, index - 1) }, enabled = !busy && index > 0) { Text("앞으로") }
                OutlinedButton({ model.move(active.id, index + 1) },
                    enabled = !busy && index < draft.slots.lastIndex) { Text("뒤로") }
                if (index > 0) TextButton({ model.move(active.id, 0) }, enabled = !busy) { Text("표지로") }
                TextButton(onClick = { replacement = active.id; replacePicker.launch(request) }, enabled = !busy) {
                    Text(if (active.id in state.missing) "사진 재연결" else "교체")
                }
                TextButton(onClick = { model.remove(active.id) }, enabled = !busy) { Text("제외") }
                if (photo == null && active.uri in state.failed && active.id !in state.missing) {
                    TextButton(onClick = { model.retry(active.uri) }, enabled = !busy) { Text("다시 분석") }
                }
            }
        }
        if (draft.slots.isEmpty()) OutlinedButton(onClick = { addPicker.launch(request) }, enabled = !busy) {
            Text("＋ 사진 추가")
        }

        HorizontalDivider()
        SequencePanel(state, showAnalysis = showAnalysis, onAnalysis = { showAnalysis = !showAnalysis },
            showBefore = showBefore, onBefore = { showBefore = !showBefore })

        HorizontalDivider()
        if (draft.revision > 0) Caption("${draft.title} · ${draft.goal} · 버전 ${draft.revision}")
        if (state.missing.isNotEmpty()) Caption("접근할 수 없는 사진 ${state.missing.size}장 · 다시 연결하거나 제외하세요.")
        if (saveOpen) AlertDialog(onDismissRequest = { saveOpen = false },
            title = { Text(if (draft.revision == 0L) "최종안 저장" else "변경 저장") },
            text = {
                Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Caption("사진 ${draft.slots.size}장 · 첫 사진이 표지입니다")
                    OutlinedTextField(draft.title, model::title, Modifier.fillMaxWidth(), enabled = !busy,
                        label = { Text("작업명") }, singleLine = true,
                        keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
                        keyboardActions = KeyboardActions(onDone = { focus.clearFocus() }))
                    Box {
                        OutlinedButton({ showGoal = true }, enabled = !busy) { Text("목표 · ${draft.goal}") }
                        DropdownMenu(showGoal, { showGoal = false }) {
                            DraftRepository.GOALS.forEach { goal ->
                                DropdownMenuItem(text = { Text(goal) }, onClick = { model.goal(goal); showGoal = false })
                            }
                        }
                    }
                    if (!state.canSave) Caption(when {
                        draft.title.isBlank() -> "작업명을 입력하세요."
                        state.missing.isNotEmpty() -> "접근할 수 없는 사진을 다시 연결하거나 제외하세요."
                        else -> "저장할 변경 내용과 사진 상태를 확인하세요."
                    })
                    if (draft.revision > 0) Caption("마지막 저장 ${dateText(draft.updatedAt)}")
                }
            },
            confirmButton = { Button(onClick = {
                focus.clearFocus()
                saveOpen = false
                model.save(keep)
            }, enabled = !busy && state.canSave) { Text("저장") } },
            dismissButton = { TextButton(onClick = { saveOpen = false }) { Text("편집 계속") } })
        if (state.dirty) TextButton(onClick = { discard = true }, enabled = !busy) { Text("저장 전 변경 버리기") }
        if (discard) AlertDialog(onDismissRequest = { discard = false }, title = { Text("변경을 버릴까요?") },
            text = { Text("마지막에 저장한 구성을 유지합니다.") },
            confirmButton = { TextButton({ discard = false; model.discardChanges() }) { Text("버리기") } },
            dismissButton = { TextButton({ discard = false }) { Text("취소") } })
    }
}

@Composable
private fun PhotoGrid(
    state: DraftEditor, selected: String, enabled: Boolean, select: (String) -> Unit,
    move: (String, Int) -> Unit
) {
    val slots = state.draft.slots
    val bounds = remember(slots.map { it.id }) { mutableMapOf<String, Rect>() }
    var target by remember { mutableStateOf<String?>(null) }
    val currentMove by rememberUpdatedState(move)
    val currentSelect by rememberUpdatedState(select)
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        slots.chunked(3).forEachIndexed { row, entries ->
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                entries.forEachIndexed { col, slot ->
                    val index = row * 3 + col
                    val shape = RoundedCornerShape(4.dp)
                    val color = MaterialTheme.colorScheme
                    key(slot.id) {
                        Box(Modifier.weight(1f).aspectRatio(.85f)
                            .onGloballyPositioned { bounds[slot.id] = it.boundsInRoot() }
                            .clip(shape).background(color.surfaceVariant)
                            .then(if (selected == slot.id || target == slot.id)
                                Modifier.border(3.dp, color.primary, shape) else Modifier)
                            .clickable(enabled) { select(slot.id) }
                            .semantics {
                                contentDescription = "구성 사진 ${index + 1}" + if (index == 0) " 표지" else ""
                                this.selected = selected == slot.id
                                customActions = if (enabled) buildList {
                                    if (index > 0) add(CustomAccessibilityAction("앞으로") { move(slot.id, index - 1); true })
                                    if (index < slots.lastIndex)
                                        add(CustomAccessibilityAction("뒤로") { move(slot.id, index + 1); true })
                                    if (index > 0) add(CustomAccessibilityAction("표지로") { move(slot.id, 0); true })
                                } else emptyList()
                            }
                            .pointerInput(enabled, slots.map { it.id }, slot.id) {
                                if (!enabled) return@pointerInput
                                var point = Offset.Zero
                                detectDragGesturesAfterLongPress(
                                    onDragStart = { start ->
                                        currentSelect(slot.id)
                                        point = (bounds[slot.id]?.topLeft ?: Offset.Zero) + start
                                        target = slot.id
                                    },
                                    onDragEnd = {
                                        val at = slots.indexOfFirst { it.id == target }
                                        if (at >= 0) currentMove(slot.id, at)
                                        target = null
                                    },
                                    onDragCancel = { target = null },
                                    onDrag = { delta, amount ->
                                        delta.consume()
                                        point += amount
                                        target = slots.firstOrNull { bounds[it.id]?.contains(point) == true }?.id
                                    })
                            }, contentAlignment = Alignment.Center) {
                            val photo = state.photo(slot)
                            if (photo != null) FacePreview(photo, "", Modifier.matchParentSize(), false, true)
                            else Caption(when {
                                slot.id in state.missing -> "접근 불가"
                                slot.uri in state.failed -> "분석 실패"
                                else -> "분석 중"
                            })
                            Text(if (index == 0) "01 · 표지" else "%02d".format(index + 1),
                                Modifier.align(Alignment.TopStart).padding(5.dp)
                                    .background(Color.Black.copy(alpha = .72f), shape).padding(4.dp),
                                color = Color.White, style = MaterialTheme.typography.labelSmall)
                            if (selected == slot.id || target == slot.id) Box(
                                Modifier.matchParentSize().border(3.dp, color.primary, shape))
                        }
                    }
                }
                repeat(3 - entries.size) { Spacer(Modifier.weight(1f)) }
            }
        }
    }
}

@Composable
private fun SequencePanel(state: DraftEditor, showAnalysis: Boolean, onAnalysis: () -> Unit,
                          showBefore: Boolean, onBefore: () -> Unit) {
    val r = state.report
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically) {
        Text("인접 사진 변화", style = MaterialTheme.typography.titleMedium)
        TextButton(onClick = onBefore, enabled = state.previous != null) {
            Text(if (showBefore) "이전 구성 접기" else "재배열 전후")
        }
    }
    TransitionRows(state.draft.slots, r, state::photo, state.previous?.slots, "추가")
    if (showBefore && state.previous != null && state.beforeReport != null) {
        Text("직전 구성", style = MaterialTheme.typography.titleMedium)
        TransitionRows(state.previous.slots, state.beforeReport, state::photo, state.draft.slots, "이전")
        Caption("전체 색상 교집합 평균 · 직전 ${state.beforeReport.summary?.averageColor?.let(::pct) ?: "보류"} / 현재 ${r.summary?.averageColor?.let(::pct) ?: "보류"}")
    }
    val summary = r.summary
    Caption(if (summary != null) "전체 색상 교집합 평균 ${pct(summary.averageColor)} · ${r.pairs.size}쌍"
        else "전체 분석 보류 · 분석 가능한 사진 두 장과 모든 원본이 필요합니다.")
    com.example.visuallab.ui.common.Disclosure("전체 쌍 분석과 중복 후보", showAnalysis, onAnalysis)
    if (showAnalysis) {
        summary?.let {
            Caption("색상 다양성 ${pct(it.colorDiversity)} · 최저 교집합 ${pct(it.minimumColor)} · 밝기 범위 ${decimal(it.brightnessSpan)}")
            Caption("색상 다양성은 1 − 평균 교집합입니다.")
        }
        val positions = state.draft.slots.mapIndexed { i, slot -> slot.id to (i + 1) }.toMap()
        fun label(pair: PhotoPair) = listOfNotNull(positions[pair.first], positions[pair.second])
            .sorted().joinToString("–") { "${it}번" }
        Text("동일 파일 · SHA-256", style = MaterialTheme.typography.titleMedium)
        val duplicates = r.pairs.filter { it.comparison.sameFile }
        if (duplicates.isEmpty()) Caption(if (summary != null) "확인된 동일 파일 없음" else "일부 파일 미확인")
        duplicates.forEach { PairPreview(state, it, label(it)) }
        Text("시각적으로 가까운 후보 · dHash", style = MaterialTheme.typography.titleMedium)
        val candidates = r.pairs.filter { !it.comparison.sameFile && it.comparison.hammingDistance <= 12 }
            .sortedBy { it.comparison.hammingDistance }
        if (candidates.isEmpty()) Caption(if (summary != null) "거리 12 이하 후보 없음" else "일부 사진 미확인")
        candidates.forEach { PairPreview(state, it, "${label(it)} · 거리 ${it.comparison.hammingDistance} / 64") }
        if (candidates.isNotEmpty()) Caption("거리 12 이하는 검토용 기준입니다. 단색에서 일치하거나 크롭으로 누락될 수 있습니다.")
        Text("전체 쌍 색상 비교", style = MaterialTheme.typography.titleMedium)
        r.pairs.forEach {
            val lowest = if (it.comparison.colorIntersection == summary?.minimumColor) " · 최저" else ""
            Caption("${label(it)} · 교집합 ${pct(it.comparison.colorIntersection)}$lowest")
        }
    }
}

@Composable
private fun PairPreview(state: DraftEditor, pair: PhotoPair, label: String) {
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(5.dp)) {
        state.draft.slots.filter { it.id == pair.first || it.id == pair.second }.forEach { slot ->
            state.photo(slot)?.let { FacePreview(it, "", Modifier.size(32.dp, 40.dp), false, true) }
        }
        Caption(label)
    }
}

@Composable
private fun TransitionRows(slots: List<DraftSlot>, report: SequenceReport,
                           photo: (DraftSlot) -> com.example.visuallab.data.AnalyzedPhoto?,
                           other: List<DraftSlot>?, change: String) {
    if (report.neighbors.isEmpty()) Caption("두 장부터 인접 변화를 표시합니다.")
    report.neighbors.forEachIndexed { i, neighbor ->
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(5.dp)) {
            for (slot in slots.subList(i, i + 2)) photo(slot)?.let {
                FacePreview(it, "", Modifier.size(27.dp, 32.dp), false, true)
            }
            val changed = other != null && (slots[i] to slots[i+1]) !in other.zipWithNext()
            Column {
                Caption("%02d → %02d".format(i + 1, i + 2))
                if (changed) Caption(change)
            }
            Spacer(Modifier.weight(1f))
            if (neighbor == null) Caption("분석 보류")
            else Column(Modifier.widthIn(max = 174.dp)) {
                Caption("밝기 ${signed(neighbor.luminanceDelta)} · 채도 ${signed(neighbor.saturationDelta)}")
                LinearProgressIndicator(progress = { neighbor.colorChange.toFloat() }, Modifier.fillMaxWidth())
                Caption("색상 변화 ${pct(neighbor.colorChange)}")
            }
        }
    }
}

private fun pct(v: Double) = "%.1f%%".format(Locale.ROOT, v * 100)
private fun decimal(v: Double) = "%.3f".format(Locale.ROOT, v)
private fun signed(v: Double) = "%+.3f".format(Locale.ROOT, v)
