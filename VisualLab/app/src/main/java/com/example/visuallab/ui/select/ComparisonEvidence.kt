package com.example.visuallab.ui.select

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import com.example.visuallab.analysis.FaceResult
import com.example.visuallab.analysis.PixelResult
import com.example.visuallab.analysis.Similarity
import com.example.visuallab.data.AnalyzedPhoto
import com.example.visuallab.ui.common.Caption
import java.util.Locale

@Composable
fun ComparisonImages(reference: AnalyzedPhoto, candidate: AnalyzedPhoto,
                     referenceLabel: String, candidateLabel: String, overlay: Boolean, crop: Boolean) {
    val peak = maxOf(reference.pixels.luminanceHistogram.max(), candidate.pixels.luminanceHistogram.max())
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        listOf(referenceLabel to reference, candidateLabel to candidate).forEach { (label, image) ->
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Caption(label)
                FacePreview(image, label, Modifier.fillMaxWidth().height(214.dp)
                    .background(MaterialTheme.colorScheme.surfaceVariant), showOverlay = overlay, crop = crop)
                PaletteBar(image.pixels)
                val ink = if (label == candidateLabel) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant
                Canvas(Modifier.fillMaxWidth().height(26.dp)) {
                    val bins = image.pixels.luminanceHistogram
                    val step = size.width / bins.size
                    if (peak > 0) bins.forEachIndexed { i, v ->
                        val h = size.height * (v / peak).toFloat()
                        drawRect(ink, Offset(step * i, size.height - h), Size(step * .81f, h))
                    }
                }
            }
        }
    }
    val delta = candidate.pixels.luminance - reference.pixels.luminance
    val change = candidate.pixels.saturation - reference.pixels.saturation
    Text("후보 차이   밝기 %+.3f   ·   채도 %+.3f".format(Locale.ROOT, delta, change),
        style = MaterialTheme.typography.bodyLarge)
}

@Composable
private fun PaletteBar(pixels: PixelResult) {
    Row(Modifier.fillMaxWidth().height(9.dp), horizontalArrangement = Arrangement.spacedBy(1.dp)) {
        pixels.palette.forEach { swatch ->
            Spacer(Modifier.weight(swatch.share.toFloat()).fillMaxHeight().background(Color(swatch.argb)))
        }
        val rest = 1.0 - pixels.palette.sumOf { it.share }
        if (rest > 1e-6) Spacer(Modifier.weight(rest.toFloat()))
    }
}

@Composable
fun ComparisonEvidence(reference: AnalyzedPhoto, candidate: AnalyzedPhoto) {
    val left = reference.pixels
    val right = candidate.pixels
    val similarity = Similarity.compare(reference.fingerprint, candidate.fingerprint)
    Text("기준 ◀ 비교 ▶ 후보", style = MaterialTheme.typography.titleMedium)
    Caption("휘도 분포 · 왼쪽 어두움, 오른쪽 밝음 · 동일 축")
    val peak = maxOf(left.luminanceHistogram.max(), right.luminanceHistogram.max())
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        listOf(left, right).forEach { result ->
            Column(Modifier.weight(1f)) {
                val fill = MaterialTheme.colorScheme.primary
                Canvas(Modifier.fillMaxWidth().height(48.dp)) {
                    val step = size.width / result.luminanceHistogram.size
                    result.luminanceHistogram.forEachIndexed { i, ratio ->
                        val bar = (size.height * ratio / peak).toFloat()
                        drawRect(fill, Offset(i * step, size.height - bar), Size(step * .84f, bar))
                    }
                }
                PaletteBar(result)
                Caption(result.palette.take(3).joinToString(" · ") { swatch ->
                    "%06X %.0f%%".format(Locale.ROOT, swatch.argb and 0xFFFFFF, swatch.share * 100)
                })
            }
        }
    }
    listOf(
        Triple("밝기", left.luminance, right.luminance),
        Triple("채도", left.saturation, right.saturation),
        Triple("명암 대비", left.contrast, right.contrast),
        Triple("색상 다양성 (bit)", left.entropy, right.entropy)
    ).forEach { (label, a, b) ->
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
            Caption(label)
            Text("%.3f / %.3f  (%+.3f)".format(Locale.ROOT, a, b, b - a))
        }
    }
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        listOf("기준 얼굴" to reference.faces, "후보 얼굴" to candidate.faces).forEach { (title, faces) ->
            Column(Modifier.weight(1f)) {
                Text(title, style = MaterialTheme.typography.titleMedium)
                FaceSummary(faces)
            }
        }
    }
    HorizontalDivider()
    Caption("얼굴 점유율은 검출 사각형의 합집합 기준입니다.")
    listOf("동일 파일 · SHA-256" to if (similarity.sameFile) "일치" else "불일치",
        "색상 유사성 · 교집합" to "%.1f%%".format(Locale.ROOT, similarity.colorIntersection * 100),
        "지각 해시 거리 · dHash" to "${similarity.hammingDistance} / 64").forEach { (label, value) ->
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
            Caption(label)
            Text(value)
        }
    }
    Caption("단색 사진은 색이 달라도 dHash가 같을 수 있습니다. 크롭하면 같은 원본도 거리가 커질 수 있습니다.")
}

@Composable
fun FaceSummary(faces: FaceResult) {
    when (faces) {
        is FaceResult.Detected -> {
            Caption("얼굴 ${faces.boxes.size}개 · %.1f%%".format(Locale.ROOT, faces.coverage * 100))
            faces.boxes.forEachIndexed { index, box ->
                Caption("%d번 중심 (%.3f, %.3f)".format(Locale.ROOT, index + 1, box.centerX, box.centerY))
            }
        }
        FaceResult.NoFaces -> Caption("얼굴 미검출 · 0개")
        FaceResult.Withheld -> Caption("얼굴 분석 보류 · 처리 범위 미확인")
        FaceResult.Failed -> Caption("얼굴 분석 실패")
    }
}
