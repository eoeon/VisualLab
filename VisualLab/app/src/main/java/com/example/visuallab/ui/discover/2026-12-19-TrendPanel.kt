package com.example.visuallab.ui.discover

import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.example.visuallab.data.source.MediaType
import com.example.visuallab.data.source.SnapshotV1
import com.example.visuallab.data.source.Source
import com.example.visuallab.domain.*
import com.example.visuallab.ui.common.Caption
import java.util.UUID

@Composable
internal fun TrendPanel(
    bundle: SnapshotV1, session: DiscoverSession, model: DiscoverViewModel, result: CohortResult,
    goal: Goal, unit: DisplayUnit, onOpen: (UUID) -> Unit
) {
    var feature by rememberSaveable { mutableStateOf(TrendFeature.LUMINANCE) }
    var runKey by remember { mutableStateOf<Any?>(null) }
    val groups = remember(result) { result.groups.filter { it.firstOrNull()?.parent?.mediaType == MediaType.CAROUSEL_ALBUM } }
    val mappings = remember(groups,session.photos) {
        groups.flatten().associate { it.parent.parentKey to session.photos[it.parent.parentKey] }
    }
    // A previous result becomes invalid when the selected metric, eligible cohort or photo mapping changes.
    val selection = remember(bundle.bundleKey, groups, mappings, feature, goal, unit) { Any() }
    val computed: List<TrendResult>? by key(selection, runKey) {
        produceState<List<TrendResult>?>(null) {
            if (runKey === selection) value = groups.map { group ->
                val samples = group.map { post ->
                    val id = post.parent.parentKey
                    val amount = if (group.size >= 20) mappings[id]?.let {
                        model.trendFeature(bundle.bundleKey, it, feature)
                    } else null
                    TrendSample(id, amount, checkNotNull(post.metricReading).score)
                }
                FeatureTrend.evaluate(samples, feature.threshold)
            }
        }
    }

    Text("이미지 특징과 성과 경향", style = MaterialTheme.typography.titleMedium)
    Caption(if (bundle.source == Source.DEMO) "합성 데이터 · 개인별 관측 결과가 아닙니다."
        else "실제 API 관측값 · 같은 비교 조건의 캐러셀만 사용합니다.")
    Caption("한 번에 한 특징과 한 성과 목표를 정해 탐색합니다. 반복 비교에서 나타나는 차이는 우연일 수 있습니다.")
    Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        TrendFeature.entries.forEach { item ->
            FilterChip(item == feature, { feature = item }, { Text(item.label) })
        }
    }
    Caption("${feature.splitLabel} · ${goal.label} · ${unit.label}")
    if (result.holdCounts.isNotEmpty()) Caption(result.holdCounts.entries.joinToString(" · ") {
        "${it.key.label} ${it.value}건"
    })
    val enoughCandidates = groups.any { it.size >= 20 }
    if (!enoughCandidates) {
        Caption("표본 부족 · 같은 관측 조건의 캐러셀이 20건 미만입니다. 아래에서 개별 사례를 확인할 수 있습니다.")
        return
    }
    OutlinedButton(onClick = { runKey = selection }) { Text("선택한 조건으로 분석") }
    if (runKey === selection && computed == null) {
        LinearProgressIndicator(Modifier.fillMaxWidth())
        Caption("확인된 사진으로 특징을 계산하고 있습니다.")
    }
    computed?.forEachIndexed { index, analysis ->
        val group = groups[index]
        if (group.size < 20) {
            Caption("비교 집단 ${index + 1} · 적격 ${group.size}건 · 표본 부족")
            return@forEachIndexed
        }
        Text("비교 집단 ${index + 1} · 적격 ${group.size}건", style = MaterialTheme.typography.titleSmall)
        Caption("기준 미만 ${analysis.below.count}건 · 초과 ${analysis.above.count}건 · 동일 ${analysis.equal}건 · 특징 결측 ${analysis.unavailable}건")
        if (analysis.state == TrendState.INSUFFICIENT) {
            Caption("표본 부족 · 기준 미만과 초과에 각각 최소 10건이 필요합니다.")
            return@forEachIndexed
        }
        listOf("기준 미만" to analysis.below, "기준 초과" to analysis.above).forEach { (label,s) ->
            Caption("$label · 중앙값 ${formatRatio(s.median!!)} · 사분위 범위 ${formatRatio(s.q1!!)}–${formatRatio(s.q3!!)}")
        }
        when (analysis.state) {
            TrendState.TIED -> Caption("동률 · 방향과 반례 표시 보류")
            TrendState.UNSTABLE -> Caption("불안정 · 한 건 제외 시 방향이 바뀌거나 동률이 됩니다.")
            TrendState.STABLE -> {
                val higher = if (analysis.higherSide > 0) "기준 초과" else "기준 미만"
                val denominator = if (analysis.higherSide > 0) analysis.below.count else analysis.above.count
                Caption("관측 중앙값이 더 높은 쪽은 $higher · 반례 ${analysis.exceptions.size}/$denominator")
                analysis.exceptions.forEach { item ->
                    val post = group.first { it.parent.parentKey == item.parent }
                    TextButton(onClick = { onOpen(item.parent) }) {
                        Text("${post.parent.postedAt.kst()} · ${formatRatio(item.score)} · 게시물 보기")
                    }
                    TextButton(onClick = { model.toggleReference(bundle.bundleKey, item.parent) }) {
                        Text(if (item.parent in session.references) "참고작 해제" else "참고작 선택")
                    }
                }
            }
            TrendState.INSUFFICIENT -> Unit
        }
    }
}
