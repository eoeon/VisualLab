package com.example.visuallab.ui.common

import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.*
import androidx.compose.ui.geometry.*
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.example.visuallab.R
import com.example.visuallab.ui.Examples

enum class Tab { Discover, Select, Compose }

@Composable
private fun TabIcon(tab: Tab) {
    val color = LocalContentColor.current
    Canvas(Modifier.size(22.dp)) {
        val u = size.width / 24
        fun cell(x: Int, y: Int, w: Int, h: Int) {
            drawRect(color, Offset(x * u, y * u), Size(w * u, h * u), style = Stroke(1.7f * u))
        }
        when (tab) {
            Tab.Discover -> {
                cell(2, 3, 12, 11)
                cell(17, 3, 5, 11)
                cell(2, 17, 20, 4)
            }
            Tab.Select -> { cell(2, 4, 8, 16); cell(14, 4, 8, 16) }
            Tab.Compose -> repeat(3) { cell(2 + 8 * it, 5, 4, 14) }
        }
    }
}

@Composable
fun LabScaffold(current: Tab, showExamples: Boolean, demoSession: Boolean, onLibrary: () -> Unit,
                navigate: (Tab) -> Unit, secondary: String? = null, back: () -> Unit = {}, content: @Composable () -> Unit) {
    val colors = MaterialTheme.colorScheme
    Scaffold(
        topBar = {
            Row(Modifier.fillMaxWidth().statusBarsPadding().heightIn(min = 62.dp)
                .padding(horizontal = 20.dp), verticalAlignment = Alignment.CenterVertically) {
                Icon(painterResource(R.drawable.ic_lab), null, tint = colors.primary)
                Spacer(Modifier.width(8.dp))
                Text("Visual Lab", style = MaterialTheme.typography.titleLarge)
                Spacer(Modifier.weight(1f))
                if (demoSession || showExamples && Examples.photos.isNotEmpty()) {
                    Text("가상 데이터", style = MaterialTheme.typography.labelMedium,
                        color = colors.primary)
                }
                if (secondary == "library") TextButton(onClick = back) { Text("돌아가기") }
                else if (secondary == null) TextButton(onClick = onLibrary) { Text("보관함") }
            }
        },
        bottomBar = {
            if (secondary != null) Spacer(Modifier.navigationBarsPadding())
            else Column(Modifier.navigationBarsPadding()) {
                HorizontalDivider(color = colors.outlineVariant)
                Row(Modifier.fillMaxWidth().selectableGroup()) {
                    Tab.entries.forEach { tab ->
                        val active = tab == current
                        val tint = if (active) colors.primary else colors.onSurfaceVariant
                        CompositionLocalProvider(LocalContentColor provides tint) {
                            Column(Modifier.weight(1f).selectable(active, role = Role.Tab,
                                onClick = { navigate(tab) }).heightIn(min = 66.dp).padding(8.dp),
                                horizontalAlignment = Alignment.CenterHorizontally,
                                verticalArrangement = Arrangement.spacedBy(4.dp, Alignment.CenterVertically)) {
                                TabIcon(tab)
                                Text(tab.name, style = MaterialTheme.typography.labelMedium,
                                    fontWeight = if (active) FontWeight.Bold else FontWeight.Medium)
                            }
                        }
                    }
                }
            }
        }
    ) { insets -> Box(Modifier.padding(insets)) { content() } }
}
