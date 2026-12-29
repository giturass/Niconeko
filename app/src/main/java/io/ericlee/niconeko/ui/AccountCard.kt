package io.ericlee.niconeko.ui

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.GenericShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.withTransform
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import coil.compose.AsyncImage
import io.ericlee.niconeko.R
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
    val signedIn = state.hasSession
    val profile = state.profile
    val palette = accountCardPalette(MaterialTheme.colorScheme.background.luminance() < 0.5f)
    val fontScale = LocalDensity.current.fontScale.coerceAtLeast(1f)
    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(32.dp),
        color = palette.body,
        contentColor = palette.onBody,
    ) {
        BoxWithConstraints(Modifier.fillMaxWidth()) {
            val compact = maxWidth < 320.dp || fontScale > 1.3f
            val avatarSize = (maxWidth * if (!signedIn) 0.17f else if (compact) 0.18f else 0.20f)
                .coerceIn(52.dp, 80.dp)
            val mascotWidth = (maxWidth * if (compact) 0.26f else (114f / 360f)).coerceAtMost(124.dp)
            val mascotHeight = mascotWidth * (85f / 114f)
            val heroHeight = if (signedIn) {
                (maxWidth * (113f / 360f)).coerceIn(113.dp, 152.dp) * fontScale
            } else {
                (maxWidth * (89f / 360f)).coerceIn(88.dp, 132.dp) * fontScale
            }
            Column(Modifier.fillMaxWidth()) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(heroHeight)
                        .clipToBounds()
                        .background(palette.hero)
                        .accountHeroWaves(palette)
                        .padding(start = 18.dp, end = mascotWidth * 0.85f, top = 12.dp, bottom = 12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(14.dp),
                ) {
                    AccountHeroAvatar(
                        avatarUrl = profile?.avatarUrl,
                        signedIn = signedIn,
                        size = avatarSize,
                        onClick = onOpenProfile.takeIf { signedIn && profile != null },
                    )
                    Column(
                        Modifier.weight(1f).clip(RoundedCornerShape(6.dp))
                            .clickable(enabled = signedIn && profile != null, onClick = onOpenProfile),
                        verticalArrangement = Arrangement.spacedBy(5.dp),
                    ) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .heightIn(min = 32.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text(
                                text = if (signedIn) profile?.nickname ?: "已登录" else "未登录",
                                modifier = Modifier.weight(1f, fill = false),
                                style = MaterialTheme.typography.titleLarge,
                                fontWeight = FontWeight.Bold,
                                color = Color.White,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                            if (signedIn && profile != null) {
                                NicoIcon(
                                    NicoSymbol.ChevronRight,
                                    modifier = Modifier.padding(start = 4.dp).size(18.dp),
                                    tint = Color(0xFFEFE3FF),
                                )
                            }
                        }
                        if (signedIn && profile != null) {
                            Text(
                                text = "UID ${profile.userId}",
                                style = MaterialTheme.typography.labelLarge,
                                color = Color(0xFFEFE3FF),
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                            AccountMembershipBadge(profile.isPremium)
                        }
                    }
                }
                Column(
                    modifier = Modifier.fillMaxWidth()
                        .padding(start = 12.dp, end = 12.dp, top = if (signedIn) 10.dp else 18.dp, bottom = 12.dp),
                    verticalArrangement = Arrangement.spacedBy(
                        if (state.loading || state.error != null || signedIn && (social.loading || social.error != null)) 8.dp
                        else 1.dp,
                    ),
                ) {
                    if (signedIn) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            AccountSocialMetric(
                                count = social.counts?.followerCount,
                                label = "粉丝",
                                palette = palette,
                                compact = compact,
                                onClick = onOpenFollowers,
                                modifier = Modifier.weight(1f),
                            )
                            VerticalDivider(
                                modifier = Modifier.height(20.dp).clip(CircleShape),
                                thickness = 1.5.dp,
                                color = palette.divider,
                            )
                            AccountSocialMetric(
                                count = social.counts?.followingCount,
                                label = "关注",
                                palette = palette,
                                compact = compact,
                                onClick = onOpenFollowing,
                                modifier = Modifier.weight(1f),
                            )
                        }
                    }
                    if (state.loading || signedIn && social.loading) {
                        LinearProgressIndicator(
                            modifier = Modifier.fillMaxWidth().clip(CircleShape),
                            color = palette.primaryButton,
                            trackColor = palette.secondaryButton,
                        )
                    }
                    state.error?.let { AccountCardError(it) }
                    if (signedIn) {
                        social.error?.let {
                            AccountCardError(it, onRefreshSocial, !social.loading)
                        }
                        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(3.dp)) {
                            AccountCardButton(
                                text = "切换账号",
                                symbol = NicoSymbol.SwitchAccount,
                                onClick = onLogin,
                                enabled = !state.loading,
                                containerColor = palette.primaryButton,
                                contentColor = palette.onPrimaryButton,
                                showIcon = !compact,
                                shape = RoundedCornerShape(topStart = 48.dp, bottomStart = 48.dp, topEnd = 8.dp, bottomEnd = 8.dp),
                                modifier = Modifier.weight(1f),
                            )
                            AccountCardButton(
                                text = "退出登录",
                                symbol = NicoSymbol.Logout,
                                onClick = onLogout,
                                enabled = !state.loading,
                                containerColor = palette.secondaryButton,
                                contentColor = palette.onBody,
                                showIcon = !compact,
                                shape = RoundedCornerShape(topStart = 8.dp, bottomStart = 8.dp, topEnd = 48.dp, bottomEnd = 48.dp),
                                modifier = Modifier.weight(1f),
                            )
                        }
                    } else {
                        AccountCardButton(
                            text = "登录账号",
                            symbol = NicoSymbol.Login,
                            onClick = onLogin,
                            enabled = !state.loading,
                            containerColor = palette.primaryButton,
                            contentColor = palette.onPrimaryButton,
                            shape = CircleShape,
                            modifier = Modifier.fillMaxWidth(),
                        )
                    }
                }
            }
            Image(
                painter = painterResource(R.drawable.account_card_cat),
                contentDescription = null,
                modifier = Modifier.align(Alignment.TopEnd)
                    .offset(x = (-6).dp, y = heroHeight - mascotHeight + 12.dp)
                    .size(mascotWidth, mascotHeight),
            )
        }
    }
}

@Composable
private fun AccountCardButton(
    text: String,
    symbol: NicoSymbol,
    onClick: () -> Unit,
    enabled: Boolean,
    containerColor: Color,
    contentColor: Color,
    shape: androidx.compose.ui.graphics.Shape,
    modifier: Modifier,
    showIcon: Boolean = true,
) {
    Button(
        onClick = onClick,
        enabled = enabled,
        modifier = modifier.heightIn(min = 48.dp),
        shape = shape,
        colors = ButtonDefaults.buttonColors(containerColor = containerColor, contentColor = contentColor),
        contentPadding = PaddingValues(horizontal = 10.dp, vertical = 12.dp),
    ) {
        if (showIcon) {
            NicoIcon(symbol, modifier = Modifier.size(18.dp))
            Spacer(Modifier.width(8.dp))
        }
        Text(
            text, modifier = Modifier.weight(1f, fill = false), style = MaterialTheme.typography.labelLarge,
            fontWeight = FontWeight.SemiBold, maxLines = 2, textAlign = TextAlign.Center,
        )
    }
}

@Composable
private fun AccountSocialMetric(
    count: Long?,
    label: String,
    palette: AccountCardPalette,
    compact: Boolean,
    onClick: () -> Unit,
    modifier: Modifier,
) {
    Row(
        modifier = modifier.clip(RoundedCornerShape(12.dp)).clickable(onClick = onClick)
            .heightIn(min = 48.dp).padding(horizontal = 4.dp, vertical = 6.dp),
        horizontalArrangement = Arrangement.spacedBy(6.dp, Alignment.CenterHorizontally),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        val value = count?.let(::compactCount) ?: "—"
        if (compact) {
            Column(Modifier.weight(1f, fill = false), horizontalAlignment = Alignment.CenterHorizontally) {
                Text(value, style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold,
                    maxLines = 1, overflow = TextOverflow.Ellipsis)
                Text(label, style = MaterialTheme.typography.labelMedium, color = palette.muted, maxLines = 1)
            }
        } else {
            Text(value, modifier = Modifier.weight(1f, fill = false),
                style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.Bold,
                maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(label, style = MaterialTheme.typography.labelLarge, color = palette.muted, maxLines = 1)
        }
        NicoIcon(NicoSymbol.ChevronRight, modifier = Modifier.size(18.dp), tint = palette.muted)
    }
}

@Composable
private fun AccountCardError(error: String, onRetry: (() -> Unit)? = null, retryEnabled: Boolean = true) {
    Surface(
        shape = RoundedCornerShape(12.dp),
        color = MaterialTheme.colorScheme.errorContainer,
        contentColor = MaterialTheme.colorScheme.onErrorContainer,
    ) {
        Row(
            Modifier.fillMaxWidth().padding(start = 10.dp, end = if (onRetry == null) 10.dp else 4.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(error, modifier = Modifier.weight(1f).padding(vertical = 8.dp),
                style = MaterialTheme.typography.bodySmall)
            if (onRetry != null) TextButton(onClick = onRetry, enabled = retryEnabled) { Text("重试") }
        }
    }
}

@Composable
private fun AccountMembershipBadge(isPremium: Boolean) {
    val contentColor = if (isPremium) Color(0xFF654300) else Color(0xFF18583F)
    Surface(
        shape = CircleShape,
        color = if (isPremium) Color(0xFFFFE8A3) else Color(0xFFCEF6E1),
        contentColor = contentColor,
    ) {
        Row(
            Modifier.padding(horizontal = 9.dp, vertical = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(5.dp),
        ) {
            if (isPremium) NicoIcon(NicoSymbol.Crown, modifier = Modifier.size(13.dp))
            else Box(Modifier.size(6.dp).background(contentColor, CircleShape))
            Text(if (isPremium) "高级会员" else "普通会员",
                style = MaterialTheme.typography.labelSmall, fontWeight = FontWeight.SemiBold, maxLines = 1)
        }
    }
}

@Composable
private fun AccountHeroAvatar(avatarUrl: String?, signedIn: Boolean, size: Dp, onClick: (() -> Unit)?) {
    val avatarShape = if (signedIn) CircleShape else AccountGuestAvatarShape
    Box(
        modifier = Modifier.size(size).clip(avatarShape)
            .then(if (onClick != null) Modifier.clickable(onClick = onClick)
                .semantics { contentDescription = "个人主页" } else Modifier)
            .background(Color(0xFFEFE3FF))
            .padding(if (signedIn) 3.dp else 0.dp)
            .clip(avatarShape),
        contentAlignment = Alignment.Center,
    ) {
        NicoIcon(NicoSymbol.Person, modifier = Modifier.size(size * 0.38f), tint = Color(0xFF503787))
        if (signedIn && !avatarUrl.isNullOrBlank()) {
            AsyncImage(avatarUrl, contentDescription = null, contentScale = ContentScale.Crop,
                modifier = Modifier.fillMaxSize())
        }
    }
}

private val AccountGuestAvatarShape = GenericShape { size, _ ->
    val radius = min(size.width, size.height) / 2f
    val steps = 9 * 16
    for (i in 0..steps) {
        val theta = 2.0 * PI * i / steps
        val r = radius * (0.915f + 0.085f * cos(9 * theta).toFloat())
        val x = size.width / 2f + r * cos(theta).toFloat()
        val y = size.height / 2f + r * sin(theta).toFloat()
        if (i == 0) moveTo(x, y) else lineTo(x, y)
    }
    close()
}

private fun Modifier.accountHeroWaves(palette: AccountCardPalette) = drawBehind {
    withTransform({ scale(size.width / 360f, size.height / 113f, pivot = Offset.Zero) }) {
        drawPath(Path().apply {
            moveTo(162f, 120f)
            cubicTo(182f, 91f, 209f, 100f, 217f, 74f)
            cubicTo(225f, 48f, 259f, 48f, 260f, 17f)
            quadraticTo(261f, 5f, 249f, -5f)
            lineTo(382f, -5f); lineTo(382f, 120f); close()
        }, palette.waveOne)
        drawPath(Path().apply {
            moveTo(203f, 120f)
            quadraticTo(218f, 84f, 254f, 82f)
            cubicTo(293f, 80f, 263f, 21f, 323f, 25f)
            quadraticTo(349f, 27f, 360f, -8f)
            lineTo(375f, -8f); lineTo(375f, 129f); close()
        }, palette.waveTwo)
        drawPath(Path().apply {
            moveTo(270f, 115f)
            quadraticTo(283f, 84f, 319f, 87f)
            quadraticTo(355f, 90f, 375f, 55f)
            lineTo(369f, 117f); close()
        }, palette.waveThree)
        drawPath(Path().apply {
            moveTo(-17f, 45f)
            cubicTo(18f, 34f, 23f, 93f, 53f, 97f)
            quadraticTo(88f, 103f, 106f, 125f)
            lineTo(-16f, 125f); close()
        }, palette.waveLeft)
        fun star(x: Float, y: Float, radius: Float, color: Color) {
            drawPath(Path().apply {
                moveTo(x, y - radius)
                quadraticTo(x + radius * 0.12f, y - radius * 0.12f, x + radius, y)
                quadraticTo(x + radius * 0.12f, y + radius * 0.12f, x, y + radius)
                quadraticTo(x - radius * 0.12f, y + radius * 0.12f, x - radius, y)
                quadraticTo(x - radius * 0.12f, y - radius * 0.12f, x, y - radius)
                close()
            }, color)
        }
        star(258f, 35f, 5.2f, Color(0xFFE7D4FF))
        star(338f, 31f, 8.4f, Color(0xFFFFF2C9))
        star(235f, 64f, 11f, Color(0xFFFFDFA0))
        drawCircle(Color(0xFFCDB7F5), 2.8f, Offset(304f, 35f))
        drawCircle(Color(0xFFCAB5FD), 2.1f, Offset(221f, 86f))
    }
}

@Immutable
private data class AccountCardPalette(
    val hero: Color,
    val waveOne: Color,
    val waveTwo: Color,
    val waveThree: Color,
    val waveLeft: Color,
    val body: Color,
    val onBody: Color,
    val muted: Color,
    val divider: Color,
    val primaryButton: Color,
    val onPrimaryButton: Color,
    val secondaryButton: Color,
)

private fun accountCardPalette(dark: Boolean) = if (dark) {
    AccountCardPalette(
        hero = Color(0xFF4E357E), waveOne = Color(0xFF61469B), waveTwo = Color(0xFF7958B0),
        waveThree = Color(0xFFA080D6), waveLeft = Color(0xFF5E418C),
        body = Color(0xFF2C2538), onBody = Color(0xFFF1E7FF), muted = Color(0xFFD6C8E5),
        divider = Color(0xFF51475E), primaryButton = Color(0xFFD3BBFF),
        onPrimaryButton = Color(0xFF392067), secondaryButton = Color(0xFF473B5B),
    )
} else {
    AccountCardPalette(
        hero = Color(0xFF6950A1), waveOne = Color(0xFF7E61B4), waveTwo = Color(0xFF9576CB),
        waveThree = Color(0xFFB598EC), waveLeft = Color(0xFF785AB0),
        body = Color(0xFFEEE6FC), onBody = Color(0xFF281348), muted = Color(0xFF554C63),
        divider = Color(0xFFD0C2E1), primaryButton = Color(0xFF6950A1),
        onPrimaryButton = Color.White, secondaryButton = Color(0xFFE0D3F5),
    )
}
