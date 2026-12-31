package io.ericlee.niconeko.ui.player

import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.media3.common.Player
import io.ericlee.niconeko.ui.components.NicoIcon
import io.ericlee.niconeko.ui.components.NicoSymbol
import java.util.Locale

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
internal fun PlayerSettingsSheet(
    panel: PlayerPanel?, onPanelChange: (PlayerPanel?) -> Unit,
    isLive: Boolean, minimized: Boolean, inPictureInPicture: Boolean,
    speed: Float, onSpeedChange: (Float) -> Unit,
    quality: Int, availableHeights: List<Int>, onQualityChange: (Int) -> Unit,
    fit: PlayerVideoFit, onFitChange: (PlayerVideoFit) -> Unit,
    danmaku: DanmakuSettings, onDanmakuChange: (DanmakuSettings) -> Unit,
    commentError: String?, onRetryComments: () -> Unit,
    sleepMinutes: Int, onTimerChange: (Int) -> Unit,
    repeatMode: Int, onRepeatChange: (Int) -> Unit,
) {
    if (!isLive && !minimized && !inPictureInPicture && panel == PlayerPanel.Speed) AlertDialog(onDismissRequest = { onPanelChange(null) },
        title = { Text("播放速度") }, text = {
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                (1..8).map { it * 0.25f }.forEach { value ->
                    FilterChip(speed == value, { onSpeedChange(value); onPanelChange(null) },
                        label = { Text("${String.format(Locale.ROOT, "%.2f", value).trimEnd('0').trimEnd('.')}×") })
                }
            }
        }, confirmButton = { TextButton(onClick = { onSpeedChange(1f); onPanelChange(null) }) { Text("默认速度") } },
        dismissButton = { TextButton(onClick = { onPanelChange(null) }) { Text("取消") } })
    else panel?.takeUnless { minimized || inPictureInPicture }?.let { currentPanel ->
        ModalBottomSheet(onDismissRequest = { onPanelChange(null) },
            sheetState = rememberBottomSheetState(
                initialValue = SheetValue.Hidden,
                enabledValues = setOf(SheetValue.Hidden, SheetValue.Expanded),
            ),
            shape = RoundedCornerShape(topStart = 28.dp, topEnd = 28.dp)) {
            Column(Modifier.fillMaxWidth().heightIn(max = 480.dp).verticalScroll(rememberScrollState()).padding(horizontal = 20.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(currentPanel.label, style = MaterialTheme.typography.titleMedium, modifier = Modifier.weight(1f))
                    TextButton(onClick = { onPanelChange(null) }) { Text("完成") }
                }
                when (currentPanel) {
                    PlayerPanel.More -> {
                        val total = if (!isLive) 5 else 4
                        io.ericlee.niconeko.ui.components.SegmentedCardGroup {
                            PlayerSettingRow(0, total, "选择画质", if (quality == 0) "自动" else "最高 ${quality}p", NicoSymbol.Tv) { onPanelChange(PlayerPanel.Quality) }
                            PlayerSettingRow(1, total, "画面比例", fit.label, NicoSymbol.Tune) { onPanelChange(PlayerPanel.Fit) }
                            PlayerSettingRow(2, total, "弹幕设置", if (danmaku.enabled) "已开启" else "已关闭", NicoSymbol.Comment) { onPanelChange(PlayerPanel.Danmaku) }
                            PlayerSettingRow(3, total, "定时暂停", if (sleepMinutes == 0) "关闭" else "$sleepMinutes 分钟", NicoSymbol.WatchLater) { onPanelChange(PlayerPanel.Timer) }
                            if (!isLive) PlayerSettingRow(4, total, "播放顺序", if (repeatMode == Player.REPEAT_MODE_ONE) "单曲循环" else "播完暂停", NicoSymbol.Refresh) { onPanelChange(PlayerPanel.Repeat) }
                        }
                    }
                    PlayerPanel.Quality -> {
                        val heights = (availableHeights + quality)
                            .filter { it > 0 && it < Int.MAX_VALUE }.distinct().sortedDescending()
                        val options = listOf(0) + heights
                        io.ericlee.niconeko.ui.components.SegmentedCardGroup {
                            options.forEachIndexed { index, height ->
                                PlayerOptionRow(
                                    index = index,
                                    count = options.size,
                                    label = if (height == 0) "自动画质" else "最高 ${height}p",
                                    selected = quality == height,
                                    onClick = { onQualityChange(height); onPanelChange(null) },
                                )
                            }
                        }
                    }
                    PlayerPanel.Fit -> {
                        val entries = PlayerVideoFit.entries
                        io.ericlee.niconeko.ui.components.SegmentedCardGroup {
                            entries.forEachIndexed { index, value ->
                                PlayerOptionRow(
                                    index = index,
                                    count = entries.size,
                                    label = value.label,
                                    selected = fit == value,
                                    onClick = {
                                        onFitChange(value)
                                        onPanelChange(null)
                                    },
                                )
                            }
                        }
                    }
                    PlayerPanel.Danmaku -> {
                        commentError?.let { message ->
                            Text(message, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall)
                            TextButton(onClick = { onRetryComments() }) { Text("重试") }
                        }
                        DanmakuSettingsPanel(danmaku, onDanmakuChange)
                    }
                    PlayerPanel.Timer -> {
                        val timers = listOf(0, 15, 30, 60)
                        io.ericlee.niconeko.ui.components.SegmentedCardGroup {
                            timers.forEachIndexed { index, minutes ->
                                PlayerOptionRow(
                                    index = index,
                                    count = timers.size,
                                    label = if (minutes == 0) "关闭" else "$minutes 分钟后暂停",
                                    selected = sleepMinutes == minutes,
                                    onClick = {
                                        onTimerChange(minutes)
                                        onPanelChange(null)
                                    },
                                )
                            }
                        }
                    }
                    PlayerPanel.Repeat -> {
                        val modes = listOf(Player.REPEAT_MODE_OFF, Player.REPEAT_MODE_ONE)
                        io.ericlee.niconeko.ui.components.SegmentedCardGroup {
                            modes.forEachIndexed { index, mode ->
                                PlayerOptionRow(
                                    index = index,
                                    count = modes.size,
                                    label = if (mode == Player.REPEAT_MODE_ONE) "单曲循环" else "播完暂停",
                                    selected = repeatMode == mode,
                                    onClick = {
                                        onRepeatChange(mode)
                                        onPanelChange(null)
                                    },
                                )
                            }
                        }
                    }
                    PlayerPanel.Speed -> Unit
                }
                Spacer(Modifier.height(20.dp))
            }
        }
    }

}

internal enum class PlayerPanel(val label: String) {
    More("播放设置"), Speed("播放速度"), Quality("选择画质"), Fit("画面比例"), Danmaku("弹幕设置"), Timer("定时暂停"), Repeat("播放顺序"),
}

@Composable
private fun PlayerSettingRow(index: Int, count: Int, title: String, value: String, icon: NicoSymbol, onClick: () -> Unit) {
    io.ericlee.niconeko.ui.components.SegmentedCardItem(
        index = index,
        count = count,
        onClick = onClick,
        containerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
    ) {
        Row(
            modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 14.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            Surface(
                shape = CircleShape,
                color = MaterialTheme.colorScheme.secondaryContainer,
                contentColor = MaterialTheme.colorScheme.onSecondaryContainer,
                modifier = Modifier.size(36.dp),
            ) {
                Box(contentAlignment = Alignment.Center) {
                    NicoIcon(icon, modifier = Modifier.size(18.dp))
                }
            }
            Text(title, style = MaterialTheme.typography.bodyLarge, modifier = Modifier.weight(1f))
            Text(value, style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

@Composable
private fun PlayerOptionRow(index: Int, count: Int, label: String, selected: Boolean, onClick: () -> Unit) {
    io.ericlee.niconeko.ui.components.SegmentedCardItem(
        index = index,
        count = count,
        onClick = onClick,
        containerColor = if (selected) MaterialTheme.colorScheme.secondaryContainer else MaterialTheme.colorScheme.surfaceContainerHigh,
    ) {
        Row(
            modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 14.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Text(
                text = label,
                style = MaterialTheme.typography.bodyLarge,
                color = if (selected) MaterialTheme.colorScheme.onSecondaryContainer else MaterialTheme.colorScheme.onSurface,
                modifier = Modifier.weight(1f),
            )
            RadioButton(selected = selected, onClick = null)
        }
    }
}
