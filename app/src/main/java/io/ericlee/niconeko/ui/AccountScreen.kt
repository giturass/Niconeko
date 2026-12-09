package io.ericlee.niconeko.ui

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.window.SecureFlagPolicy
import coil.compose.AsyncImage
import io.ericlee.niconeko.R
import io.ericlee.niconeko.data.account.AccountState
import io.ericlee.niconeko.ui.components.NicoIcon
import io.ericlee.niconeko.ui.components.NicoSymbol

@Composable
internal fun AccountAvatar(avatarUrl: String?, onClick: () -> Unit) {
    FilledTonalIconButton(onClick = onClick) {
        if (!avatarUrl.isNullOrBlank()) AsyncImage(avatarUrl, "账号", Modifier.size(32.dp).clip(CircleShape))
        else NicoIcon(NicoSymbol.Person, "账号")
    }
}

@Composable
internal fun PageHeader(title: String, subtitle: String, onSearch: () -> Unit) {
    Row(Modifier.fillMaxWidth().padding(vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.headlineMedium, fontWeight = FontWeight.Bold)
            Text(subtitle, style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        IconButton(onClick = onSearch) { NicoIcon(NicoSymbol.Search, "搜索") }
    }
}

@Composable
internal fun AccountCard(state: AccountState, onLogin: () -> Unit, onLogout: () -> Unit) {
    val profile = state.profile
    val status = when {
        state.loading -> "验证中"
        state.error != null && state.hasSession -> "验证失败 · 原登录保留"
        state.error != null -> "验证失败"
        state.hasSession -> "已登录"
        else -> "游客"
    }
    Card(shape = RoundedCornerShape(24.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow)) {
        Column(Modifier.fillMaxWidth().padding(20.dp), verticalArrangement = Arrangement.spacedBy(16.dp)) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                Surface(shape = CircleShape, color = MaterialTheme.colorScheme.secondaryContainer,
                    modifier = Modifier.size(64.dp)) {
                    Box(contentAlignment = Alignment.Center) {
                        NicoIcon(NicoSymbol.Person, modifier = Modifier.size(28.dp))
                        profile?.avatarUrl?.takeIf(String::isNotBlank)?.let { avatarUrl ->
                            AsyncImage(avatarUrl, contentDescription = null,
                                modifier = Modifier.fillMaxSize().clip(CircleShape), contentScale = ContentScale.Crop)
                        }
                    }
                }
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Text(profile?.nickname ?: if (state.hasSession) "Niconico 账号" else "欢迎来到 ${stringResource(R.string.app_name)}",
                        style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold,
                        maxLines = 2, overflow = TextOverflow.Ellipsis)
                    Text(profile?.let { "UID ${it.userId}" } ?: "登录后同步账号收藏与稍后再看",
                        style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                val signedIn = state.hasSession && !state.loading && state.error == null
                val lightBackground = MaterialTheme.colorScheme.surfaceContainerLow.red > 0.5f
                Text(status, style = MaterialTheme.typography.labelMedium,
                    color = when {
                        signedIn -> if (lightBackground) Color(0xFF16763B) else Color(0xFF81D99B)
                        state.error != null && !state.loading -> MaterialTheme.colorScheme.error
                        else -> MaterialTheme.colorScheme.onSurfaceVariant
                    }, modifier = Modifier.widthIn(max = 104.dp))
            }
            if (profile?.isPremium == true) Surface(shape = RoundedCornerShape(8.dp),
                color = MaterialTheme.colorScheme.tertiaryContainer, contentColor = MaterialTheme.colorScheme.onTertiaryContainer) {
                Text("高级会员", style = MaterialTheme.typography.labelMedium,
                    modifier = Modifier.padding(horizontal = 10.dp, vertical = 5.dp))
            }
            if (state.loading) LinearProgressIndicator(Modifier.fillMaxWidth())
            state.error?.let { error ->
                Text(error, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall)
            }
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Button(onClick = onLogin, enabled = !state.loading, modifier = Modifier.weight(1f)) {
                    Text(if (state.hasSession) "更新Cookies" else "登录账号")
                }
                if (state.hasSession) {
                    Button(onClick = onLogout, modifier = Modifier.weight(1f)) { Text("退出登录") }
                }
            }
        }
    }
}

@Composable
internal fun AccountDialog(state: AccountState, onLogin: (String) -> Unit, onDismiss: () -> Unit, onCancel: () -> Unit) {
    // Credentials deliberately stay out of saved instance state and ViewModel UI state.
    var cookie by remember { mutableStateOf("") }
    var submitted by remember { mutableStateOf(false) }
    val error = state.error
    LaunchedEffect(state.loading, state.error, state.profile) {
        if (submitted && !state.loading && state.error == null && state.profile != null) {
            cookie = ""
            onDismiss()
        }
    }
    val dismiss = { cookie = ""; onCancel(); onDismiss() }
    AlertDialog(onDismissRequest = dismiss,
        properties = DialogProperties(securePolicy = SecureFlagPolicy.SecureOn),
        text = {
            OutlinedTextField(value = cookie, onValueChange = { cookie = it }, enabled = !state.loading,
                label = { Text("Session Cookie") }, modifier = Modifier.fillMaxWidth(),
                visualTransformation = PasswordVisualTransformation(), singleLine = true,
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password, autoCorrectEnabled = false),
                isError = error != null,
                supportingText = if (error == null) null else { { Text(error) } })
        },
        confirmButton = { TextButton(enabled = cookie.isNotBlank() && !state.loading, onClick = {
            submitted = true
            onLogin(cookie)
            cookie = ""
        }) { Text(if (state.loading) "正在验证…" else "验证并登录") } },
        dismissButton = { TextButton(onClick = dismiss) { Text("取消") } })
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun ProfileSheet(state: AccountState, onDismiss: () -> Unit, onLogin: () -> Unit, onLogout: () -> Unit) {
    ModalBottomSheet(onDismissRequest = onDismiss) {
        Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState())
            .padding(start = 20.dp, end = 20.dp, bottom = 24.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp)) {
            AccountCard(state, onLogin, onLogout)
        }
    }
}
