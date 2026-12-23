package com.example.visuallab.ui.common

import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.*
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.*
import androidx.compose.ui.unit.dp
import com.example.visuallab.ui.PreviewPhoto

@Composable
fun Caption(text: String, modifier: Modifier = Modifier) {
    Text(text, modifier, style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant)
}

@Composable
fun PhotoTile(
    photo: PreviewPhoto,
    modifier: Modifier,
    label: String? = null,
    active: Boolean = false,
    onTap: (() -> Unit)? = null
) {
    val shape = RoundedCornerShape(4.dp)
    val accent = MaterialTheme.colorScheme.primary
    val touch = if (onTap == null) Modifier else Modifier
        .semantics { selected = active }.clickable(role = Role.Button, onClick = onTap)
    val frame = if (active) Modifier.border(3.dp, accent, shape).padding(5.dp) else Modifier
    Box(modifier.then(touch).then(frame).clip(shape)) {
        Image(painterResource(photo.image), photo.title, Modifier.fillMaxSize(),
            contentScale = ContentScale.Crop)
        if (label != null) {
            Text(label, Modifier.align(Alignment.BottomStart).padding(7.dp)
                .background(Color.Black.copy(alpha = .74f), shape)
                .padding(horizontal = 8.dp, vertical = 4.dp),
                color = Color.White, style = MaterialTheme.typography.labelMedium)
        }
        if (active) {
            Text("✓", Modifier.align(Alignment.TopEnd).background(accent)
                .padding(horizontal = 5.dp, vertical = 2.dp),
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onPrimary)
        }
    }
}

@Composable
fun Page(
    title: String,
    action: (@Composable () -> Unit)? = null,
    footer: (@Composable () -> Unit)? = null,
    content: @Composable ColumnScope.() -> Unit
) {
    val narrow = androidx.compose.ui.platform.LocalConfiguration.current.screenWidthDp < 360
    val edge = if (narrow) 14.dp else 20.dp
    Column(Modifier.fillMaxSize().imePadding()) {
      Column(Modifier.weight(1f).fillMaxWidth().verticalScroll(rememberScrollState())
        .padding(horizontal = edge).padding(top = 4.dp, bottom = 24.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Text(title, style = MaterialTheme.typography.headlineLarge,
                modifier = Modifier.weight(1f).semantics { heading() })
            action?.invoke()
        }
        content()
      }
      if (footer != null) {
          HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
          Column(Modifier.fillMaxWidth().padding(horizontal = edge, vertical = 8.dp),
              verticalArrangement = Arrangement.spacedBy(4.dp)) { footer() }
      }
    }
}

@Composable
fun PrimaryAction(label: String, enabled: Boolean = true, onClick: () -> Unit) {
    Button(onClick, enabled = enabled, modifier = Modifier.fillMaxWidth().heightIn(min = 50.dp),
        shape = RoundedCornerShape(9.dp)) { Text(label, style = MaterialTheme.typography.titleMedium) }
}

@Composable
fun Disclosure(title: String, expanded: Boolean, change: () -> Unit) {
    Row(Modifier.fillMaxWidth().clickable(role = Role.Button, onClick = change)
        .heightIn(min = 48.dp).semantics { stateDescription = if (expanded) "펼침" else "접힘" },
        verticalAlignment = Alignment.CenterVertically) {
        Text(title, Modifier.weight(1f), style = MaterialTheme.typography.titleMedium)
        Text(if (expanded) "접기  −" else "보기  ＋", color = MaterialTheme.colorScheme.primary,
            style = MaterialTheme.typography.bodyLarge)
    }
}
