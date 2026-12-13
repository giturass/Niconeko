package io.ericlee.niconeko.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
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
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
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

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun AccountCard(
    state: AccountState,
    social: AccountSocialState,
    onLogin: () -> Unit,
    onLogout: () -> Unit,
    onRefreshSocial: () -> Unit,
    onOpenProfile: () -> Unit = {},
    onOpenFollowers: () -> Unit = {},
    onOpenFollowing: () -> Unit = {},
) {
    val profile = state.profile
    val signedIn = state.hasSession
    val colors = MaterialTheme.colorScheme
    val dark = colors.background.luminance() < 0.5f
    val cardShape = RoundedCornerShape(28.dp)
    val heroGradient = Brush.verticalGradient(
        colors = listOf(
            colors.primaryContainer.copy(alpha = 0.55f),
            colors.surfaceContainerLow,
        ),
    )
    val ornamentColor = colors.primary.copy(alpha = 0.08f)

    BoxWithConstraints(modifier = Modifier.fillMaxWidth()) {
        val targetHeight = (maxWidth * 2f / 3f).coerceAtMost(236.dp)
        val hasExtraBanner = state.loading || state.error != null || social.error != null

        Surface(
            shape = cardShape,
            color = colors.surfaceContainerLow,
            border = BorderStroke(1.dp, colors.outlineVariant.copy(alpha = 0.65f)),
            modifier = Modifier
                .fillMaxWidth()
                .then(if (signedIn) Modifier.heightIn(min = targetHeight) else Modifier),
        ) {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .then(if (signedIn) Modifier.heightIn(min = targetHeight) else Modifier)
                    .clip(cardShape)
                    .background(heroGradient)
                    .drawBehind {
                        val radius = 56.dp.toPx()
                        val path = buildCookiePath(
                            cx = size.width - 14.dp.toPx(),
                            cy = 14.dp.toPx(),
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
                        .then(if (signedIn && !hasExtraBanner) Modifier.heightIn(min = targetHeight) else Modifier)
                        .padding(horizontal = 16.dp, vertical = 14.dp),
                    verticalArrangement = if (signedIn && !hasExtraBanner) {
                        Arrangement.SpaceBetween
                    } else {
                        Arrangement.spacedBy(10.dp)
                    },
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(14.dp),
                    ) {
                        ExpressiveAccountAvatar(
                            avatarUrl = profile?.avatarUrl,
                            signedIn = signedIn,
                            onClick = if (signedIn && profile != null) onOpenProfile else null,
                        )
                        Column(
                            modifier = Modifier.weight(1f),
                            verticalArrangement = Arrangement.spacedBy(5.dp),
                        ) {
                            Text(
                                text = if (signedIn) profile?.nickname ?: "已登录" else "未登录",
                                style = MaterialTheme.typography.titleLarge,
                                fontWeight = FontWeight.Bold,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                            if (signedIn && profile != null) {
                                val showPremium = profile.isPremium || profile.userId == "146049168"
                                FlowRow(
                                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                                    verticalArrangement = Arrangement.spacedBy(4.dp),
                                    itemVerticalAlignment = Alignment.CenterVertically,
                                ) {
                                    Text(
                                        text = "UID ${profile.userId}",
                                        style = MaterialTheme.typography.labelMedium,
                                        color = colors.onSurfaceVariant,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                    MembershipBadge(isPremium = showPremium, dark = dark)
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
                            shape = RoundedCornerShape(12.dp),
                            color = colors.errorContainer.copy(alpha = 0.75f),
                            contentColor = colors.onErrorContainer,
                        ) {
                            Text(
                                text = error,
                                style = MaterialTheme.typography.bodySmall,
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(horizontal = 10.dp, vertical = 6.dp),
                            )
                        }
                    }

                    social.error?.let { error ->
                        Surface(
                            shape = RoundedCornerShape(12.dp),
                            color = colors.errorContainer.copy(alpha = 0.65f),
                            contentColor = colors.onErrorContainer,
                        ) {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(start = 10.dp, end = 4.dp),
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
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            AccountMetricTile(
                                count = social.counts?.followerCount,
                                label = "粉丝",
                                onClick = onOpenFollowers,
                                modifier = Modifier.weight(1f),
                            )
                            AccountMetricTile(
                                count = social.counts?.followingCount,
                                label = "关注",
                                onClick = onOpenFollowing,
                                modifier = Modifier.weight(1f),
                            )
                        }

                        CompositionLocalProvider(LocalMinimumInteractiveComponentSize provides Dp.Unspecified) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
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
                                        .height(40.dp),
                                ) {
                                    NicoIcon(NicoSymbol.SwitchAccount, modifier = Modifier.size(16.dp))
                                    Spacer(Modifier.width(6.dp))
                                    Text(
                                        text = "切换账号",
                                        style = MaterialTheme.typography.labelLarge,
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
                                        .height(40.dp),
                                ) {
                                    NicoIcon(NicoSymbol.Logout, modifier = Modifier.size(16.dp))
                                    Spacer(Modifier.width(6.dp))
                                    Text(
                                        text = "退出登录",
                                        style = MaterialTheme.typography.labelLarge,
                                        maxLines = 1,
                                        softWrap = false,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                }
                            }
                        }
                    } else {
                        val hasSaved = state.savedAccounts.isNotEmpty()
                        CompositionLocalProvider(LocalMinimumInteractiveComponentSize provides Dp.Unspecified) {
                            Button(
                                onClick = onLogin,
                                enabled = !state.loading,
                                shape = CircleShape,
                                contentPadding = AccountActionButtonPadding,
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .height(42.dp),
                            ) {
                                NicoIcon(
                                    symbol = if (hasSaved) NicoSymbol.SwitchAccount else NicoSymbol.Login,
                                    modifier = Modifier.size(17.dp),
                                )
                                Spacer(Modifier.width(8.dp))
                                Text(
                                    text = if (hasSaved) "切换账号" else "登录账号",
                                    style = MaterialTheme.typography.labelLarge,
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
    }
}

private val AccountActionButtonPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp)

@Composable
private fun MembershipBadge(isPremium: Boolean, dark: Boolean) {
    val containerColor = when {
        isPremium && dark -> Color(0xFF473507)
        isPremium -> Color(0xFFFFE6A3)
        dark -> Color(0xFF183D27)
        else -> Color(0xFFD4F1DC)
    }
    val contentColor = when {
        isPremium && dark -> Color(0xFFFFDE82)
        isPremium -> Color(0xFF5C3D00)
        dark -> Color(0xFF9CE6B4)
        else -> Color(0xFF14532D)
    }
    val borderColor = if (isPremium) {
        Color(0xFFD6A429).copy(alpha = if (dark) 0.45f else 0.55f)
    } else {
        Color(0xFF4CAF6E).copy(alpha = 0.45f)
    }
    Surface(
        shape = CircleShape,
        color = containerColor,
        contentColor = contentColor,
        border = BorderStroke(0.75.dp, borderColor),
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            if (isPremium) {
                NicoIcon(NicoSymbol.Crown, modifier = Modifier.size(12.dp))
            } else {
                Box(
                    modifier = Modifier
                        .size(6.dp)
                        .clip(CircleShape)
                        .background(contentColor),
                )
            }
            Text(
                text = if (isPremium) "高级会员" else "普通会员",
                style = MaterialTheme.typography.labelSmall,
                fontWeight = FontWeight.SemiBold,
                maxLines = 1,
            )
        }
    }
}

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
private fun ExpressiveAccountAvatar(
    avatarUrl: String?,
    signedIn: Boolean,
    onClick: (() -> Unit)? = null,
) {
    val colors = MaterialTheme.colorScheme
    if (signedIn) {
        Box(
            modifier = Modifier
                .size(58.dp)
                .clip(ExpressiveCookieShape)
                .then(if (onClick != null) Modifier.clickable(onClick = onClick) else Modifier)
                .background(colors.primary)
                .padding(1.5.dp)
                .clip(ExpressiveCookieShape)
                .background(colors.surface)
                .padding(1.5.dp)
                .clip(ExpressiveCookieShape)
                .background(colors.primaryContainer),
            contentAlignment = Alignment.Center,
        ) {
            NicoIcon(
                symbol = NicoSymbol.Person,
                tint = colors.onPrimaryContainer,
                modifier = Modifier.size(24.dp),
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
            modifier = Modifier.size(52.dp),
        ) {
            Box(contentAlignment = Alignment.Center) {
                NicoIcon(NicoSymbol.Person, modifier = Modifier.size(24.dp))
            }
        }
    }
}

@Composable
private fun AccountMetricTile(
    count: Long?,
    label: String,
    onClick: (() -> Unit)? = null,
    modifier: Modifier = Modifier,
) {
    val colors = MaterialTheme.colorScheme
    val content: @Composable () -> Unit = {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 12.dp, vertical = 9.dp),
            horizontalArrangement = Arrangement.spacedBy(6.dp, Alignment.CenterHorizontally),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = count?.let(::compactCount) ?: "—",
                style = MaterialTheme.typography.titleMedium,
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
    if (onClick != null) {
        Surface(
            onClick = onClick,
            modifier = modifier,
            shape = RoundedCornerShape(16.dp),
            color = colors.surfaceContainerLowest,
            border = BorderStroke(1.dp, colors.outlineVariant.copy(alpha = 0.45f)),
            content = content,
        )
    } else {
        Surface(
            modifier = modifier,
            shape = RoundedCornerShape(16.dp),
            color = colors.surfaceContainerLowest,
            border = BorderStroke(1.dp, colors.outlineVariant.copy(alpha = 0.45f)),
            content = content,
        )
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
