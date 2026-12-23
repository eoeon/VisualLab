package com.example.visuallab.ui.discover

import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.ui.Alignment
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.example.visuallab.data.source.Flag
import com.example.visuallab.data.source.Parent
import com.example.visuallab.data.source.SnapshotV1
import com.example.visuallab.domain.*
import com.example.visuallab.ui.common.Caption
import java.util.Locale
import java.util.UUID

internal fun Flag.promotionLabel() = when (this) {
    Flag.NO -> "홍보 없음 확인"
    Flag.YES -> "홍보 있음"
    Flag.UNKNOWN -> "홍보 미확인"
}

internal fun similarKey(post: PostEvidence) =
    Triple(ObservationAge.of(post), post.parent.mediaType, post.parent.promoted)

@Composable
internal fun PostContextDialog(parent: Parent, key: UUID, session: DiscoverSession,
                               model: DiscoverViewModel, dismiss: () -> Unit) {
    var draft by remember { mutableStateOf(PostContext.from(parent)) }
    var series by remember { mutableStateOf(session.seriesNames[parent.seriesKey].orEmpty()) }
    AlertDialog(onDismissRequest = dismiss, title = { Text("게시물 조건 확인") }, text = {
        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
            FlagPicker("홍보", draft.promoted) { draft = draft.copy(promoted = it) }
            FlagPicker("협찬", draft.sponsored) { draft = draft.copy(sponsored = it) }
            FlagPicker("재게시", draft.reposted) { draft = draft.copy(reposted = it) }
            OutlinedTextField(series, { series = it.take(40) }, label = { Text("연재 이름") }, singleLine = true)
            Caption("같은 연재에는 같은 이름을 입력하세요. 직접 확인한 조건은 이 수집 세션 동안 사용됩니다.")
        }
    }, confirmButton = { TextButton(onClick = {
        model.confirmContext(key, parent.parentKey, draft, series)
        dismiss()
    }) { Text("적용") } }, dismissButton = { TextButton(onClick = dismiss) { Text("취소") } })
}

@Composable
private fun FlagPicker(label: String, value: Flag, onChange: (Flag) -> Unit) {
    Text(label)
    Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
        listOf(Flag.UNKNOWN to "미확인", Flag.NO to "없음", Flag.YES to "있음").forEach { (flag, text) ->
            FilterChip(value == flag, { onChange(flag) }, { Text(text) })
        }
    }
}

@Composable
internal fun GoalComparisonPanel(
    sections: List<GoalComparison>, strict: Boolean, bundle: SnapshotV1, session: DiscoverSession,
    model: DiscoverViewModel, first: Goal, second: Goal, unit: DisplayUnit,
    open: (PostEvidence) -> Unit, toggle: (PostEvidence) -> Unit
) {
    Text(if (strict) "목표별 우수 사례" else "목표별 참고 사례", style = MaterialTheme.typography.titleMedium)
    val comparable = sections.filter { it.eligible >= 2 }
    if (comparable.isEmpty()) Caption("두 목표에 유효한 공통 게시물 2건이 필요합니다.")
    comparable.forEach { section ->
        Caption("공통 게시물 ${section.eligible}건 · 양쪽 상위 사례에 포함 ${section.overlap.size}건")
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            listOf(Triple(first, section.first, section.firstAllTied),
                Triple(second, section.second, section.secondAllTied)).forEach { (goal, posts, tied) ->
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text(goal.label, style = MaterialTheme.typography.titleMedium, color = MaterialTheme.colorScheme.primary)
                    if (tied) Caption("전체 동률 · 지정 보류")
                    if (posts.size > 1) Caption("공동 1위 · ${posts.size}건")
                    posts.forEach { post ->
                        val id = post.parent.parentKey
                        val uri = session.photos[id]?.takeIf { it.confirmed }?.slots?.get(0)
                        Box(Modifier.fillMaxWidth().height(136.dp).background(MaterialTheme.colorScheme.surfaceVariant)
                            .clickable(onClickLabel = "게시물 상세") { open(post) }, contentAlignment = Alignment.Center) {
                            if (uri == null) Caption("확인된 표지 없음")
                            else ReferencePreview(bundle.bundleKey, uri, model, "${goal.label} 대표 표지", height = 136)
                        }
                        Text(readingText(post, goal, unit), style = MaterialTheme.typography.titleMedium)
                        Caption(post.parent.postedAt.kst().take(10) + if (id in section.overlap) " · 공통" else "")
                        OutlinedButton(onClick = { toggle(post) }) {
                            Text(if (id in session.references) "참고작 해제" else "참고작 선택")
                        }
                    }
                }
            }
        }
        var expanded by rememberSaveable(first, second, section) { mutableStateOf(false) }
        com.example.visuallab.ui.common.Disclosure("관측 조건과 표지 분석", expanded) { expanded = !expanded }
        if (expanded) for ((goal, posts, tied) in listOf(Triple(first, section.first, section.firstAllTied),
            Triple(second, section.second, section.secondAllTied))) {
            Text(goal.label, style = MaterialTheme.typography.titleSmall)
            if (tied) Caption("전체 동률 · 우수 사례 지정 보류")
            val covers = posts.mapNotNull { session.photos[it.parent.parentKey]?.takeIf { b -> b.confirmed }?.slots?.get(0) }
            if (covers.isNotEmpty()) {
                val median by produceState<Double?>(null, bundle.bundleKey, covers) {
                    val brightness = covers.mapNotNull {
                        (model.analyze(bundle.bundleKey, it) as? ReferencePhoto.Ready)?.analysis?.pixels?.luminance
                    }.sorted()
                    value = if (brightness.size == covers.size) {
                        (brightness[(brightness.size - 1) / 2] + brightness[brightness.size / 2]) / 2
                    } else null
                }
                median?.let { Caption("확인된 표지 ${covers.size}/${posts.size}장의 밝기 중앙값 " +
                    String.format(Locale.ROOT, "%.3f", it)) }
            }
            posts.forEach { post ->
                if (post.parent.parentKey in section.overlap) Caption("공통 사례")
                post.metricReading?.reach?.let { Caption("분모 · 도달 ${formatRatio(it.toBigDecimal())}") }
                if (goal != Goal.REACH && unit == DisplayUnit.PER_THOUSAND) {
                    Caption("도달 1,000당 ${goal.label} 횟수")
                }
                PostCard(post, bundle, session, model, goal, unit, open, toggle, showCover = false, coverFeatures = true)
            }
        }
    }
}
