package com.example.visuallab.ui.discover

import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.*
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.draw.clip
import androidx.compose.ui.semantics.*
import com.example.visuallab.ui.common.Disclosure
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.*
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.repeatOnLifecycle
import com.example.visuallab.data.source.*
import com.example.visuallab.ui.common.Caption
import com.example.visuallab.ui.common.Page
import com.example.visuallab.ui.select.FaceDetails
import com.example.visuallab.ui.select.FacePreview
import com.example.visuallab.ui.select.Features
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale
import java.util.UUID

private val date = DateTimeFormatter.ofPattern("yyyy.MM.dd HH:mm:ss", Locale.KOREA)
    .withZone(ZoneId.of("Asia/Seoul"))
internal fun Instant.kst() = date.format(this) + " KST"
private val captions = listOf("조회", "도달", "좋아요", "댓글", "공유", "저장", "리포스트",
    "총 상호작용", "프로필 활동", "프로필 방문", "팔로우")

@Composable
fun PostScreen(session: DiscoverSession, parentKey: UUID?, model: DiscoverViewModel, onSelect: () -> Unit, back: () -> Unit) {
    val bundle = session.snapshot
    val parent = bundle?.parents?.firstOrNull { it.parentKey == parentKey }
    if (bundle == null || parent == null) {
        Page("게시물 상세") {
            Caption(if (session.expired) "스냅샷이 만료되었습니다." else "열려 있는 게시물이 없습니다.")
            TextButton(onClick = back) { Text("Discover로 돌아가기") }
        }
        return
    }
    key(bundle.bundleKey, parent.parentKey) {
        val binding = session.photos[parent.parentKey] ?: OrderedPhotos()
        var request by rememberSaveable { mutableStateOf<Int?>(null) }
        var position by rememberSaveable { mutableIntStateOf(0) }
        var confirm by rememberSaveable { mutableStateOf(false) }
        var showMetrics by rememberSaveable { mutableStateOf(false) }
        var showInfo by rememberSaveable { mutableStateOf(false) }
        val picker = rememberLauncherForActivityResult(ActivityResultContracts.PickVisualMedia()) { uri ->
            request?.let { if (uri != null) model.attach(bundle.bundleKey, parent.parentKey, it, uri) }
            request = null
        }
        val ref = session.referenceSlides[parent.parentKey] ?: 0
        val hasPhoto = binding.confirmed && binding.slots[ref] != null
        Page("게시물 상세", action = { TextButton(onClick = back) { Text("목록으로") } },
            footer = {
                com.example.visuallab.ui.common.PrimaryAction(
                    if (!hasPhoto) "성과만 Select에서 참고" else if (ref == 0) "표지와 비교하기" else "참고 사진 ${ref+1}과 비교하기"
                ) {
                    if (parent.parentKey !in session.references) model.toggleReference(bundle.bundleKey, parent.parentKey)
                    model.chooseReference(bundle.bundleKey, parent.parentKey)
                    onSelect()
                }
            }) {
            val count = parent.photoSlotCount()
            val selectedUri = binding.slots[position]
            if (selectedUri != null) {
                ReferencePreview(bundle.bundleKey, selectedUri, model,
                    if (position == 0 && binding.confirmed) "표지" else "사진 ${position+1}", true, 258, true)
            } else if (count > 0 && parent.isPhotoPosition(position)) {
                Box(Modifier.fillMaxWidth().height(146.dp).clip(RoundedCornerShape(4.dp))
                    .background(MaterialTheme.colorScheme.surfaceVariant).clickable {
                        request = position
                        picker.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly))
                    }, contentAlignment = Alignment.Center) {
                    Column(horizontalAlignment = Alignment.CenterHorizontally) {
                        Text("＋  사진 ${position+1} 연결", style = MaterialTheme.typography.titleMedium)
                        Caption("게시 순서에 맞춰 소유 사진을 선택하세요")
                    }
                }
            }
            if (count > 1) {
                SlideFilm(count, position, binding, bundle.bundleKey, model, { position = it })
            }
            if (count > 0) {
                val mixed = parent.children.any { it.mediaType != MediaType.IMAGE }
                Caption(if (mixed) "혼합 게시물 · 위치가 확인된 사진만 연결하며 전체 분석은 보류합니다."
                    else if (binding.confirmed) "✓  순서 확인 완료  ·  첫 사진이 표지입니다"
                    else if (binding.slots.values.any { it.scheme == "vlimage" }) "API 응답 순서 · 원 게시물과 표지 및 순서를 대조하세요."
                    else "연결 ${binding.slots.size} / $count  ·  표지와 순서 확인 전")
                val uri = binding.slots[position]
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically) {
                    TextButton(onClick = { position-- }, enabled = position > 0) { Text("이전") }
                    Caption("위치 ${position + 1} / $count")
                    TextButton(onClick = { position++ }, enabled = position + 1 < count) { Text("다음") }
                }
                if (parent.isPhotoPosition(position)) Row(Modifier.horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedButton(onClick = {
                        request = position
                        picker.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly))
                    }) { Text(if (uri == null) "사진 연결" else "사진 교체") }
                    if (!mixed && !binding.confirmed) TextButton(onClick = { confirm = true },
                        enabled = binding.slots.size == count && binding.slots.values.none {
                            it.scheme == "vlimage" && it !in session.processed }) { Text("순서 확인") }
                } else Caption("영상 또는 표시 순서 미확인")

                if (binding.confirmed && count >= 2) key(bundle.bundleKey, binding) {
                    var summary by remember { mutableStateOf<String?>(null) }
                    val lifecycle = androidx.lifecycle.compose.LocalLifecycleOwner.current.lifecycle
                    LaunchedEffect(lifecycle) {
                        lifecycle.repeatOnLifecycle(androidx.lifecycle.Lifecycle.State.RESUMED) {
                            summary = null
                            val result = model.albumSummary(bundle.bundleKey, binding)
                            summary = result?.let {
                                "표지 밝기 − 내부 평균 %+.3f · 전체 색상 교집합 %.1f%%"
                                    .format(Locale.ROOT, it.coverDelta, it.averageColor * 100)
                            } ?: "구성 분석 보류 · 사진과 표시 순서를 확인하세요."
                        }
                    }
                    Caption(summary ?: "구성 분석 중")
                }
            } else Caption("영상 게시물 · 부모 성과만 표시")
            val parentMetrics = remember(bundle, parent) { bundle.latestMetrics(parent.parentKey) }
            HorizontalDivider()
            Text("게시물 전체", style = MaterialTheme.typography.titleMedium)
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                listOf(Metric.reach to "도달", Metric.saved to "저장", Metric.shares to "공유").forEach { (key, title) ->
                    Column(Modifier.weight(1f)) {
                        Caption(title)
                        Text(parentMetrics[key].displayValue(), style = MaterialTheme.typography.titleMedium)
                    }
                }
            }
            if (binding.confirmed && ref != 0 && binding.slots[0] != null)
                TextButton(onClick = { model.useSlideReference(bundle.bundleKey, parent.parentKey, 0); onSelect() }) { Text("표지로 바꿔 비교") }
            Caption((if (bundle.source == Source.API) "Instagram API" else "가상 데이터") + "  ·  게시 ${parent.postedAt.kst()}")
            Disclosure("전체 성과 11종", showMetrics) { showMetrics = !showMetrics }
            if (showMetrics) ParentMetrics(bundle, parent.parentKey)
            Disclosure("출처와 관측 시점", showInfo) { showInfo = !showInfo }
            if (showInfo) {
                Caption("수집 ${bundle.collectedAt.kst()} · ${bundle.transport.name}")
                Caption("사용 기한 ${bundle.expiresAt.kst()}")
            }
            if (bundle.source == Source.API && parent.mediaType == MediaType.CAROUSEL_ALBUM &&
                parent.children.isNotEmpty() && parent.children.all { it.mediaType == MediaType.IMAGE }) {
                key(binding) {
                    SlideReviewPanel(bundle.bundleKey, parent.parentKey, binding, count, session, model,
                        position, { position = it }, onSelect)
                }
            }
        }
        if (confirm) {
            AlertDialog(onDismissRequest = { confirm = false }, title = { Text("표시 순서를 확인했나요?") },
                text = { Text("원 게시물과 대조해 모든 사진의 장수와 표시 순서가 일치하는지 확인하세요. 첫 사진은 표지로 표시됩니다.") },
                confirmButton = { TextButton(onClick = {
                    model.confirm(bundle.bundleKey, parent.parentKey)
                    confirm = false
                }) { Text("확인") } },
                dismissButton = { TextButton(onClick = { confirm = false }) { Text("취소") } })
        }
    }
}

@Composable
private fun ParentMetrics(bundle: SnapshotV1, parent: UUID) {
    val rows = remember(bundle, parent) { bundle.latestMetrics(parent) }
    Metric.entries.forEachIndexed { index, metric ->
        val observation = rows[metric]
        Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                Text(captions[index])
                Text(observation.displayValue())
            }
            if (observation != null) {
                val scope = if (observation.scope == "ORGANIC") "자연 유입" else "집계 범위 미확인"
                val period = if (observation.period == "LIFETIME") "누적" else "기간 미확인"
                Caption("관측 ${observation.observedAt.kst()} · $period · $scope")
            }
        }
    }
}

@Composable
internal fun ReferencePreview(
    bundle: UUID, uri: Uri, model: DiscoverViewModel, label: String,
    showFeatures: Boolean = false, height: Int = 230, collapsible: Boolean = false
) {
    var reload by remember(bundle, uri) { mutableIntStateOf(0) }
    var overlay by rememberSaveable(bundle.toString(), uri.toString()) { mutableStateOf(true) }
    var crop by rememberSaveable(bundle.toString(), uri.toString()) { mutableStateOf(false) }
    LifecycleResumeEffect(bundle, uri) {
        model.expireIfNeeded()
        reload++
        onPauseOrDispose {}
    }
    val current by model.state.collectAsState()
    val photo by key(bundle, uri, reload, uri in current.processed) {
        produceState<ReferencePhoto>(ReferencePhoto.Loading) { value = model.analyze(bundle, uri) }
    }
    when (val result = photo) {
        ReferencePhoto.Loading -> Caption("사진 분석 중")
        is ReferencePhoto.Failed -> {
            Caption(result.reason.label)
            TextButton(onClick = {
                if (uri.scheme == "vlimage") model.retryFailed(uri)
                reload++
            }) { Text("다시 확인") }
        }
        is ReferencePhoto.Ready -> {
            FacePreview(result.analysis, label, Modifier.fillMaxWidth().height(height.dp),
                showOverlay = showFeatures && overlay, crop = crop)
            var open by rememberSaveable(bundle.toString(), uri.toString()) { mutableStateOf(false) }
            if (collapsible) Disclosure("사진 분석", open) { open = !open }
            if (showFeatures && (!collapsible || open)) {
                FaceDetails(result.analysis.faces, overlay, { overlay = it }, crop, { crop = !crop }) { reload++ }
                Features(result.analysis.pixels)
            }
        }
    }
}


@Composable
internal fun SlideFilm(count: Int, position: Int, binding: OrderedPhotos, bundle: UUID,
                       model: DiscoverViewModel, select: (Int) -> Unit) {
    val scroll = androidx.compose.foundation.lazy.rememberLazyListState()
    LaunchedEffect(position) {
        if (scroll.layoutInfo.visibleItemsInfo.none { it.index == position && it.offset >= 0 &&
            it.offset + it.size <= scroll.layoutInfo.viewportEndOffset }) scroll.scrollToItem(position)
    }
    LazyRow(state = scroll, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        items(count) { slot ->
            val active = slot == position
            val shape = RoundedCornerShape(4.dp)
            Box(Modifier.size(57.dp, 70.dp).clip(shape).background(MaterialTheme.colorScheme.surfaceVariant)
                .clickable { select(slot) }.semantics { selected = active; contentDescription = "사진 ${slot+1}" }) {
                val uri = binding.slots[slot]
                if (uri != null) {
                    val photo by key(bundle, uri) {
                        produceState<ReferencePhoto>(ReferencePhoto.Loading) { value = model.analyze(bundle, uri) }
                    }
                    val ready = photo as? ReferencePhoto.Ready
                    if (ready != null) FacePreview(ready.analysis, "사진 ${slot+1}", Modifier.matchParentSize(), false, true)
                    else Caption(if (photo is ReferencePhoto.Failed) "실패" else "…", Modifier.align(Alignment.Center))
                }
                Text(if (slot == 0 && binding.confirmed) "표지" else "${slot+1}",
                    Modifier.align(Alignment.BottomStart).background(androidx.compose.ui.graphics.Color.Black.copy(alpha=.68f)).padding(3.dp),
                    color = androidx.compose.ui.graphics.Color.White, style = MaterialTheme.typography.labelMedium)
                if (active) Box(Modifier.matchParentSize().border(3.dp, MaterialTheme.colorScheme.primary, shape))
            }
        }
    }
}
