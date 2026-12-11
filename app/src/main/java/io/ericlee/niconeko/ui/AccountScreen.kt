package io.ericlee.niconeko.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.GenericShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import coil.compose.AsyncImage
import io.ericlee.niconeko.data.account.AccountSocialState
import io.ericlee.niconeko.data.account.AccountState
import io.ericlee.niconeko.ui.components.NicoIcon
import io.ericlee.niconeko.ui.components.NicoSymbol
import io.ericlee.niconeko.ui.components.compactCount
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.min
import kotlin.math.sin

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

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun AccountCard(
    state: AccountState,
    social: AccountSocialState,
    onLogin: () -> Unit,
    onLogout: () -> Unit,
    onRefreshSocial: () -> Unit,
) {
    val profile = state.profile
    val signedIn = state.hasSession
    val colors = MaterialTheme.colorScheme
    val cardShape = RoundedCornerShape(32.dp)
    val heroGradient = Brush.verticalGradient(
        colors = listOf(
            colors.primaryContainer.copy(alpha = 0.55f),
            colors.surfaceContainerLow,
        ),
    )
    val ornamentColor = colors.primary.copy(alpha = 0.08f)

    Surface(
        shape = cardShape,
        color = colors.surfaceContainerLow,
        border = BorderStroke(1.dp, colors.outlineVariant.copy(alpha = 0.65f)),
    ) {
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .clip(cardShape)
                .background(heroGradient)
                .drawBehind {
                    val radius = 64.dp.toPx()
                    val path = buildCookiePath(
                        cx = size.width - 18.dp.toPx(),
                        cy = 18.dp.toPx(),
                        radius = radius,
                        lobes = 9,
                        amplitude = 0.14f,
                    )
                    drawPath(path = path, color = ornamentColor)
                },
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(20.dp),
                verticalArrangement = Arrangement.spacedBy(16.dp),
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(16.dp),
                ) {
                    ExpressiveAccountAvatar(
                        avatarUrl = profile?.avatarUrl,
                        signedIn = signedIn,
                    )
                    Column(
                        modifier = Modifier.weight(1f),
                        verticalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        Text(
                            text = if (signedIn) profile?.nickname ?: "已登录" else "未登录",
                            style = MaterialTheme.typography.titleLarge,
                            fontWeight = FontWeight.Bold,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis,
                        )
                        if (signedIn && profile != null) {
                            FlowRow(
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                                verticalArrangement = Arrangement.spacedBy(6.dp),
                            ) {
                                Surface(
                                    shape = CircleShape,
                                    color = colors.surfaceContainerHigh,
                                    contentColor = colors.onSurfaceVariant,
                                ) {
                                    Text(
                                        text = "UID ${profile.userId}",
                                        style = MaterialTheme.typography.labelMedium,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp),
                                    )
                                }
                                if (profile.isPremium) {
                                    Surface(
                                        shape = CircleShape,
                                        color = colors.tertiaryContainer,
                                        contentColor = colors.onTertiaryContainer,
                                    ) {
                                        Row(
                                            modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp),
                                            verticalAlignment = Alignment.CenterVertically,
                                            horizontalArrangement = Arrangement.spacedBy(4.dp),
                                        ) {
                                            NicoIcon(NicoSymbol.Spark, modifier = Modifier.size(13.dp))
                                            Text(
                                                text = "高级会员",
                                                style = MaterialTheme.typography.labelMedium,
                                                fontWeight = FontWeight.SemiBold,
                                                maxLines = 1,
                                            )
                                        }
                                    }
                                }
                            }
                        } else if (!signedIn) {
                            Text(
                                text = "登录 Niconico 同步收藏、稍后再看与观看记录",
                                style = MaterialTheme.typography.bodySmall,
                                color = colors.onSurfaceVariant,
                                maxLines = 2,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                    }
                }

                if (state.loading) {
                    LinearProgressIndicator(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(CircleShape),
                    )
                }

                state.error?.let { error ->
                    Surface(
                        shape = RoundedCornerShape(14.dp),
                        color = colors.errorContainer.copy(alpha = 0.75f),
                        contentColor = colors.onErrorContainer,
                    ) {
                        Text(
                            text = error,
                            style = MaterialTheme.typography.bodySmall,
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 12.dp, vertical = 8.dp),
                        )
                    }
                }

                social.error?.let { error ->
                    Surface(
                        shape = RoundedCornerShape(14.dp),
                        color = colors.errorContainer.copy(alpha = 0.65f),
                        contentColor = colors.onErrorContainer,
                    ) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(start = 12.dp, end = 4.dp, top = 2.dp, bottom = 2.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text(
                                text = error,
                                modifier = Modifier.weight(1f),
                                style = MaterialTheme.typography.bodySmall,
                            )
                            TextButton(onClick = onRefreshSocial, enabled = !social.loading) {
                                Text("重试")
                            }
                        }
                    }
                }

                if (signedIn) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        AccountMetricTile(
                            count = social.counts?.followerCount,
                            label = "粉丝",
                            modifier = Modifier.weight(1f),
                        )
                        AccountMetricTile(
                            count = social.counts?.followingCount,
                            label = "关注",
                            modifier = Modifier.weight(1f),
                        )
                    }

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        FilledTonalButton(
                            onClick = onLogin,
                            enabled = !state.loading,
                            shape = CircleShape,
                            colors = ButtonDefaults.filledTonalButtonColors(
                                containerColor = colors.primaryContainer,
                                contentColor = colors.onPrimaryContainer,
                            ),
                            contentPadding = AccountActionButtonPadding,
                            modifier = Modifier
                                .weight(1.35f)
                                .heightIn(min = 44.dp),
                        ) {
                            NicoIcon(NicoSymbol.SwitchAccount, modifier = Modifier.size(18.dp))
                            Spacer(Modifier.width(6.dp))
                            Text(
                                text = "切换账号",
                                fontWeight = FontWeight.SemiBold,
                                maxLines = 1,
                                softWrap = false,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                        OutlinedButton(
                            onClick = onLogout,
                            enabled = !state.loading,
                            shape = CircleShape,
                            border = BorderStroke(1.dp, colors.outlineVariant),
                            colors = ButtonDefaults.outlinedButtonColors(
                                containerColor = colors.surface.copy(alpha = 0.45f),
                                contentColor = colors.onSurfaceVariant,
                            ),
                            contentPadding = AccountActionButtonPadding,
                            modifier = Modifier
                                .weight(1f)
                                .heightIn(min = 44.dp),
                        ) {
                            NicoIcon(NicoSymbol.Logout, modifier = Modifier.size(18.dp))
                            Spacer(Modifier.width(6.dp))
                            Text(
                                text = "退出登录",
                                maxLines = 1,
                                softWrap = false,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                    }
                } else {
                    val hasSaved = state.savedAccounts.isNotEmpty()
                    Button(
                        onClick = onLogin,
                        enabled = !state.loading,
                        shape = CircleShape,
                        contentPadding = AccountActionButtonPadding,
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(min = 46.dp),
                    ) {
                        NicoIcon(
                            symbol = if (hasSaved) NicoSymbol.SwitchAccount else NicoSymbol.Login,
                            modifier = Modifier.size(18.dp),
                        )
                        Spacer(Modifier.width(8.dp))
                        Text(
                            text = if (hasSaved) "切换账号" else "登录账号",
                            fontWeight = FontWeight.SemiBold,
                            maxLines = 1,
                            softWrap = false,
                        )
                    }
                }
            }
        }
    }
}

private val AccountActionButtonPadding = PaddingValues(horizontal = 16.dp, vertical = 10.dp)

private val ExpressiveCookieShape = GenericShape { size, _ ->
    val radius = min(size.width, size.height) / 2f
    addPath(
        buildCookiePath(
            cx = size.width / 2f,
            cy = size.height / 2f,
            radius = radius,
            lobes = 9,
            amplitude = 0.085f,
        ),
    )
}

private fun buildCookiePath(
    cx: Float,
    cy: Float,
    radius: Float,
    lobes: Int,
    amplitude: Float,
): Path {
    val path = Path()
    val steps = lobes * 16
    for (i in 0..steps) {
        val theta = (2.0 * PI * i) / steps
        val r = radius * (1f - amplitude + amplitude * cos(lobes * theta).toFloat())
        val x = cx + r * cos(theta).toFloat()
        val y = cy + r * sin(theta).toFloat()
        if (i == 0) path.moveTo(x, y) else path.lineTo(x, y)
    }
    path.close()
    return path
}

@Composable
private fun ExpressiveAccountAvatar(avatarUrl: String?, signedIn: Boolean) {
    val colors = MaterialTheme.colorScheme
    if (signedIn) {
        Box(
            modifier = Modifier
                .size(72.dp)
                .clip(ExpressiveCookieShape)
                .background(colors.primary)
                .padding(2.dp)
                .clip(ExpressiveCookieShape)
                .background(colors.surface)
                .padding(2.dp)
                .clip(ExpressiveCookieShape)
                .background(colors.primaryContainer),
            contentAlignment = Alignment.Center,
        ) {
            NicoIcon(
                symbol = NicoSymbol.Person,
                tint = colors.onPrimaryContainer,
                modifier = Modifier.size(28.dp),
            )
            avatarUrl?.takeIf(String::isNotBlank)?.let { url ->
                AsyncImage(
                    model = url,
                    contentDescription = null,
                    modifier = Modifier
                        .fillMaxSize()
                        .clip(ExpressiveCookieShape),
                    contentScale = ContentScale.Crop,
                )
            }
        }
    } else {
        Surface(
            shape = ExpressiveCookieShape,
            color = colors.primaryContainer,
            contentColor = colors.primary,
            border = BorderStroke(1.dp, colors.primary.copy(alpha = 0.25f)),
            modifier = Modifier.size(64.dp),
        ) {
            Box(contentAlignment = Alignment.Center) {
                NicoIcon(NicoSymbol.Person, modifier = Modifier.size(28.dp))
            }
        }
    }
}

@Composable
private fun AccountMetricTile(count: Long?, label: String, modifier: Modifier = Modifier) {
    val colors = MaterialTheme.colorScheme
    Surface(
        modifier = modifier,
        shape = RoundedCornerShape(20.dp),
        color = colors.surfaceContainerLowest,
        border = BorderStroke(1.dp, colors.outlineVariant.copy(alpha = 0.45f)),
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 12.dp, vertical = 14.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(2.dp),
        ) {
            Text(
                text = count?.let(::compactCount) ?: "—",
                style = MaterialTheme.typography.headlineSmall,
                textAlign = TextAlign.Center,
                fontWeight = FontWeight.Bold,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Text(
                text = label,
                textAlign = TextAlign.Center,
                style = MaterialTheme.typography.labelMedium,
                color = colors.onSurfaceVariant,
                maxLines = 1,
            )
        }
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
