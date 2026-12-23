package com.example.visuallab.ui.select

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.*
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.semantics.*
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.visuallab.analysis.PhotoFailure
import com.example.visuallab.analysis.PixelResult
import com.example.visuallab.ui.common.Caption
import com.example.visuallab.ui.discover.ReferencePhoto
import java.util.Locale

@Composable
fun SelectedPhotos(
    viewModel: PhotoSelectionViewModel,
    exampleAllowed: Boolean = true,
    hasImportedReferences: Boolean,
    reference: @Composable (Boolean, @Composable (ReferencePhoto?) -> Unit) -> Unit,
    referencePosition: Int,
    examples: @Composable () -> Unit
) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    val referenceTitle = if (referencePosition == 0) "참고 표지" else "참고 사진 ${referencePosition + 1}"
    var overlay by rememberSaveable { mutableStateOf(true) }
    var crop by rememberSaveable { mutableStateOf(false) }
    val picker = rememberLauncherForActivityResult(
        ActivityResultContracts.PickMultipleVisualMedia(PhotoSelectionViewModel.LIMIT)
    ) { viewModel.select(it) }
    var failedIndex by rememberSaveable { mutableStateOf<Int?>(null) }
    val replacement = rememberLauncherForActivityResult(ActivityResultContracts.PickVisualMedia()) { uri ->
        failedIndex?.let { if (uri != null) viewModel.replaceFailed(it, uri) }
        failedIndex = null
    }
    LifecycleResumeEffect(viewModel) {
        viewModel.recheckAccess()
        onPauseOrDispose {}
    }

    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween) {
        if (state.photos.isNotEmpty() && hasImportedReferences) {
            Row(Modifier.weight(1f).horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                FilterChip(state.preferImported, { viewModel.referenceSource(true) }, { Text("참고작 기준") })
                FilterChip(!state.preferImported, { viewModel.referenceSource(false) }, { Text("기기 기준") })
            }
        } else Caption(if (state.photos.isEmpty()) "기기 사진 · 최대 12장" else "선택한 사진 ${state.photos.size}장")
        OutlinedButton(onClick = {
            picker.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly))
        }) { Text(if (state.photos.isEmpty()) "사진 선택" else "다시 선택") }
    }

    if (state.photos.isEmpty()) {
        reference(state.preferImported) { imported ->
            if (imported is ReferencePhoto.Ready)
                FacePreview(imported.analysis, referenceTitle, Modifier.fillMaxWidth().height(170.dp), overlay, false)
        }
        if (exampleAllowed) examples() else Caption("기기에서 비교할 사진을 선택하세요.")
        return
    }
    val ready = state.photos.count { it.state is PhotoState.Ready }
    val failed = state.photos.count { it.state is PhotoState.Failed }
    val completed = ready + failed
    if (failed > 0 || completed < state.photos.size) Caption("완료 ${ready}장 · 실패 ${failed}장 · 전체 ${state.photos.size}장")
    if (completed < state.photos.size) {
        LinearProgressIndicator(progress = { completed.toFloat() / state.photos.size }, Modifier.fillMaxWidth())
    }
    val header = "후보 %02d".format(state.current + 1)
    val activePhoto = state.photos[state.current]
    val current = activePhoto.state
    val explicitBase = state.reference
    val baseIndex = explicitBase ?: state.photos.indices.firstOrNull {
        it != state.current && state.photos[it].state is PhotoState.Ready
    }
    val localBase = baseIndex?.takeUnless { it == state.current }
        ?.let { state.photos[it].state as? PhotoState.Ready }
    var evidenceOpen by rememberSaveable { mutableStateOf(false) }
    reference(state.preferImported) { imported ->
        val base = (imported as? ReferencePhoto.Ready)?.analysis ?: localBase?.result
        val baseLabel = if (imported is ReferencePhoto.Ready) referenceTitle
            else if (base != null) "기준 %02d".format(baseIndex!! + 1) else "비교 기준"
        if (imported == ReferencePhoto.Loading) Caption("$referenceTitle 분석 중")
        when (current) {
            is PhotoState.Ready -> {
                if (base != null) {
                    ComparisonImages(base, current.result, baseLabel, header, overlay, crop)
                } else {
                    Text(header, style = MaterialTheme.typography.titleMedium)
                    FacePreview(current.result, header, Modifier.fillMaxWidth().height(225.dp), overlay, crop)
                }
            }
            is PhotoState.Failed -> {
                Text("$header · 분석할 수 없음", color = MaterialTheme.colorScheme.error)
                Caption(when (current.reason) {
                    PhotoFailure.ACCESS -> "사진에 접근할 수 없습니다. 사진을 다시 선택하세요."
                    PhotoFailure.FORMAT -> "손상되었거나 지원하지 않는 이미지입니다."
                    PhotoFailure.SIZE -> "사진이 너무 큽니다. 작은 사본을 선택하세요."
                    PhotoFailure.ANALYSIS -> "분석에 실패했습니다. 다시 시도할 수 있습니다."
                })
                if (current.reason == PhotoFailure.ANALYSIS) TextButton(onClick = { viewModel.retry(state.current) }) {
                    Text("다시 분석")
                }
                TextButton(onClick = {
                    failedIndex = state.current
                    replacement.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly))
                }) { Text("이 사진만 다시 선택") }
            }
            PhotoState.Waiting -> Caption("$header · 분석 대기 중")
            PhotoState.Analyzing -> Caption("$header · 분석 중")
        }
        CandidateFilm(state, viewModel::focus)
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            val included = activePhoto.uri in state.choice.included
            OutlinedButton(modifier = Modifier.weight(1f).heightIn(min = 48.dp), onClick = { viewModel.include(activePhoto.uri) }, enabled = included || current is PhotoState.Ready) {
                Text(if (included) "구성에서 제외" else "구성에 포함")
            }
            OutlinedButton(modifier = Modifier.weight(1f).heightIn(min = 48.dp), onClick = { viewModel.cover(activePhoto.uri) },
                enabled = current is PhotoState.Ready && state.choice.cover != activePhoto.uri) {
                Text(if (state.choice.cover == activePhoto.uri) "현재 표지" else "표지로 지정")
            }
        }
        if (current is PhotoState.Ready) {
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                TextButton(onClick = { overlay = !overlay }) { Text(if (overlay) "얼굴 상자 숨기기" else "얼굴 상자 표시") }
                TextButton(onClick = { crop = !crop }) { Text(if (crop) "전체 보기" else "중앙 크롭") }
            }
            if (state.photos.size > 1 && imported !is ReferencePhoto.Ready) {
                TextButton(onClick = viewModel::toggleReference) {
                    Text(if (explicitBase == state.current) "기기 기준 해제" else "이 사진을 기기 기준으로")
                }
                if (explicitBase == state.current) Caption("다른 후보를 눌러 기기 기준과 비교하세요.")
                else if (explicitBase != null && localBase == null) Caption("기기 기준을 다시 선택하세요.")
            }
            com.example.visuallab.ui.common.Disclosure("분석 근거", evidenceOpen) { evidenceOpen = !evidenceOpen }
            if (evidenceOpen) {
                if (base != null) ComparisonEvidence(base, current.result)
                else {
                    FaceSummary(current.result.faces)
                    Features(current.result.pixels)
                }
                if (current.result.faces == com.example.visuallab.analysis.FaceResult.Failed) {
                    TextButton(onClick = { viewModel.retry(state.current) }) { Text("얼굴 다시 분석") }
                }
            }
        }
    }
}

@Composable
private fun CandidateFilm(state: PhotoSelection, focus: (Int) -> Unit) {
    LazyRow(Modifier.selectableGroup(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        itemsIndexed(state.photos, key = { _, item -> item.uri.toString() }) { index, photo ->
            val active = index == state.current
            val shape = RoundedCornerShape(4.dp)
            Box(Modifier.size(70.dp, 84.dp).clip(shape).background(MaterialTheme.colorScheme.surfaceVariant)
                .then(if (active) Modifier.border(3.dp, MaterialTheme.colorScheme.primary, shape)
                    .padding(4.dp) else Modifier)
                .semantics { contentDescription = "후보 ${index + 1}" }
                .selectable(active, role = Role.Tab, onClick = { focus(index) }),
                contentAlignment = Alignment.Center) {
                val result = photo.state as? PhotoState.Ready
                if (result != null) Image(result.result.preview.asImageBitmap(), null,
                    Modifier.fillMaxSize(), contentScale = ContentScale.Crop)
                else Caption(if (photo.state is PhotoState.Failed) "실패" else "${index + 1}")
                val tag = when {
                    state.choice.cover == photo.uri -> "표지"
                    photo.uri in state.choice.included -> "포함"
                    else -> "%02d".format(index + 1)
                }
                Text(tag, Modifier.align(Alignment.BottomStart).background(Color.Black.copy(alpha = .76f))
                    .padding(horizontal = 4.dp, vertical = 2.dp), color = Color.White,
                    style = MaterialTheme.typography.labelSmall)
            }
        }
    }
}

@Composable
internal fun Features(pixels: PixelResult) {
    val colors = MaterialTheme.colorScheme
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text("주요 색상", style = MaterialTheme.typography.titleMedium)
        Row(Modifier.fillMaxWidth().height(10.dp), horizontalArrangement = Arrangement.spacedBy(2.dp)) {
            pixels.palette.forEach { swatch ->
                Spacer(Modifier.weight(swatch.share.toFloat()).fillMaxHeight().background(Color(swatch.argb)))
            }
            val remainder = 1.0 - pixels.palette.sumOf { it.share }
            if (remainder > 1e-6) Spacer(Modifier.weight(remainder.toFloat()))
        }
        Caption(pixels.palette.joinToString("  ·  ") {
            String.format(Locale.ROOT, "%06X %.0f%%", it.argb and 0xFFFFFF, it.share * 100)
        })
        Text("휘도 분포", style = MaterialTheme.typography.titleMedium)
        Canvas(Modifier.fillMaxWidth().height(54.dp).semantics {
            contentDescription = "휘도 히스토그램. 어두운 쪽에서 밝은 쪽까지 32구간"
        }) {
            val step = size.width / pixels.luminanceHistogram.size
            val peak = pixels.luminanceHistogram.max()
            pixels.luminanceHistogram.forEachIndexed { index, share ->
                val height = (size.height * share / peak).toFloat()
                drawRect(colors.primary, Offset(index * step, size.height - height), Size(step * .82f, height))
            }
        }
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
            Caption("어두움")
            Caption("밝음")
        }
        HorizontalDivider()
        listOf("밝기" to pixels.luminance, "채도" to pixels.saturation, "명암 대비" to pixels.contrast,
            "색상 다양성 (bit)" to pixels.entropy, "에지 밀도" to pixels.edgeDensity).forEach { (name, value) ->
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                Caption(name)
                Text(value?.let { String.format(Locale.ROOT, "%.3f", it) } ?: "계산 불가")
            }
        }
    }
}
