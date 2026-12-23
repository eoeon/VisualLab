package com.example.visuallab.ui.discover

import androidx.compose.foundation.*
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.ui.semantics.Role
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.draw.clip
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import com.example.visuallab.data.source.Flag
import java.time.Duration
import androidx.compose.ui.*
import androidx.compose.ui.unit.dp
import com.example.visuallab.data.source.MediaType
import com.example.visuallab.data.source.SnapshotV1
import com.example.visuallab.domain.*
import com.example.visuallab.ui.common.Caption
import java.text.NumberFormat
import java.util.Locale
import java.util.UUID

internal val formatRatio = { score: java.math.BigDecimal ->
    NumberFormat.getNumberInstance(Locale.KOREA).apply { maximumFractionDigits = 2 }.format(score)
}

@Composable
fun ImportedPosts(
    session: DiscoverSession, model: DiscoverViewModel, goal: Goal, onGoal: (Int) -> Unit,
    unit: DisplayUnit, onUnit: (DisplayUnit) -> Unit, filter: CohortFilter,
    onFilter: (CohortFilter) -> Unit, onOpen: (UUID) -> Unit, onSelect: () -> Unit
) {
    val original = session.snapshot ?: return
    val bundle = remember(original, session.postContexts) { session.withPostContexts(original) }
    var openConditions by remember { mutableStateOf(false) }
    val mode = session.mode
    var age by rememberSaveable { mutableStateOf<ObservationAge?>(null) }
    var promotion by rememberSaveable { mutableStateOf<Flag?>(null) }
    var comparisonGoal by rememberSaveable { mutableStateOf<Goal?>(null) }
    val compare = mode == DiscoverMode.STRICT
    val confirmed = session.photos.filterValues { it.confirmed }.keys
    if (bundle.transport == com.example.visuallab.data.source.Transport.OAUTH) {
        val remote = session.photos.values.flatMap { it.slots.values }.filter { it.scheme == "vlimage" }
        val failed = remote.count { it in session.failedImages }
        val done = remote.count { it in session.processed }
        if (remote.isNotEmpty()) {
            Caption("사진 분석 $done / ${remote.size} · 실패 $failed")
            if (failed > 0) TextButton(onClick = { model.retryFailed() }) { Text("실패한 사진 재시도") }
        }
    }
    val strictFilter = filter.copy(targetHours = 168, toleranceHours = 6)
    val result = remember(bundle, goal, unit, strictFilter, confirmed) {
        CohortRules.evaluate(bundle, goal, unit, strictFilter, confirmed)
    }
    val latest = remember(bundle, goal, unit, filter) { CohortRules.latest(bundle, goal, unit, filter) }
    fun matches(post: PostEvidence) = (age == null || ObservationAge.of(post) == age) &&
        (promotion == null || post.parent.promoted == promotion)
    val colors = MaterialTheme.colorScheme
    Row(Modifier.fillMaxWidth().selectableGroup()) {
        DiscoverMode.entries.forEach { item ->
            val active = item == mode
            Column(Modifier.weight(1f).selectable(active, role = Role.Tab, onClick = { model.mode(item) }),
                horizontalAlignment = Alignment.CenterHorizontally) {
                Box(Modifier.heightIn(min = 48.dp), contentAlignment = Alignment.Center) {
                    Text(item.label, color = if (active) colors.primary else colors.onSurfaceVariant,
                        style = MaterialTheme.typography.titleMedium)
                }
                HorizontalDivider(thickness = 2.dp, color = if (active) colors.primary else colors.outlineVariant)
            }
        }
    }
    Row(Modifier.horizontalScroll(rememberScrollState()).selectableGroup(),
        horizontalArrangement = Arrangement.spacedBy(4.dp)) {
        Goal.entries.forEach { item ->
            val active = item == goal
            Box(Modifier.heightIn(min = 48.dp).widthIn(min = 48.dp).selectable(active, role = Role.RadioButton,
                onClick = { onGoal(item.ordinal) }), contentAlignment = Alignment.Center) {
                Text(item.label, Modifier.clip(RoundedCornerShape(7.dp))
                    .background(if (active) colors.primary else colors.surfaceVariant).padding(10.dp, 8.dp),
                    color = if (active) colors.onPrimary else colors.onSurface, style = MaterialTheme.typography.bodyLarge)
            }
        }
    }
    if (goal != Goal.REACH) Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        DisplayUnit.entries.forEach { item ->
            FilterChip(selected = unit == item, onClick = { onUnit(item) }, label = { Text(item.label) })
        }
    }
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically) {
        Caption(when (mode) {
            DiscoverMode.HISTORY -> "최신 관측값 순 · 경과 기간 다름"
            DiscoverMode.SIMILAR -> "경과 기간·형식·홍보 상태별 사례"
            DiscoverMode.STRICT -> "게시 후 168±6시간"
        }, Modifier.weight(1f))
        OutlinedButton(onClick = { openConditions = true }) { Text("비교 조건") }
    }
    if (mode == DiscoverMode.SIMILAR) {
        var filters by rememberSaveable { mutableStateOf(false) }
        com.example.visuallab.ui.common.Disclosure(
            "${age?.label ?: "전체 기간"} · ${promotion?.promotionLabel() ?: "전체 홍보 상태"}", filters
        ) { filters = !filters }
        if (filters) {
        Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
            (listOf(null) + ObservationAge.entries).forEach { band ->
                FilterChip(age == band, { age = band }, { Text(band?.label ?: "전체 경과 기간") })
            }
        }
        Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
            (listOf(null) + Flag.entries).forEach { flag ->
                FilterChip(promotion == flag, { promotion = flag }, { Text(flag?.promotionLabel() ?: "전체 홍보 상태") })
            }
        }
        }
        Caption("같은 조건에서도 노출·관측 시점은 다를 수 있습니다.")
    }
    if (compare) {
        val rankedGroups = result.groups.count { group -> group.any { it.rank != null } }
        Caption("${result.posts.size}건 · 순위 비교 가능 집단 ${rankedGroups}개")
        if (rankedGroups == 0) Caption("우수작 지정 보류 · 적격 게시물이 두 건 미만이거나 모두 동점입니다.")
        if (result.holdCounts.isNotEmpty()) {
            Caption(result.holdCounts.entries.joinToString(" · ") { (reason, count) -> "${reason.label} ${count}건" })
        }
    }
    if (session.references.isNotEmpty()) OutlinedButton(onClick = onSelect) {
        Text("참고작 ${session.references.size}건 · Select 열기")
    }
    val open: (PostEvidence) -> Unit = { onOpen(it.parent.parentKey) }
    val toggle: (PostEvidence) -> Unit = { model.toggleReference(bundle.bundleKey, it.parent.parentKey) }
    val other = comparisonGoal?.takeIf { it != goal }
    var comparing by remember { mutableStateOf(false) }
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Text(if (other == null) "${goal.label} · 게시물" else "${goal.label} × ${other.label}",
            Modifier.weight(1f), style = MaterialTheme.typography.titleLarge)
        Box {
            OutlinedButton(onClick = { comparing = true }) {
                Text(if (other == null) "목표 비교 ＋" else "목표 변경")
            }
            DropdownMenu(expanded = comparing, onDismissRequest = { comparing = false }) {
                DropdownMenuItem(text = { Text("단일 목표") }, onClick = { comparisonGoal = null; comparing = false })
                Goal.entries.filter { it != goal }.forEach { second ->
                    DropdownMenuItem(text = { Text("${second.label} 목표와 비교") },
                        onClick = { comparisonGoal = second; comparing = false })
                }
            }
        }
    }
    if (other != null) {
        val secondLatest = CohortRules.latest(bundle, other, unit, filter)
        val sections = when (mode) {
            DiscoverMode.HISTORY -> listOf(compareGoals(latest, secondLatest))
            DiscoverMode.SIMILAR -> {
                val secondGroups = secondLatest.filter(::matches).groupBy(::similarKey)
                latest.filter(::matches).groupBy(::similarKey).mapNotNull { (key, posts) ->
                    secondGroups[key]?.let { compareGoals(posts, it) }
                }
            }
            DiscoverMode.STRICT -> {
                val second = CohortRules.evaluate(bundle, other, unit, strictFilter, confirmed)
                result.groups.flatMap { firstGroup ->
                    second.groups.map { compareGoals(firstGroup, it) }.filter { it.eligible > 0 }
                }
            }
        }
        GoalComparisonPanel(sections, compare, bundle, session, model, goal, other, unit, open, toggle)
        if (compare && sections.none { it.eligible >= 2 }) {
            Caption("과거 성과에서 최신 관측값으로 목표별 참고작을 탐색할 수 있습니다.")
        }
    }
    if (compare) {
        TrendPanel(bundle, session, model, result, goal, unit, onOpen)
        result.groups.filter { it.any { post -> post.rank != null } }.forEach { group ->
            RankedGroup(group, bundle, session, model, goal, unit, open, toggle)
        }
    }
    val individual = when (mode) {
        DiscoverMode.HISTORY -> latest
        DiscoverMode.SIMILAR -> latest.filter(::matches)
        DiscoverMode.STRICT -> result.posts.filter { it.rank == null }
    }
    if (individual.isEmpty() && (!compare || result.posts.isEmpty())) Caption("조건에 맞는 게시물이 없습니다.")
    if (compare && individual.isNotEmpty()) Text("개별 사례", style = MaterialTheme.typography.titleMedium)
    val listing = if (mode == DiscoverMode.SIMILAR) individual.groupBy(::similarKey) else mapOf(null to individual)
    listing.forEach { (group, posts) ->
        if (group != null) Text("${group.first.label} · ${group.second.label()} · ${group.third.promotionLabel()}",
            style = MaterialTheme.typography.titleMedium)
        posts.forEach { item -> key(bundle.bundleKey, item.parent.parentKey) {
            PostCard(item, bundle, session, model, goal, unit, open, toggle, allowContext = true)
        } }
    }
    if (openConditions) ConditionsDialog(bundle, filter, onFilter) { openConditions = false }
}

@Composable
private fun RankedGroup(
    group: List<PostEvidence>, bundle: SnapshotV1, session: DiscoverSession, model: DiscoverViewModel,
    goal: Goal, unit: DisplayUnit, onOpen: (PostEvidence) -> Unit, toggle: (PostEvidence) -> Unit
) {
    val lead = group.first()
    Text("${lead.parent.mediaType.label()} · 같은 연재 · ${group.size}건", style = MaterialTheme.typography.titleMedium)
    val firstThree = group.take(3)
    val covers = firstThree.map { session.photos[it.parent.parentKey]?.takeIf { b -> b.confirmed }?.slots?.get(0) }
    if (covers.all { it != null }) Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        firstThree.forEachIndexed { index, item ->
            Column(Modifier.weight(if (index == 0) 2f else 1f).clickable { onOpen(item) }) {
                ReferencePreview(bundle.bundleKey, covers[index]!!, model, "참고작 표지", height = 122)
                Caption("${item.rank}위 · ${readingText(item, goal, unit)}")
            }
        }
    }
    group.forEach { item -> key(bundle.bundleKey, item.parent.parentKey) {
        PostCard(item, bundle, session, model, goal, unit, onOpen, toggle, showCover = false)
    } }
}

@Composable
internal fun PostCard(
    evidence: PostEvidence, bundle: SnapshotV1, session: DiscoverSession, model: DiscoverViewModel,
    goal: Goal, unit: DisplayUnit, onOpen: (PostEvidence) -> Unit,
    toggle: (PostEvidence) -> Unit, showCover: Boolean = true, allowContext: Boolean = false,
    coverFeatures: Boolean = false
) {
    val parent = evidence.parent
    var editContext by remember { mutableStateOf(false) }
    val binding = session.photos[parent.parentKey]
    val cover = binding?.takeIf { it.confirmed }?.slots?.get(0)
    val provisional = binding?.slots?.get(0)?.takeIf { it.scheme == "vlimage" && cover == null }
    Column(verticalArrangement = Arrangement.spacedBy(5.dp)) {
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            if (showCover) Box(Modifier.width(112.dp).height(144.dp).clip(RoundedCornerShape(5.dp))
                .background(MaterialTheme.colorScheme.surfaceVariant).clickable(onClickLabel = "게시물 상세") { onOpen(evidence) },
                contentAlignment = Alignment.Center) {
                val uri = cover ?: provisional
                if (uri != null) ReferencePreview(bundle.bundleKey, uri, model,
                    if (cover != null) "확인한 표지" else "API 순서 후보", height = 144)
                else Column(horizontalAlignment = Alignment.CenterHorizontally) {
                    if (parent.mediaType != MediaType.VIDEO) {
                        Text("＋", color = MaterialTheme.colorScheme.primary, style = MaterialTheme.typography.titleLarge)
                        Caption(if (binding?.slots.isNullOrEmpty()) "원본 연결" else "순서 확인 전")
                    } else Caption("영상")
                }
            }
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Caption("${parent.postedAt.kst().take(10)}  ·  ${parent.mediaType.label()}")
                Text(readingText(evidence, goal, unit), style = MaterialTheme.typography.titleMedium)
                val observed = evidence.raw
                if (observed != null) {
                    val elapsed = Duration.between(parent.postedAt, observed.observedAt)
                    Caption("게시 후 ${elapsed.toDays()}일 ${elapsed.toHours() % 24}시간")
                    Caption("관측 ${observed.observedAt.kst()}")
                } else Caption("관측 자료 없음")
                if (allowContext) Caption(parent.promoted.promotionLabel() +
                    if (parent.parentKey in session.postContexts) " · 사용자 확인" else "")
                if (cover != null) Caption("✓  표지·순서 확인")
            }
        }
        if (provisional != null) Caption("API 응답 순서 · 원 게시물과 대조하세요.")
        evidence.hold?.let { Caption("비교 보류 · ${it.label}") }
        Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
            OutlinedButton(onClick = { toggle(evidence) }) {
                Text(if (parent.parentKey in session.references) "참고작 해제" else "참고작 선택")
            }
            TextButton(onClick = { onOpen(evidence) }) { Text("게시물 상세") }
            if (allowContext) TextButton(onClick = { editContext = true }) { Text("조건 확인") }
        }
        if (cover != null && coverFeatures)
            ReferencePreview(bundle.bundleKey, cover, model, "확인한 표지", true, 174, true)
        HorizontalDivider()
    }
    if (editContext) PostContextDialog(parent, bundle.bundleKey, session, model) { editContext = false }
}

internal fun readingText(evidence: PostEvidence, goal: Goal, unit: DisplayUnit): String {
    if (unit == DisplayUnit.COUNT || goal == Goal.REACH) {
        val period = if (evidence.raw?.period == "LIFETIME") "누적" else "관측"
        return "${goal.label} $period ${evidence.raw.displayValue()}"
    }
    val value = evidence.metricReading
    val rate = if (value == null) "보류 · 같은 집계의 양수 도달 필요" else formatRatio(value.score)
    return "도달 1,000당 ${goal.label} $rate · 원수치 ${evidence.raw.displayValue()}"
}

internal fun MediaType.label() = when (this) {
    MediaType.IMAGE -> "단일 사진"
    MediaType.CAROUSEL_ALBUM -> "캐러셀"
    MediaType.VIDEO -> "영상"
}

@Composable
private fun ConditionsDialog(bundle: SnapshotV1, current: CohortFilter,
                             apply: (CohortFilter) -> Unit, dismiss: () -> Unit) {
    var draft by remember { mutableStateOf(current) }
    AlertDialog(onDismissRequest = dismiss, title = { Text("비교 조건") },
        text = {
            Column(Modifier.heightIn(max = 440.dp).verticalScroll(rememberScrollState())) {
                Text("형식")
                Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                    (listOf(null) + MediaType.entries).forEach { format ->
                        FilterChip(draft.format == format, { draft = draft.copy(format = format) },
                            { Text(format?.label() ?: "전체") })
                    }
                }
                Text("게시 기간")
                Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                    listOf(null, 30L, 90L).forEach { days ->
                        FilterChip(draft.postedDays == days, { draft = draft.copy(postedDays = days) },
                            { Text(days?.let { "최근 ${it}일" } ?: "전체") })
                    }
                }
                val series = bundle.parents.mapNotNull { it.seriesKey }.distinct()
                if (series.isNotEmpty()) {
                    Text("연재")
                    Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                        (listOf(null) + series).forEachIndexed { index, key ->
                            FilterChip(draft.seriesKey == key, { draft = draft.copy(seriesKey = key) },
                                { Text(if (index == 0) "전체" else "연재 $index") })
                        }
                    }
                }
                Caption("순위는 같은 연재·형식·집계 범위에서 비홍보·비협찬과 사진 순서가 확인된 사례에 표시합니다.")
            }
        },
        confirmButton = { TextButton(onClick = { apply(draft); dismiss() }) { Text("적용") } },
        dismissButton = { TextButton(onClick = dismiss) { Text("취소") } })
}
