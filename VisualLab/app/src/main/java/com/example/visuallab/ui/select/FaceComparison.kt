package com.example.visuallab.ui.select

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.*
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import com.example.visuallab.analysis.FaceResult
import com.example.visuallab.analysis.Similarity
import com.example.visuallab.analysis.project
import com.example.visuallab.data.AnalyzedPhoto
import com.example.visuallab.ui.common.Caption
import java.util.Locale

@Composable
fun FacePreview(
    result: AnalyzedPhoto, label: String, modifier: Modifier,
    showOverlay: Boolean, crop: Boolean, biasX: Float = 0f, biasY: Float = 0f
) {
    Box(modifier) {
        Image(result.preview.asImageBitmap(), label, Modifier.matchParentSize(),
            contentScale = if (crop) ContentScale.Crop else ContentScale.Fit,
            alignment = BiasAbsoluteAlignment(biasX, biasY))
        val detection = result.faces as? FaceResult.Detected
        if (showOverlay && detection != null) {
            Canvas(Modifier.matchParentSize()) {
                clipRect {
                    detection.boxes.forEach { face ->
                        val box = face.project(result.preview.width, result.preview.height,
                            size.width, size.height, crop, biasX, biasY)
                        val corner = Offset(box.left, box.top)
                        val extent = Size(box.right - box.left, box.bottom - box.top)
                        drawRect(Color.Black.copy(alpha = .75f), corner, extent, style = Stroke(3.dp.toPx()))
                        drawRect(Color(0xFFFFE36B), corner, extent, style = Stroke(1.5.dp.toPx()))
                    }
                }
            }
        }
    }
}

@Composable
fun FaceDetails(
    faces: FaceResult, overlay: Boolean, onOverlay: (Boolean) -> Unit,
    crop: Boolean, onCrop: () -> Unit, retry: () -> Unit
) {
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically) {
            Text("얼굴 탐지", style = MaterialTheme.typography.titleMedium)
            TextButton(onClick = onCrop) { Text(if (crop) "전체 보기" else "중앙 크롭") }
        }
        when (faces) {
            is FaceResult.Detected -> {
                Row(Modifier.fillMaxWidth().heightIn(min = 48.dp)
                    .toggleable(overlay, role = Role.Switch, onValueChange = onOverlay),
                    horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                    Text("검출 영역 표시")
                    Switch(checked = overlay, onCheckedChange = null)
                }
                Caption("얼굴 ${faces.boxes.size}개 · 검출 사각형 합집합 ${percent(faces.coverage)}")
                Caption("점유율은 실제 얼굴 윤곽 면적과 다릅니다.")
                val positions = faces.boxes.mapIndexed { i, box ->
                    "%d번 (%.3f, %.3f)".format(Locale.ROOT, i + 1, box.centerX, box.centerY)
                }
                Caption("중심 좌표 (x, y) · 좌상단 기준 0–1")
                positions.forEach { Caption(it) }
            }
            FaceResult.NoFaces -> Caption("얼굴 미검출 · 0개")
            FaceResult.Withheld -> Caption("얼굴 분석 보류 · 처리 범위 미확인")
            FaceResult.Failed -> {
                Text("얼굴 분석 실패", color = MaterialTheme.colorScheme.error)
                TextButton(onClick = retry) { Text("다시 분석") }
            }
        }
    }
}

@Composable
fun PhotoComparison(
    reference: AnalyzedPhoto, candidate: AnalyzedPhoto, referenceLabel: String,
    candidateLabel: String, overlay: Boolean
) {
    val value = Similarity.compare(reference.fingerprint, candidate.fingerprint)
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text("사진 비교", style = MaterialTheme.typography.titleMedium)
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            listOf(referenceLabel to reference, candidateLabel to candidate).forEach { (label, photo) ->
                Column(Modifier.weight(1f)) {
                    Caption(label)
                    FacePreview(photo, label, Modifier.fillMaxWidth().height(118.dp), overlay, crop = false)
                }
            }
        }
        ComparisonRow("동일 파일 · SHA-256", if (value.sameFile) "일치" else "불일치")
        ComparisonRow("색상 유사성 · 교집합", percent(value.colorIntersection))
        ComparisonRow("지각 해시 거리 · dHash", "${value.hammingDistance} / 64")
        Caption("해시 거리는 낮을수록 화면 패턴이 비슷합니다. 크롭에 따라 달라질 수 있습니다.")
    }
}

@Composable
private fun ComparisonRow(label: String, value: String) {
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
        Caption(label)
        Text(value, style = MaterialTheme.typography.bodyLarge)
    }
}

private fun percent(value: Double) = "%.1f%%".format(Locale.ROOT, value * 100)
