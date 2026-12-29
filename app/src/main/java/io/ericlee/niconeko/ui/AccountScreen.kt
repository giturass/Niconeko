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
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import coil.compose.AsyncImage
import io.ericlee.niconeko.data.account.AccountSocialState
import io.ericlee.niconeko.data.account.AccountState
import io.ericlee.niconeko.ui.components.NicoIcon
import io.ericlee.niconeko.ui.components.NicoSymbol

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
internal fun PageHeader(title: String, subtitle: String = "", onSearch: (() -> Unit)? = null) {
    Row(Modifier.fillMaxWidth().padding(vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.headlineMedium, fontWeight = FontWeight.Bold)
            if (subtitle.isNotBlank()) {
                Text(subtitle, style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
        if (onSearch != null) {
            IconButton(onClick = onSearch) { NicoIcon(NicoSymbol.Search, "搜索") }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun ProfileSheet(
    state: AccountState,
    onDismiss: () -> Unit,
    onLogin: () -> Unit,
    onLogout: () -> Unit,
    social: AccountSocialState,
    onRefreshSocial: () -> Unit,
    onOpenProfile: () -> Unit = {},
    onOpenFollowers: () -> Unit = {},
    onOpenFollowing: () -> Unit = {},
) {
    ModalBottomSheet(onDismissRequest = onDismiss) {
        Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState())
            .padding(start = 20.dp, end = 20.dp, bottom = 24.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp)) {
            AccountCard(
                state = state,
                social = social,
                onLogin = onLogin,
                onLogout = onLogout,
                onRefreshSocial = onRefreshSocial,
                onOpenProfile = onOpenProfile,
                onOpenFollowers = onOpenFollowers,
                onOpenFollowing = onOpenFollowing,
            )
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
