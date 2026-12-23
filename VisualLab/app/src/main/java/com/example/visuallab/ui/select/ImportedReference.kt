package com.example.visuallab.ui.select

import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.LifecycleResumeEffect
import com.example.visuallab.domain.Goal
import com.example.visuallab.ui.common.Caption
import com.example.visuallab.ui.discover.*

@Composable
fun ImportedReference(
    session: DiscoverSession, model: DiscoverViewModel, goal: Goal, evidence: com.example.visuallab.domain.PostEvidence?,
    unit: com.example.visuallab.domain.DisplayUnit, preferImported: Boolean,
    content: @Composable (ReferencePhoto?) -> Unit
) {
    val bundle = session.snapshot
    if (bundle == null || session.references.isEmpty()) {
        if (session.expired) Caption("이전 참고작이 만료되었습니다. Discover에서 새 스냅샷을 열 수 있습니다.")
        content(null)
        return
    }
    val parent = session.selectedReference
    if (parent == null) {
        content(null)
        return
    }
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        var expanded by remember(bundle.bundleKey, parent) { mutableStateOf(false) }
        if (preferImported) Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            TextButton(onClick = { expanded = !expanded }) { Text(if (expanded) "접기" else "참고작 정보") }
            session.references.forEach { id ->
                val post = bundle.parents.firstOrNull { it.parentKey == id } ?: return@forEach
                FilterChip(id == parent, { model.chooseReference(bundle.bundleKey, id) },
                    { Text(post.postedAt.kst().take(10)) })
            }
        }
        if (preferImported && expanded && evidence != null) {
            Caption(readingText(evidence, goal, unit))
            evidence.raw?.let { Caption("관측 ${it.observedAt.kst()}") }
            evidence.hold?.let { Caption("비교 보류 · ${it.label}") }
        }
        val position = session.referenceSlides[parent] ?: 0
        val uri = session.photos[parent]?.takeIf { it.confirmed }?.slots?.get(position)
        if (preferImported && expanded && position != 0 && uri != null) Caption("사용자가 선택한 참고 사진 ${position + 1}")
        if (!preferImported || uri == null) {
            if (preferImported && uri == null) Caption("확인된 참고 사진이 없습니다. 성과를 참고하거나 기기 사진끼리 비교할 수 있습니다.")
            content(null)
        } else {
            var refresh by remember(bundle.bundleKey, parent, uri) { mutableIntStateOf(0) }
            LifecycleResumeEffect(bundle.bundleKey, parent, uri) {
                refresh++
                onPauseOrDispose {}
            }
            val photo by key(bundle.bundleKey, parent, uri, refresh) {
                produceState<ReferencePhoto>(ReferencePhoto.Loading) { value = model.analyze(bundle.bundleKey, uri) }
            }
            (photo as? ReferencePhoto.Failed)?.let {
                Caption("${it.reason.label} Discover에서 참고 사진을 확인하세요.")
            }
            content(photo)
        }
    }
}
