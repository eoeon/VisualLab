package com.example.visuallab.ui.discover

import android.graphics.Bitmap
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Image
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.background
import androidx.compose.foundation.selection.selectable
import androidx.compose.ui.Alignment
import androidx.compose.ui.semantics.Role
import com.example.visuallab.ui.common.Disclosure
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import com.example.visuallab.analysis.*
import com.example.visuallab.ui.common.Caption
import java.time.Instant
import java.time.LocalDateTime
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.format.ResolverStyle
import java.util.Locale
import java.util.UUID
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

private val captureTime = DateTimeFormatter.ofPattern("uuuu-MM-dd HH:mm:ss", Locale.ROOT)
    .withResolverStyle(ResolverStyle.STRICT)
private val korea = ZoneId.of("Asia/Seoul")

@Composable
internal fun SlideReviewPanel(
    bundle: UUID, parent: UUID, binding: OrderedPhotos, count: Int, session: DiscoverSession,
    model: DiscoverViewModel, selected: Int, select: (Int) -> Unit, openSelect: () -> Unit
) {
    val observations = session.slideObservations[parent].orEmpty()
    var observationTime by remember { mutableStateOf<Instant?>(null) }
    var timeText by remember { mutableStateOf("") }
    var captures by remember { mutableStateOf<List<Uri>>(emptyList()) }
    var captureIndex by remember { mutableIntStateOf(0) }
    var capture by remember { mutableStateOf<SlideCapture?>(null) }
    var candidates by remember { mutableStateOf<List<SlideCandidate>>(emptyList()) }
    var rowIndex by remember { mutableIntStateOf(0) }
    var slot by remember { mutableStateOf<Int?>(null) }
    var number by remember { mutableStateOf("") }
    var latin by remember { mutableStateOf(false) }
    var status by remember { mutableStateOf("") }
    var strip by remember { mutableStateOf<Float?>(null) }
    var replace by remember { mutableStateOf(false) }
    val resolver = LocalContext.current.contentResolver
    fun stopReview() {
        captures = emptyList()
        capture = null
        candidates = emptyList()
        rowIndex = 0
        slot = null
        number = ""
        strip = null
        replace = false
        status = ""
    }
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.PickMultipleVisualMedia(10)) {
        if (it.isNotEmpty()) {
            stopReview()
            captures = it.distinct()
            captureIndex = 0
        }
    }
    val date = runCatching { LocalDateTime.parse(timeText, captureTime).atZone(korea).toInstant() }.getOrNull()
    val seen = observationTime?.let(observations::get)
    val current = candidates.getOrNull(rowIndex)
    val parsed = exactLikes(number)
    val duplicate = slot?.let { seen?.rows?.get(it) }
    val conflict = duplicate != null && parsed != null && duplicate.value != parsed

    LaunchedEffect(captures.getOrNull(captureIndex), latin) {
        val uri = captures.getOrNull(captureIndex) ?: return@LaunchedEffect
        capture = null
        candidates = emptyList()
        status = "기기에서 캡처 인식 중"
        strip = null
        replace = false
        try {
            capture = readSlideCapture(resolver, uri, latin)
            status = ""
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            status = "캡처를 읽지 못했습니다. 다른 캡처를 선택하거나 숫자를 직접 입력하세요."
        }
    }
    LaunchedEffect(capture, strip, binding) {
        val recognized = capture ?: return@LaunchedEffect
        val refs = binding.slots.mapNotNull { (index, uri) ->
            (model.analyze(bundle, uri) as? ReferencePhoto.Ready)?.analysis?.preview?.let { index to it }
        }.toMap()
        candidates = withContext(Dispatchers.Default) { recognized.candidates(refs, strip) }
        rowIndex = 0
        slot = candidates.firstOrNull()?.suggestedSlot
        number = candidates.firstOrNull()?.likes?.toString().orEmpty()
    }
    HorizontalDivider()
    Text("슬라이드별 좋아요", style = MaterialTheme.typography.titleMedium)
    if (!binding.confirmed || binding.slots.values.any { it.scheme != "content" }) {
        Caption("소유 사진 전체를 연결하고 원 게시물과 순서를 먼저 확인하세요.")
        return
    }
    Caption("캡처에서 직접 확인한 값 · 게시물 전체 성과와 별도")
    if (observations.isNotEmpty()) Row(Modifier.horizontalScroll(rememberScrollState()),
        horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        observations.keys.sortedDescending().forEach { time ->
        FilterChip(time == observationTime, {
            stopReview()
            observationTime = time
            timeText = captureTime.format(time.atZone(korea))
            }, { Text(time.kst()) })
        }
    }
    if (captures.isEmpty()) {
        OutlinedTextField(timeText, { timeText = it; observationTime = null },
            label = { Text("캡처 관측 시각 (한국 시간)") },
            placeholder = { Text("YYYY-MM-DD HH:mm:ss") }, singleLine = true)
        if (timeText.isNotBlank() && date == null) Caption("연-월-일 시:분:초 형식으로 입력하세요.")
        else if (date != null && date > Instant.now()) Caption("현재 이후의 시각은 선택할 수 없습니다.")
        else Caption("같은 시각의 캡처는 한 번에, 다른 시각의 캡처는 따로 선택하세요.")
        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            FilterChip(!latin, { latin = false }, { Text("한국어") })
            FilterChip(latin, { latin = true }, { Text("English") })
        }
        OutlinedButton(enabled = date != null && date <= Instant.now(), onClick = {
            observationTime = date
            picker.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly))
        }) { Text("인사이트 캡처 선택") }
    } else {
        Caption("캡처 ${captureIndex + 1} / ${captures.size} · ${observationTime?.kst().orEmpty()}")
        val completed = seen?.rows?.size ?: 0
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            LinearProgressIndicator(progress = { completed.toFloat() / count.coerceAtLeast(1) },
                modifier = Modifier.weight(1f))
            Text("확인 $completed / $count", style = MaterialTheme.typography.titleMedium)
        }
        if (status.isNotEmpty()) Caption(status)
        capture?.let { recognized ->
            if (candidates.isEmpty()) Caption("좋아요 숫자가 있는 줄을 누르거나 직접 입력하세요.")
            var expanded by remember(recognized, candidates.isEmpty()) { mutableStateOf(candidates.isEmpty()) }
            Disclosure("전체 캡처 · 숫자 줄 선택", expanded) { expanded = !expanded }
            if (expanded) {
            val preview = remember(recognized) {
                // A full-width image makes the fallback tap correspond to the original Y coordinate.
                Bitmap.createScaledBitmap(recognized.bitmap, 360,
                    (360L * recognized.bitmap.height / recognized.bitmap.width).toInt().coerceAtLeast(1), true)
            }
            Image(preview.asImageBitmap(), "캡처 원문 · 좋아요 숫자 줄 선택",
                Modifier.fillMaxWidth().aspectRatio(preview.width.toFloat() / preview.height)
                    .pointerInput(recognized) {
                        detectTapGestures { strip = (it.y / size.height).coerceIn(0f, 1f) }
                    })
            }
        }
        if (candidates.isNotEmpty()) {
            Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(5.dp)) {
                candidates.forEachIndexed { index, candidate ->
                    FilterChip(index == rowIndex, {
                        rowIndex = index
                        slot = candidate.suggestedSlot
                        number = candidate.likes?.toString().orEmpty()
                        replace = false
                        status = ""
                    }, { Text(candidate.text) })
                }
            }
        }
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Column(Modifier.weight(1f)) {
                Caption("캡처에서 인식")
                val thumb = current?.thumbnail
                Box(Modifier.fillMaxWidth().height(128.dp).background(MaterialTheme.colorScheme.surfaceVariant),
                    contentAlignment = Alignment.Center) {
                    if (thumb != null) Image(thumb.asImageBitmap(), "OCR 썸네일", Modifier.fillMaxSize())
                    else Caption("원문에서 확인")
                }
            }
            Column(Modifier.weight(1f)) {
                Caption(slot?.let { "원본 · 사진 ${it+1}" } ?: "대응 원본")
                val uri = slot?.let { binding.slots[it] }
                Box(Modifier.fillMaxWidth().height(128.dp).background(MaterialTheme.colorScheme.surfaceVariant),
                    contentAlignment = Alignment.Center) {
                    if (uri != null) ReferencePreview(bundle, uri, model, "연결할 원본", height = 128)
                    else Caption("사진 번호 선택")
                }
            }
        }
        // Number and slot are independent inputs. Similar images only suggest the latter.
        (0 until count).chunked(6).forEach { indices ->
            Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                indices.forEach { index ->
                    FilterChip(index == slot, { slot = index; replace = false },
                        { Text("${index + 1}") })
                }
            }
        }
        OutlinedTextField(number, { number = it; replace = false }, modifier = Modifier.fillMaxWidth(), label = { Text("확인한 좋아요 횟수") },
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number), singleLine = true)
        if (conflict) {
            Caption("같은 시각의 기존 확인값 ${duplicate?.value}회와 다릅니다. 원문을 대조하세요.")
            Row {
                Checkbox(checked = replace, onCheckedChange = { replace = it })
                Text("기존 확인값 수정")
            }
        }
        Button(modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp), enabled = slot != null && parsed != null && (!conflict || replace), onClick = {
            val time = observationTime ?: return@Button
            val position = slot ?: return@Button
            val value = parsed ?: return@Button
            val saved = model.confirmSlide(bundle, parent, binding, time, position, value, current, replace)
            if (saved) {
                status = if (duplicate?.value == value) "이미 확인한 값입니다." else "사진 ${position + 1} 확인 완료"
                slot = null
                number = ""
                replace = false
            } else status = "연결 상태나 기존 확인값을 다시 확인하세요."
        }) { Text("슬라이드 확인") }
        Row(Modifier.horizontalScroll(rememberScrollState())) {
            if (captureIndex > 0) TextButton(onClick = { captureIndex-- }) { Text("이전 캡처") }
            if (captureIndex + 1 < captures.size) TextButton(onClick = { captureIndex++ }) { Text("다음 캡처") }
            TextButton(onClick = ::stopReview) { Text("검토 닫기") }
        }
    }

    val total = seen?.total(count)
    if (seen != null) {
        Caption("사용자 확인 · ${seen.rows.size}/${count}장" + (total?.let { " · 합계 ${it}회" } ?: ""))
        (0 until count).forEach { index ->
            val row = seen.rows[index]
            val share = if (row != null && total != null && total > 0)
                " · %.1f%%".format(Locale.KOREA, 100.0 * row.value / total) else ""
            val active = selected == index
            val colors = MaterialTheme.colorScheme
            Row(Modifier.fillMaxWidth().background(if (active) colors.primaryContainer else colors.surface)
                .selectable(active, role = Role.RadioButton, onClick = { select(index) }).padding(6.dp),
                horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
                binding.slots[index]?.let { uri ->
                    Box(Modifier.width(46.dp).height(56.dp)) {
                        ReferencePreview(bundle, uri, model, "슬라이드 ${index+1}", height = 56)
                    }
                }
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text("사진 ${index + 1} · " + (row?.let { "${it.value}회$share" } ?: "미확인"),
                        style = MaterialTheme.typography.titleMedium)
                    if (row != null && total != null && total > 0) {
                        LinearProgressIndicator(progress = { (row.value.toDouble() / total).toFloat() },
                            modifier = Modifier.fillMaxWidth(), color = colors.primary, trackColor = colors.outlineVariant)
                    }
                }
            }
        }
        if (total == null || total == 0L) Caption("전체 슬라이드 확인과 양수 합계가 있어야 좋아요 구성 비중을 표시합니다.")
        else Caption("비중은 이 관측의 슬라이드 좋아요 합계 기준입니다.")
        if (total != null && total > 0) Caption("사진을 눌러 참고작으로 비교하세요. 노출 대비 반응률은 알 수 없습니다.")
        val row = seen.rows[selected]
        val photo = binding.slots[selected]
        if (row != null && photo != null) {
            Caption("선택한 사진 ${selected + 1} · 좋아요 ${row.value}회 · 사용자 확인")
            ReferencePreview(bundle, photo, model, "확인한 슬라이드", showFeatures = true, height = 165, collapsible = true)
            OutlinedButton(onClick = {
                model.useSlideReference(bundle, parent, selected)
                openSelect()
            }) { Text("이 사진을 Select 참고작으로") }
        }
    }
}
