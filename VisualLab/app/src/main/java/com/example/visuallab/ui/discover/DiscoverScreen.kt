package com.example.visuallab.ui.discover

import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.*
import androidx.compose.ui.unit.dp
import com.example.visuallab.ui.*
import com.example.visuallab.ui.common.*
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.ui.semantics.Role
import java.text.NumberFormat
import java.util.Locale

@Composable
fun DiscoverScreen(
    selected: Int, onGoal: (Int) -> Unit, hasSession: Boolean,
    importer: @Composable () -> Unit, importedContent: @Composable () -> Unit
) {
    Page("Discover") {
        importer()
        importedContent()
        if (hasSession) return@Page
        if (Examples.goals.isEmpty()) {
            Caption("가져온 게시물이 없습니다.")
            return@Page
        }
        val goal = Examples.goals[selected]
        val order = goal.values.indices.sortedByDescending { goal.values[it] }
        val format = NumberFormat.getIntegerInstance(Locale.KOREA)
        val colors = MaterialTheme.colorScheme
        Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).selectableGroup(),
            horizontalArrangement = Arrangement.spacedBy(14.dp)) {
            Examples.goals.forEachIndexed { index, item ->
                val active = selected == index
                Column(Modifier.selectable(active, role = Role.Tab, onClick = { onGoal(index) })
                    .width(IntrinsicSize.Max).widthIn(min = 48.dp),
                    horizontalAlignment = Alignment.CenterHorizontally) {
                    Box(Modifier.heightIn(min = 46.dp), contentAlignment = Alignment.Center) {
                        Text(item.label, style = MaterialTheme.typography.bodyLarge,
                            color = if (active) colors.primary else colors.onSurfaceVariant)
                    }
                    HorizontalDivider(thickness = 2.dp,
                        color = if (active) colors.primary else colors.outlineVariant)
                }
            }
        }
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
            Caption("게시 후 7일 · 예시 5건")
            Caption(goal.label + "순")
        }
        Row(Modifier.fillMaxWidth().aspectRatio(1.21f),
            horizontalArrangement = Arrangement.spacedBy(4.dp)) {
            PhotoTile(Examples.photos[order.first()], Modifier.weight(2f).fillMaxHeight(),
                format.format(goal.values[order.first()]) + goal.unit)
            Column(Modifier.weight(1f).fillMaxHeight(),
                verticalArrangement = Arrangement.spacedBy(4.dp)) {
                order.drop(1).take(2).forEach { i ->
                    PhotoTile(Examples.photos[i], Modifier.weight(1f).fillMaxWidth(),
                        format.format(goal.values[i]) + goal.unit)
                }
            }
        }
        Text(Examples.photos[order.first()].title, style = MaterialTheme.typography.titleLarge)
        HorizontalDivider()
        Text("목표별 대표 사진", style = MaterialTheme.typography.titleMedium)
        val other = if (selected == 0) 1 else 0
        Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            listOf(goal, Examples.goals[other]).forEach { item ->
                val best = item.values.indices.maxBy { item.values[it] }
                Row(Modifier.weight(1f), verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    PhotoTile(Examples.photos[best], Modifier.width(48.dp).aspectRatio(.8f))
                    Column {
                        Caption(item.label + " 1위")
                        Text(format.format(item.values[best]) + item.unit,
                            style = MaterialTheme.typography.titleMedium)
                    }
                }
            }
        }
    }
}
