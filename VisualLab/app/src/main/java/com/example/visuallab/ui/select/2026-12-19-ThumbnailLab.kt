package com.example.visuallab.ui.select

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.*
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.visuallab.analysis.FaceResult
import com.example.visuallab.ui.common.Caption
import com.example.visuallab.ui.common.Page

private val surroundings = listOf(
    Color(0xFF6F7D76), Color(0xFFE0BF9E), Color(0xFFA6A5B9), Color(0xFFAE7F68),
    Color(0xFFBCCCBE), Color(0xFF7E889E), Color(0xFFE2C9B1), Color(0xFF917D87)
)

@Composable
fun ThumbnailLab(viewModel: PhotoSelectionViewModel, back: () -> Unit) {
    val selection by viewModel.state.collectAsStateWithLifecycle()
    val readyIndices = selection.photos.indices.filter { selection.photos[it].state is PhotoState.Ready }
    val index = selection.current.takeIf { it in readyIndices } ?: readyIndices.firstOrNull()
    val candidate = index?.let { selection.photos[it] }
    val photo = (candidate?.state as? PhotoState.Ready)?.result
    var tall by rememberSaveable { mutableStateOf(false) }
    var bias by rememberSaveable(candidate?.uri?.toString()) { mutableFloatStateOf(0f) }
    var showFace by rememberSaveable { mutableStateOf(true) }
    val ratio = if (tall) .8f else 1f
    val horizontal = photo?.preview?.let { it.width.toFloat() / it.height > ratio } == true
    val faceAvailable = photo?.faces is FaceResult.Detected
    val canPan = photo?.preview?.let { kotlin.math.abs(it.width.toFloat() / it.height - ratio) > .002f } == true
    val x = if (horizontal && canPan) bias else 0f
    val y = if (!horizontal && canPan) bias else 0f
    val nextCandidate = {
        if (readyIndices.size > 1 && index != null) {
            viewModel.focus(readyIndices[(readyIndices.indexOf(index) + 1) % readyIndices.size])
        }
    }
    val returnToSelect = {
        if (index != null) viewModel.focus(index)
        back()
    }
    BackHandler(onBack = returnToSelect)
    LifecycleResumeEffect(viewModel) {
        viewModel.recheckAccess()
        onPauseOrDispose {}
    }
    Page("썸네일 실험", action = {
        TextButton(onClick = returnToSelect) { Text("Select 복귀") }
    }) {
        if (photo == null) {
            Caption("분석이 완료된 사진을 Select에서 선택하세요.")
            return@Page
        }
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween) {
            Caption("모의 격자 · 중앙 후보 ${index+1}번")
            TextButton(onClick = nextCandidate, enabled = readyIndices.size > 1) { Text("다음 후보 →") }
        }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            FilterChip(!tall, { if(tall) bias = 0f; tall = false }, { Text("1:1") })
            FilterChip(tall, { if(!tall) bias = 0f; tall = true }, { Text("4:5") })
            FilterChip(showFace && faceAvailable, { showFace = !showFace }, { Text("얼굴 영역") },
                enabled = faceAvailable)
        }
        Column(Modifier.align(Alignment.CenterHorizontally).widthIn(max = if (tall) 265.dp else 304.dp)
            .fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(3.dp)) {
            repeat(3) { row ->
                Row(horizontalArrangement = Arrangement.spacedBy(3.dp)) {
                    repeat(3) { column ->
                        val cell = row * 3 + column
                        val modifier = Modifier.weight(1f).aspectRatio(ratio).clipToBounds()
                        if (cell == 4) {
                            FacePreview(photo, "후보 ${index + 1} 썸네일",
                                modifier.border(2.dp, MaterialTheme.colorScheme.primary)
                                    .clickable(enabled = readyIndices.size > 1, role = Role.Button,
                                        onClickLabel = "다음 후보", onClick = nextCandidate),
                                showFace, crop = true, biasX = x, biasY = y)
                        } else {
                            MockThumbnail(if (cell < 4) cell else cell - 1, modifier)
                        }
                    }
                }
            }
        }
        if (canPan) {
            val axis = if (horizontal) "좌우" else "상하"
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Caption("$axis 크롭")
                Slider(value = bias, onValueChange = { bias = it }, valueRange = -1f..1f,
                    modifier = Modifier.weight(1f).semantics { contentDescription = "크롭 위치 $axis" })
                TextButton(onClick = { bias = 0f }) { Text("가운데") }
            }
        } else Caption("현재 사진과 프레임의 비율이 같아 이동할 여백이 없습니다.")
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Column(Modifier.weight(1f)) {
                Caption("전체 사진")
                FacePreview(photo, "크롭 전 사진", Modifier.fillMaxWidth().aspectRatio(ratio).clipToBounds(),
                    showFace, crop = false)
            }
            Column(Modifier.weight(1f)) {
                Caption("크롭 미리보기")
                FacePreview(photo, "크롭 후 사진", Modifier.fillMaxWidth().aspectRatio(ratio).clipToBounds(),
                    showFace, crop = true, biasX = x, biasY = y)
            }
        }
        if (faceAvailable && showFace) Caption("테두리는 기기에서 검출한 얼굴 사각형입니다.")
        if (photo.faces is FaceResult.NoFaces) Caption("이 사진에서 검출된 얼굴이 없습니다.")
        if (photo.faces is FaceResult.Failed) Caption("얼굴 분석 실패 · 사진과 크롭은 비교할 수 있습니다.")
    }
}

@Composable
private fun MockThumbnail(index: Int, modifier: Modifier) {
    val examples = com.example.visuallab.ui.Examples.photos
    if (examples.isNotEmpty()) {
        androidx.compose.foundation.Image(
            androidx.compose.ui.res.painterResource(examples[index % examples.size].image),
            null, modifier, contentScale = androidx.compose.ui.layout.ContentScale.Crop,
            alignment = if (index == 7) Alignment.BottomCenter else Alignment.Center)
        return
    }
    val base = surroundings[index]
    Canvas(modifier) {
        drawRect(base)
        drawRect(Color.White.copy(alpha = .18f),
            topLeft = Offset(size.width * (index % 3) * .20f, size.height * .23f),
            size = Size(size.width * .63f, size.height * .68f))
        drawCircle(Color.Black.copy(alpha = .13f), radius = size.minDimension * .24f,
            center = Offset(size.width * .68f, size.height * (.3f + (index % 4) * .12f)))
    }
}
