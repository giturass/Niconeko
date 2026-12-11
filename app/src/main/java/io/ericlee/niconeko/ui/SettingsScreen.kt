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
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.MediumFlexibleTopAppBar
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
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
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.core.graphics.drawable.toBitmap
import io.ericlee.niconeko.BuildConfig
import io.ericlee.niconeko.R
import io.ericlee.niconeko.data.AppSettings
import io.ericlee.niconeko.data.ThemeMode
import io.ericlee.niconeko.data.translation.TranslationApiConfig
import io.ericlee.niconeko.data.translation.TranslationRepository
import io.ericlee.niconeko.ui.components.NicoIcon
import io.ericlee.niconeko.ui.components.NicoLoadingIndicator
import io.ericlee.niconeko.ui.components.NicoSymbol
import io.ericlee.niconeko.ui.components.SegmentedCardGroup
import io.ericlee.niconeko.ui.components.SegmentedCardItem
import kotlinx.coroutines.launch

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
    onTranslationApi: (String, String, String) -> Unit,
    onTestTranslationApi: suspend (TranslationApiConfig) -> Result<String>,
    onClearTranslations: () -> Unit,
    clearingTranslations: Boolean,
    onBack: () -> Unit,
) {
    var showThemePicker by rememberSaveable { mutableStateOf(false) }
    var showTranslationApiDialog by rememberSaveable { mutableStateOf(false) }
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
                    SettingsRow(NicoSymbol.Tune, "主题", "选择应用的明暗风格",
                        Modifier.clickable { showThemePicker = true }) {
                        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            Text(settings.themeMode.label, style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant)
                            NicoIcon(NicoSymbol.Arrow, modifier = Modifier.size(18.dp), tint = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                    }
                }
                SegmentedCardItem(1, 2) {
                    SettingsRow(NicoSymbol.Spark, "壁纸取色",
                        if (supportsDynamicColor) "跟随系统壁纸的配色" else "需要 Android 12 或更高版本",
                        Modifier.toggleable(value = supportsDynamicColor && settings.dynamicColor, enabled = supportsDynamicColor,
                            role = Role.Switch, onValueChange = onDynamic)) {
                        Switch(checked = supportsDynamicColor && settings.dynamicColor, onCheckedChange = null,
                            enabled = supportsDynamicColor)
                    }
                }
            }
            SettingsSection("浏览") {
                SegmentedCardItem(0, 1) {
                    SettingsRow(NicoSymbol.Library, "紧凑视频卡片", "在同一屏幕展示更多视频",
                        Modifier.toggleable(value = settings.compactCards, role = Role.Switch, onValueChange = onCompact)) {
                        Switch(checked = settings.compactCards, onCheckedChange = null)
                    }
                }
            }
            SettingsSection("翻译") {
                SegmentedCardItem(0, 5) {
                    SettingsRow(NicoSymbol.Comment, "自动翻译为中文", "翻译标题、简介与标签",
                        Modifier.toggleable(value = settings.autoTranslate, role = Role.Switch, onValueChange = onTranslate)) {
                        Switch(checked = settings.autoTranslate, onCheckedChange = null)
                    }
                }
                SegmentedCardItem(1, 5) {
                    SettingsRow(NicoSymbol.Comment, "弹幕评论翻译", "自动将日文弹幕与评论翻译为中文",
                        Modifier.toggleable(value = settings.translateComments, role = Role.Switch, onValueChange = onTranslateComments)) {
                        Switch(checked = settings.translateComments, onCheckedChange = null)
                    }
                }
                SegmentedCardItem(2, 5) {
                    SettingsRow(NicoSymbol.Comment, "发送评论转日语", "发送弹幕或评论前自动翻译为日语",
                        Modifier.toggleable(value = settings.translateOutgoingToJapanese, role = Role.Switch, onValueChange = onTranslateOutgoingToJapanese)) {
                        Switch(checked = settings.translateOutgoingToJapanese, onCheckedChange = null)
                    }
                }
                SegmentedCardItem(3, 5) {
                    SettingsRow(NicoSymbol.Link, "自定义翻译 API", settings.translationApi.summaryText(),
                        Modifier.clickable { showTranslationApiDialog = true }) {
                        NicoIcon(NicoSymbol.Arrow, modifier = Modifier.size(18.dp), tint = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                }
                SegmentedCardItem(4, 5) {
                    SettingsRow(NicoSymbol.Refresh, if (clearingTranslations) "正在清除缓存…" else "清除翻译缓存",
                        if (clearingTranslations) "请稍候" else "删除本机保存的译文",
                        Modifier.clickable(enabled = !clearingTranslations, onClick = onClearTranslations)) {
                        if (clearingTranslations) NicoLoadingIndicator(size = 22.dp)
                        else NicoIcon(NicoSymbol.Arrow, modifier = Modifier.size(18.dp), tint = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                }
            }
            SettingsSection("关于") {
                SegmentedCardItem(0, 1) {
                    SettingsRow(NicoSymbol.Tv, stringResource(R.string.app_name), "非官方 Niconico 客户端",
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
    if (showTranslationApiDialog) TranslationApiDialog(
        current = settings.translationApi,
        onTest = onTestTranslationApi,
        onDismiss = { showTranslationApiDialog = false },
        onSave = { endpoint, apiKey, model ->
            onTranslationApi(endpoint, apiKey, model)
            showTranslationApiDialog = false
        },
    )
}

@Composable
private fun TranslationApiDialog(
    current: TranslationApiConfig,
    onTest: suspend (TranslationApiConfig) -> Result<String>,
    onDismiss: () -> Unit,
    onSave: (String, String, String) -> Unit,
) {
    var endpoint by rememberSaveable(current.endpoint) { mutableStateOf(current.endpoint) }
    var apiKey by remember(current.apiKey) { mutableStateOf(current.apiKey) }
    var model by rememberSaveable(current.model) { mutableStateOf(current.model) }
    var showApiKey by remember { mutableStateOf(false) }
    var testing by remember { mutableStateOf(false) }
    var testMessage by remember { mutableStateOf<Pair<Boolean, String>?>(null) }
    val scope = rememberCoroutineScope()
    val draft = TranslationApiConfig(endpoint = endpoint, apiKey = apiKey, model = model)
    val endpointError = draft.endpointError()
    val apiKeyError = draft.apiKeyError()
    val modelError = draft.modelError()
    LaunchedEffect(endpoint, apiKey, model) { testMessage = null }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("自定义翻译 API") },
        text = {
            Column(
                modifier = Modifier.fillMaxWidth().verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Text(
                    "留空请求地址将使用默认的 Bilibili Index-Translate 服务。支持 OpenAI Chat Completions 兼容接口；API Key 会在本机加密保存。",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                OutlinedTextField(
                    value = endpoint,
                    onValueChange = { endpoint = it },
                    label = { Text("请求地址") },
                    placeholder = { Text(TranslationRepository.ENDPOINT, maxLines = 1, overflow = TextOverflow.Ellipsis) },
                    singleLine = true,
                    isError = endpointError != null,
                    supportingText = if (endpointError != null) { { Text(endpointError) } } else null,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri),
                    modifier = Modifier.fillMaxWidth(),
                )
                OutlinedTextField(
                    value = model,
                    onValueChange = { model = it },
                    label = { Text("模型名称（可选）") },
                    placeholder = { Text(TranslationRepository.MODEL, maxLines = 1, overflow = TextOverflow.Ellipsis) },
                    singleLine = true,
                    isError = modelError != null,
                    supportingText = if (modelError != null) { { Text(modelError) } } else null,
                    modifier = Modifier.fillMaxWidth(),
                )
                OutlinedTextField(
                    value = apiKey,
                    onValueChange = { apiKey = it },
                    label = { Text("API Key") },
                    placeholder = { Text("可选，留空则不发送") },
                    singleLine = true,
                    isError = apiKeyError != null,
                    supportingText = if (apiKeyError != null) { { Text(apiKeyError) } } else null,
                    visualTransformation = if (showApiKey) VisualTransformation.None else PasswordVisualTransformation(),
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
                    trailingIcon = {
                        TextButton(onClick = { showApiKey = !showApiKey }) {
                            Text(if (showApiKey) "隐藏" else "显示")
                        }
                    },
                    modifier = Modifier.fillMaxWidth(),
                )
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    OutlinedButton(
                        onClick = {
                            if (!testing && draft.isValid) {
                                testing = true
                                testMessage = null
                                scope.launch {
                                    val result = onTest(draft)
                                    testing = false
                                    testMessage = result.fold(
                                        onSuccess = { true to "连接成功（示例译文：$it）" },
                                        onFailure = { false to (it.message ?: "连接测试失败") },
                                    )
                                }
                            }
                        },
                        enabled = !testing && draft.isValid,
                    ) {
                        if (testing) {
                            NicoLoadingIndicator(size = 18.dp)
                        } else {
                            Text("测试连接")
                        }
                    }
                    if (draft.isCustomEndpoint || draft.hasApiKey || draft.hasCustomModel) {
                        TextButton(onClick = { endpoint = ""; apiKey = ""; model = "" }) {
                            Text("恢复默认")
                        }
                    }
                }
                testMessage?.let { (ok, message) ->
                    Text(
                        text = message,
                        style = MaterialTheme.typography.bodySmall,
                        color = if (ok) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.error,
                    )
                }
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text("取消") }
        },
        confirmButton = {
            TextButton(
                onClick = { onSave(draft.normalizedEndpoint, draft.normalizedApiKey, draft.normalizedModel) },
                enabled = draft.isValid,
            ) {
                Text("保存")
            }
        },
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
    summary: String,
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
    trailing: @Composable () -> Unit,
) {
    Row(
        modifier.fillMaxWidth().heightIn(min = 72.dp).padding(horizontal = 16.dp, vertical = 14.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        leading()
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
            Text(title, style = MaterialTheme.typography.bodyLarge)
            Text(summary, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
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
