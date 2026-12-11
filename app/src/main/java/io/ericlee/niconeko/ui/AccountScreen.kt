package io.ericlee.niconeko.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import coil.compose.AsyncImage
import io.ericlee.niconeko.data.account.AccountState
import io.ericlee.niconeko.data.account.AccountSocialState
import io.ericlee.niconeko.ui.components.NicoIcon
import io.ericlee.niconeko.ui.components.NicoSymbol
import io.ericlee.niconeko.ui.components.compactCount

@Composable
internal fun AccountAvatar(avatarUrl: String?, onClick: () -> Unit) {
    Surface(
        onClick = onClick,
        shape = CircleShape,
        color = MaterialTheme.colorScheme.secondaryContainer,
        contentColor = MaterialTheme.colorScheme.onSecondaryContainer,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.7f)),
        modifier = Modifier.size(36.dp),
    ) {
        Box(contentAlignment = Alignment.Center) {
            if (!avatarUrl.isNullOrBlank()) {
                AsyncImage(
                    model = avatarUrl,
                    contentDescription = "账号",
                    contentScale = ContentScale.Crop,
                    modifier = Modifier.fillMaxSize().clip(CircleShape),
                )
            } else {
                NicoIcon(NicoSymbol.Person, "账号", modifier = Modifier.size(20.dp))
            }
        }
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
internal fun AccountCard(state: AccountState, social: AccountSocialState, onLogin: () -> Unit,
    onLogout: () -> Unit, onRefreshSocial: () -> Unit) {
    val profile = state.profile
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
                    Text(profile?.nickname ?: "未登录", style = MaterialTheme.typography.titleLarge,
                        fontWeight = FontWeight.Bold, maxLines = 2, overflow = TextOverflow.Ellipsis)
                    profile?.let {
                        Text("UID ${it.userId}", style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                }
                Button(onClick = onLogin, enabled = !state.loading, contentPadding = AccountActionButtonPadding) {
                    Text(if (state.hasSession || state.savedAccounts.isNotEmpty()) "切换账号" else "登录账号",
                        maxLines = 1, softWrap = false)
                }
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
            social.error?.let { error ->
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(error, modifier = Modifier.weight(1f), color = MaterialTheme.colorScheme.error,
                        style = MaterialTheme.typography.bodySmall)
                    TextButton(onClick = onRefreshSocial, enabled = !social.loading) { Text("重试") }
                }
            }
            if (state.hasSession) {
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    Row(
                        modifier = Modifier.weight(1f),
                        horizontalArrangement = Arrangement.spacedBy(12.dp, Alignment.CenterHorizontally),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        AccountCount(social.counts?.followerCount, "粉丝")
                        AccountCount(social.counts?.followingCount, "关注")
                    }
                    Button(onClick = onLogout, contentPadding = AccountActionButtonPadding) {
                        Text("退出登录", maxLines = 1, softWrap = false)
                    }
                }
            }
        }
    }
}

private val AccountActionButtonPadding = PaddingValues(horizontal = 16.dp, vertical = 8.dp)

@Composable
private fun AccountCount(count: Long?, label: String) {
    Column(modifier = Modifier.widthIn(min = 48.dp), horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(2.dp)) {
        Text(count?.let(::compactCount) ?: "—", style = MaterialTheme.typography.titleMedium,
            textAlign = TextAlign.Center, fontWeight = FontWeight.SemiBold, maxLines = 1,
            overflow = TextOverflow.Ellipsis)
        Text(label, textAlign = TextAlign.Center, style = MaterialTheme.typography.labelMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1)
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun ProfileSheet(state: AccountState, onDismiss: () -> Unit, onLogin: () -> Unit,
    onLogout: () -> Unit, social: AccountSocialState, onRefreshSocial: () -> Unit) {
    ModalBottomSheet(onDismissRequest = onDismiss) {
        Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState())
            .padding(start = 20.dp, end = 20.dp, bottom = 24.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp)) {
            AccountCard(state, social, onLogin, onLogout, onRefreshSocial)
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun AccountSwitcherSheet(state: AccountState, onDismiss: () -> Unit, onLogin: () -> Unit,
    onSwitch: (String) -> Unit, onLogout: () -> Unit) {
    ModalBottomSheet(onDismissRequest = onDismiss) {
        Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState())
            .padding(start = 20.dp, end = 20.dp, bottom = 24.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp)) {
            Text("切换账号", style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold)
            if (state.loading) LinearProgressIndicator(Modifier.fillMaxWidth())
            state.savedAccounts.forEach { saved ->
                val selected = state.hasSession && saved.userId == state.profile?.userId
                Surface(onClick = { onSwitch(saved.userId) }, enabled = !state.loading,
                    shape = RoundedCornerShape(16.dp),
                    color = if (selected) MaterialTheme.colorScheme.secondaryContainer else MaterialTheme.colorScheme.surfaceContainerLow) {
                    Row(Modifier.fillMaxWidth().padding(16.dp), verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                        Surface(shape = CircleShape, color = MaterialTheme.colorScheme.surfaceContainerHigh,
                            modifier = Modifier.size(44.dp)) {
                            Box(contentAlignment = Alignment.Center) {
                                NicoIcon(NicoSymbol.Person)
                                saved.avatarUrl?.takeIf(String::isNotBlank)?.let {
                                    AsyncImage(it, contentDescription = null, modifier = Modifier.fillMaxSize().clip(CircleShape),
                                        contentScale = ContentScale.Crop)
                                }
                            }
                        }
                        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                            Text(saved.nickname, style = MaterialTheme.typography.titleMedium,
                                maxLines = 1, overflow = TextOverflow.Ellipsis)
                            Text("UID ${saved.userId}", style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                        if (selected) RadioButton(selected = true, onClick = null)
                    }
                }
            }
            state.error?.let { Text(it, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall) }
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Button(onClick = onLogin, enabled = !state.loading, modifier = Modifier.weight(1f)) {
                    Text(if (state.savedAccounts.isEmpty()) "登录账号" else "添加账号")
                }
                if (state.hasSession) Button(onClick = onLogout, enabled = !state.loading,
                    modifier = Modifier.weight(1f)) { Text("退出登录") }
            }
        }
    }
}
