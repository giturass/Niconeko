package io.ericlee.niconeko.ui.player

import androidx.core.content.edit
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp

data class DanmakuSettings(
    val enabled: Boolean = true,
    val opacity: Float = 0.85f,
    val textScale: Float = 1f,
    val areaFraction: Float = 0.5f,
    val density: Float = 0.6f,
    val speedScale: Float = 1f,
    val showScroll: Boolean = true,
    val showTop: Boolean = true,
    val showBottom: Boolean = true,
    val showColored: Boolean = true,
    val blockedWords: Set<String> = emptySet(),
    val translateComments: Boolean = false,
    val translateOutgoingToJapanese: Boolean = false,
)

@Composable
fun rememberDanmakuSettings(): MutableState<DanmakuSettings> {
    val context = LocalContext.current
    val preferences = remember(context) { context.getSharedPreferences("danmaku", android.content.Context.MODE_PRIVATE) }
    val state = remember(preferences) {
        mutableStateOf(DanmakuSettings(
            enabled = preferences.getBoolean("enabled", true),
            opacity = preferences.getFloat("opacity", 0.85f).coerceIn(0.2f, 1f),
            textScale = preferences.getFloat("textScale", 1f).coerceIn(0.7f, 1.5f),
            areaFraction = preferences.getFloat("areaFraction", 0.5f).coerceIn(0.25f, 1f),
            density = preferences.getFloat("density", 0.6f).coerceIn(0.1f, 1f),
            speedScale = preferences.getFloat("speedScale", 1f).coerceIn(0.5f, 1.5f),
            showScroll = preferences.getBoolean("showScroll", true),
            showTop = preferences.getBoolean("showTop", true),
            showBottom = preferences.getBoolean("showBottom", true),
            showColored = preferences.getBoolean("showColored", true),
            blockedWords = preferences.getStringSet("blockedWords", emptySet()).orEmpty().toSet(),
        ))
    }
    LaunchedEffect(state.value) {
        val settings = state.value
        preferences.edit {
            putBoolean("enabled", settings.enabled)
            putFloat("opacity", settings.opacity)
            putFloat("textScale", settings.textScale)
            putFloat("areaFraction", settings.areaFraction)
            putFloat("density", settings.density)
            putFloat("speedScale", settings.speedScale)
            putBoolean("showScroll", settings.showScroll)
            putBoolean("showTop", settings.showTop)
            putBoolean("showBottom", settings.showBottom)
            putBoolean("showColored", settings.showColored)
            putStringSet("blockedWords", settings.blockedWords.toSet())
        }
    }
    return state
}

@Composable
private fun DanmakuSlider(
    value: Float,
    range: ClosedFloatingPointRange<Float>,
    steps: Int = 0,
    onChange: (Float) -> Unit,
) {
    val state = remember(range, steps) { SliderState(value, steps, range) }
    state.value = value
    Slider(state = state, onValueChange = onChange)
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun DanmakuSettingsPanel(settings: DanmakuSettings, onChange: (DanmakuSettings) -> Unit) {
    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
            Text("显示弹幕", style = MaterialTheme.typography.titleMedium, modifier = Modifier.weight(1f))
            Switch(settings.enabled, { onChange(settings.copy(enabled = it)) })
        }
        Text("透明度 ${(settings.opacity * 100).toInt()}%", style = MaterialTheme.typography.labelLarge)
        DanmakuSlider(settings.opacity, 0.2f..1f) { onChange(settings.copy(opacity = it)) }
        Text("字号 ${(settings.textScale * 100).toInt()}%", style = MaterialTheme.typography.labelLarge)
        DanmakuSlider(settings.textScale, 0.7f..1.5f) { onChange(settings.copy(textScale = it)) }
        Text("滚动速度 ${(settings.speedScale * 100).toInt()}%", style = MaterialTheme.typography.labelLarge)
        DanmakuSlider(settings.speedScale, 0.5f..1.5f) { onChange(settings.copy(speedScale = it)) }
        Text("密度 ${(settings.density * 100).toInt()}%", style = MaterialTheme.typography.labelLarge)
        DanmakuSlider(settings.density, 0.1f..1f) { onChange(settings.copy(density = it)) }
        Text("显示区域 ${(settings.areaFraction * 100).toInt()}%", style = MaterialTheme.typography.labelLarge)
        DanmakuSlider(settings.areaFraction, 0.25f..1f, steps = 2) { onChange(settings.copy(areaFraction = it)) }
        Text("弹幕类型", style = MaterialTheme.typography.labelLarge)
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            FilterChip(settings.showScroll, { onChange(settings.copy(showScroll = !settings.showScroll)) }, label = { Text("滚动") })
            FilterChip(settings.showTop, { onChange(settings.copy(showTop = !settings.showTop)) }, label = { Text("顶部") })
            FilterChip(settings.showBottom, { onChange(settings.copy(showBottom = !settings.showBottom)) }, label = { Text("底部") })
            FilterChip(settings.showColored, { onChange(settings.copy(showColored = !settings.showColored)) }, label = { Text("彩色") })
        }
        var words by remember { mutableStateOf(settings.blockedWords.joinToString("，")) }
        LaunchedEffect(settings.blockedWords) {
            val parsed = words.split(',', '，', '\n').map(String::trim).filter(String::isNotEmpty).toSet()
            if (parsed != settings.blockedWords) words = settings.blockedWords.joinToString("，")
        }
        OutlinedTextField(words, {
            words = it
            onChange(settings.copy(blockedWords = it.split(',', '，', '\n').map(String::trim).filter(String::isNotEmpty).toSet()))
        }, modifier = Modifier.fillMaxWidth(), label = { Text("屏蔽关键词") }, maxLines = 3)
    }
}
