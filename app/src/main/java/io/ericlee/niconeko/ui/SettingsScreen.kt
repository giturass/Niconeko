package io.ericlee.niconeko.ui

import android.os.Build
import androidx.compose.foundation.Image
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.MediumFlexibleTopAppBar
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.core.graphics.drawable.toBitmap
import io.ericlee.niconeko.BuildConfig
import io.ericlee.niconeko.R
import io.ericlee.niconeko.data.AppSettings
import io.ericlee.niconeko.data.ThemeMode
import io.ericlee.niconeko.ui.components.NicoIcon
import io.ericlee.niconeko.ui.components.NicoLoadingIndicator
import io.ericlee.niconeko.ui.components.NicoSymbol
import io.ericlee.niconeko.ui.components.SegmentedCardGroup
import io.ericlee.niconeko.ui.components.SegmentedCardItem

@OptIn(ExperimentalMaterial3Api::class, ExperimentalMaterial3ExpressiveApi::class)
@Composable
internal fun SettingsScreen(
    settings: AppSettings,
    onTheme: (ThemeMode) -> Unit,
    onDynamic: (Boolean) -> Unit,
    onTranslate: (Boolean) -> Unit,
    onTranslateComments: (Boolean) -> Unit,
    onTranslateOutgoingToJapanese: (Boolean) -> Unit,
    onCompact: (Boolean) -> Unit,
    onClearTranslations: () -> Unit,
    clearingTranslations: Boolean,
    onBack: () -> Unit,
) {
    var showThemePicker by rememberSaveable { mutableStateOf(false) }
    val supportsDynamicColor = Build.VERSION.SDK_INT >= Build.VERSION_CODES.S
    val scrollBehavior = TopAppBarDefaults.exitUntilCollapsedScrollBehavior()
    Scaffold(
        modifier = Modifier.nestedScroll(scrollBehavior.nestedScrollConnection),
        contentWindowInsets = WindowInsets(0, 0, 0, 0),
        topBar = {
            MediumFlexibleTopAppBar(
                title = { Text("设置") },
                windowInsets = WindowInsets(0, 0, 0, 0),
                scrollBehavior = scrollBehavior,
                navigationIcon = {
                    IconButton(onClick = onBack) { NicoIcon(NicoSymbol.Back, "返回我的") }
                },
            )
        },
    ) { insets ->
        Column(
            Modifier.fillMaxSize().padding(insets).verticalScroll(rememberScrollState())
                .padding(start = 16.dp, end = 16.dp, top = 8.dp, bottom = 24.dp),
            verticalArrangement = Arrangement.spacedBy(20.dp),
        ) {
            SettingsSection("外观") {
                SegmentedCardItem(0, 2) {
                    SettingsRow(NicoSymbol.Tune, "主题",
                        Modifier.clickable { showThemePicker = true }) {
                        Text(settings.themeMode.label, style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                }
                SegmentedCardItem(1, 2) {
                    SettingsRow(NicoSymbol.Spark, "壁纸取色",
                        Modifier.toggleable(value = supportsDynamicColor && settings.dynamicColor, enabled = supportsDynamicColor,
                            role = Role.Switch, onValueChange = onDynamic)) {
                        Switch(checked = supportsDynamicColor && settings.dynamicColor, onCheckedChange = null,
                            enabled = supportsDynamicColor)
                    }
                }
            }
            SettingsSection("浏览") {
                SegmentedCardItem(0, 1) {
                    SettingsRow(NicoSymbol.Library, "紧凑视频卡片",
                        Modifier.toggleable(value = settings.compactCards, role = Role.Switch, onValueChange = onCompact)) {
                        Switch(checked = settings.compactCards, onCheckedChange = null)
                    }
                }
            }
            SettingsSection("翻译") {
                SegmentedCardItem(0, 4) {
                    SettingsRow(NicoSymbol.Comment, "标题简介标签",
                        Modifier.toggleable(value = settings.autoTranslate, role = Role.Switch, onValueChange = onTranslate)) {
                        Switch(checked = settings.autoTranslate, onCheckedChange = null)
                    }
                }
                SegmentedCardItem(1, 4) {
                    SettingsRow(NicoSymbol.Comment, "弹幕评论翻译",
                        Modifier.toggleable(value = settings.translateComments, role = Role.Switch, onValueChange = onTranslateComments)) {
                        Switch(checked = settings.translateComments, onCheckedChange = null)
                    }
                }
                SegmentedCardItem(2, 4) {
                    SettingsRow(NicoSymbol.Comment, "发送评论转日语",
                        Modifier.toggleable(value = settings.translateOutgoingToJapanese, role = Role.Switch, onValueChange = onTranslateOutgoingToJapanese)) {
                        Switch(checked = settings.translateOutgoingToJapanese, onCheckedChange = null)
                    }
                }
                SegmentedCardItem(3, 4) {
                    SettingsRow(NicoSymbol.Refresh, if (clearingTranslations) "正在清除缓存…" else "清除翻译缓存",
                        Modifier.clickable(enabled = !clearingTranslations, onClick = onClearTranslations)) {
                        if (clearingTranslations) NicoLoadingIndicator(size = 22.dp)
                    }
                }
            }
            SettingsSection("关于") {
                SegmentedCardItem(0, 1) {
                    SettingsRow(NicoSymbol.Tv, stringResource(R.string.app_name),
                        leading = { ApplicationIcon(Modifier.size(38.dp)) }) {
                        Text(BuildConfig.VERSION_NAME, style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                }
            }
        }
    }
    if (showThemePicker) AlertDialog(
        onDismissRequest = { showThemePicker = false },
        title = { Text("主题") },
        text = {
            Column(Modifier.selectableGroup()) {
                ThemeMode.entries.forEach { mode ->
                    Row(Modifier.fillMaxWidth().selectable(selected = settings.themeMode == mode,
                        role = Role.RadioButton, onClick = { onTheme(mode); showThemePicker = false })
                        .padding(vertical = 14.dp), verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(16.dp)) {
                        RadioButton(selected = settings.themeMode == mode, onClick = null)
                        Text(mode.label, style = MaterialTheme.typography.bodyLarge)
                    }
                }
            }
        },
        confirmButton = { TextButton(onClick = { showThemePicker = false }) { Text("取消") } },
    )
}

@Composable
private fun SettingsSection(title: String, content: @Composable ColumnScope.() -> Unit) {
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(title, Modifier.padding(horizontal = 16.dp), style = MaterialTheme.typography.labelLarge,
            color = MaterialTheme.colorScheme.primary)
        SegmentedCardGroup {
            Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(3.dp), content = content)
        }
    }
}

@Composable
private fun SettingsRow(
    symbol: NicoSymbol,
    title: String,
    modifier: Modifier = Modifier,
    leading: @Composable () -> Unit = {
        Surface(
            shape = CircleShape,
            color = MaterialTheme.colorScheme.secondaryContainer,
            contentColor = MaterialTheme.colorScheme.onSecondaryContainer,
            modifier = Modifier.size(38.dp),
        ) {
            Box(contentAlignment = Alignment.Center) {
                NicoIcon(symbol, modifier = Modifier.size(20.dp))
            }
        }
    },
    trailing: @Composable () -> Unit = {},
) {
    Row(
        modifier.fillMaxWidth().heightIn(min = 72.dp).padding(horizontal = 16.dp, vertical = 14.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        leading()
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
            Text(title, style = MaterialTheme.typography.bodyLarge)
        }
        trailing()
    }
}

@Composable
private fun ApplicationIcon(modifier: Modifier = Modifier) {
    val context = LocalContext.current
    val icon = remember(context) {
        context.applicationInfo.loadIcon(context.packageManager).toBitmap(192, 192).asImageBitmap()
    }
    Image(icon, contentDescription = stringResource(R.string.app_name), modifier = modifier)
}
