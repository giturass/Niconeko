package io.ericlee.niconeko.ui.player

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.media3.common.Player
import io.ericlee.niconeko.ui.components.NicoIcon
import io.ericlee.niconeko.ui.components.NicoSymbol
import io.ericlee.niconeko.ui.components.SegmentedCardGroup
import io.ericlee.niconeko.ui.components.SegmentedCardItem
import java.util.Locale

internal enum class PlayerPanel(val label: String) {
    More("播放设置"),
    Speed("播放速度"),
    Quality("选择画质"),
    Fit("画面比例"),
    Danmaku("弹幕设置"),
    Timer("定时暂停"),
    Repeat("播放顺序"),
}

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
internal fun PlayerSettingsPanels(
    panel: PlayerPanel?,
    isLive: Boolean,
    minimized: Boolean,
    inPictureInPicture: Boolean,
    speed: Float,
    quality: Int,
    availableHeights: List<Int>,
    fit: PlayerVideoFit,
    danmaku: DanmakuSettings,
    sleepMinutes: Int,
    repeatMode: Int,
    displayedCommentError: String?,
    onSelectPanel: (PlayerPanel?) -> Unit,
    onChangeSpeed: (Float) -> Unit,
    onChangeQuality: (Int) -> Unit,
    onChangeFit: (PlayerVideoFit) -> Unit,
    onDanmakuChange: (DanmakuSettings) -> Unit,
    onRefreshComments: () -> Unit,
    onSetSleepTimer: (Int) -> Unit,
    onChangeRepeatMode: (Int) -> Unit,
) {
    if (minimized || inPictureInPicture) return
    if (!isLive && panel == PlayerPanel.Speed) {
        AlertDialog(
            onDismissRequest = { onSelectPanel(null) },
            title = { Text("播放速度") },
            text = {
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    (1..8).map { it * 0.25f }.forEach { value ->
                        FilterChip(
                            selected = speed == value,
                            onClick = { onChangeSpeed(value); onSelectPanel(null) },
                            label = { Text("${String.format(Locale.ROOT, "%.2f", value).trimEnd('0').trimEnd('.')}×") },
                        )
                    }
                }
            },
            confirmButton = {
                TextButton(onClick = { onChangeSpeed(1f); onSelectPanel(null) }) { Text("默认速度") }
            },
            dismissButton = {
                TextButton(onClick = { onSelectPanel(null) }) { Text("取消") }
            },
        )
        return
    }
    val currentPanel = panel ?: return
    ModalBottomSheet(
        onDismissRequest = { onSelectPanel(null) },
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
        shape = RoundedCornerShape(topStart = 28.dp, topEnd = 28.dp),
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(max = 480.dp)
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 20.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(currentPanel.label, style = MaterialTheme.typography.titleMedium, modifier = Modifier.weight(1f))
                TextButton(onClick = { onSelectPanel(null) }) { Text("完成") }
            }
            when (currentPanel) {
                PlayerPanel.More -> {
                    val total = if (!isLive) 5 else 4
                    SegmentedCardGroup {
                        PlayerSettingRow(0, total, "选择画质", if (quality == 0) "自动" else "最高 ${quality}p", NicoSymbol.Tv) {
                            onSelectPanel(PlayerPanel.Quality)
                        }
                        PlayerSettingRow(1, total, "画面比例", fit.label, NicoSymbol.Tune) {
                            onSelectPanel(PlayerPanel.Fit)
                        }
                        PlayerSettingRow(2, total, "弹幕设置", if (danmaku.enabled) "已开启" else "已关闭", NicoSymbol.Comment) {
                            onSelectPanel(PlayerPanel.Danmaku)
                        }
                        PlayerSettingRow(3, total, "定时暂停", if (sleepMinutes == 0) "关闭" else "$sleepMinutes 分钟", NicoSymbol.WatchLater) {
                            onSelectPanel(PlayerPanel.Timer)
                        }
                        if (!isLive) {
                            PlayerSettingRow(4, total, "播放顺序", if (repeatMode == Player.REPEAT_MODE_ONE) "单曲循环" else "播完暂停", NicoSymbol.Refresh) {
                                onSelectPanel(PlayerPanel.Repeat)
                            }
                        }
                    }
                }
                PlayerPanel.Quality -> {
                    val heights = (availableHeights + quality)
                        .filter { it > 0 && it < Int.MAX_VALUE }.distinct().sortedDescending()
                    val options = listOf(0) + heights
                    SegmentedCardGroup {
                        options.forEachIndexed { index, height ->
                            PlayerOptionRow(
                                index = index,
                                count = options.size,
                                label = if (height == 0) "自动画质" else "最高 ${height}p",
                                selected = quality == height,
                                onClick = { onChangeQuality(height); onSelectPanel(null) },
                            )
                        }
                    }
                }
                PlayerPanel.Fit -> {
                    val entries = PlayerVideoFit.entries
                    SegmentedCardGroup {
                        entries.forEachIndexed { index, value ->
                            PlayerOptionRow(
                                index = index,
                                count = entries.size,
                                label = value.label,
                                selected = fit == value,
                                onClick = { onChangeFit(value); onSelectPanel(null) },
                            )
                        }
                    }
                }
                PlayerPanel.Danmaku -> {
                    displayedCommentError?.let { message ->
                        Text(message, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall)
                        TextButton(onClick = onRefreshComments) { Text("重试") }
                    }
                    DanmakuSettingsPanel(danmaku, onDanmakuChange)
                }
                PlayerPanel.Timer -> {
                    val timers = listOf(0, 15, 30, 60)
                    SegmentedCardGroup {
                        timers.forEachIndexed { index, minutes ->
                            PlayerOptionRow(
                                index = index,
                                count = timers.size,
                                label = if (minutes == 0) "关闭" else "$minutes 分钟后暂停",
                                selected = sleepMinutes == minutes,
                                onClick = { onSetSleepTimer(minutes); onSelectPanel(null) },
                            )
                        }
                    }
                }
                PlayerPanel.Repeat -> {
                    val modes = listOf(Player.REPEAT_MODE_OFF, Player.REPEAT_MODE_ONE)
                    SegmentedCardGroup {
                        modes.forEachIndexed { index, mode ->
                            PlayerOptionRow(
                                index = index,
                                count = modes.size,
                                label = if (mode == Player.REPEAT_MODE_ONE) "单曲循环" else "播完暂停",
                                selected = repeatMode == mode,
                                onClick = { onChangeRepeatMode(mode); onSelectPanel(null) },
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

@Composable
private fun PlayerSettingRow(index: Int, count: Int, title: String, value: String, icon: NicoSymbol, onClick: () -> Unit) {
    SegmentedCardItem(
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
    SegmentedCardItem(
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
