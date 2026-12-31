package io.ericlee.niconeko.ui.components

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.ericlee.niconeko.ui.translation.TranslationViewModel
import io.ericlee.niconeko.ui.creator.creatorName
import io.ericlee.niconeko.ui.creator.rememberCreator
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import coil.compose.AsyncImage
import coil.request.ImageRequest
import io.ericlee.niconeko.data.Video
import java.util.Locale

fun compactCount(value: Long): String = when {
    value >= 100_000_000 -> String.format(Locale.ROOT, "%.1f亿", value / 100_000_000.0)
    value >= 10_000 -> String.format(Locale.ROOT, "%.1f万", value / 10_000.0)
    else -> value.toString()
}

internal fun formatVideoDuration(seconds: Int): String = if (seconds >= 3600) {
    String.format(Locale.ROOT, "%d:%02d:%02d", seconds / 3600, seconds % 3600 / 60, seconds % 60)
} else String.format(Locale.ROOT, "%d:%02d", seconds / 60, seconds % 60)

private fun duration(seconds: Int): String = formatVideoDuration(seconds)

/** Isolates translation flow collection to just the Text node, skipping loading-only recompositions. */
@Composable
fun TranslatedTitleText(
    source: String,
    autoTranslate: Boolean,
    translationModel: TranslationViewModel,
    style: androidx.compose.ui.text.TextStyle,
    modifier: Modifier = Modifier,
    fontWeight: FontWeight? = null,
    maxLines: Int = 2,
    minLines: Int = 1,
    delayMillis: Long = 500L,
) {
    val translated = if (autoTranslate) {
        val cacheRevision by translationModel.cacheRevision.collectAsStateWithLifecycle()
        val initial = remember(source, translationModel) { translationModel.peekCached(source) }
        val text by remember(source, translationModel) {
            translationModel.stateFor(source).map { it?.translated }.distinctUntilChanged()
        }.collectAsStateWithLifecycle(initialValue = initial)
        LaunchedEffect(source, translationModel, cacheRevision) {
            if (text == null) {
                if (delayMillis > 0L) delay(delayMillis) // Flinging past a card should not enqueue work.
                translationModel.translate(source)
            }
        }
        text
    } else null
    Text(
        text = translated ?: source,
        style = style,
        fontWeight = fontWeight,
        maxLines = maxLines,
        minLines = minLines,
        overflow = TextOverflow.Ellipsis,
        modifier = modifier,
    )
}

@Composable
fun TranslatedVideoCard(
    video: Video, saved: Boolean, queued: Boolean, compact: Boolean, autoTranslate: Boolean,
    translationModel: TranslationViewModel, onOpen: () -> Unit, onSave: () -> Unit, onQueue: () -> Unit,
) {
    val creator = rememberCreator(video, waitMillis = 350)
    VideoCard(video, saved, onOpen, onSave, queued, onQueue, compact,
        authorName = video.creatorName(creator.creator).ifBlank {
            when {
                creator.loading -> "UP 主加载中…"
                creator.error != null -> "UP 主信息加载失败"
                else -> "暂无 UP 主信息"
            }
        },
        onRetryCreator = creator.retry.takeIf { creator.error != null },
        titleContent = { style, mod ->
            TranslatedTitleText(
                source = video.title,
                autoTranslate = autoTranslate,
                translationModel = translationModel,
                style = style,
                fontWeight = FontWeight.SemiBold,
                maxLines = 2,
                minLines = 2,
                modifier = mod,
            )
        })
}

@Composable
fun VideoCard(
    video: Video, saved: Boolean, onOpen: () -> Unit, onSave: () -> Unit,
    queued: Boolean = false, onQueue: () -> Unit = {}, compact: Boolean = false,
    title: String = video.title,
    authorName: String = video.creatorName(),
    onRetryCreator: (() -> Unit)? = null,
    titleContent: (@Composable (androidx.compose.ui.text.TextStyle, Modifier) -> Unit)? = null,
) {
    var menu by remember { mutableStateOf(false) }
    val durationText = remember(video.durationSeconds) { duration(video.durationSeconds) }
    val statsText = remember(video.countsKnown, video.viewCount, video.commentCount) {
        if (video.countsKnown) "${compactCount(video.viewCount)} 播放 · ${compactCount(video.commentCount)} 弹幕" else ""
    }
    val publishedDate = remember(video.publishedAt) { video.publishedAt.take(10) }
    Card(onClick = onOpen, shape = MaterialTheme.shapes.medium,
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow)) {
        Box(Modifier.fillMaxWidth().aspectRatio(16f / 9f).clip(MaterialTheme.shapes.medium)) {
            VideoThumbnail(video.thumbnailUrl, Modifier.fillMaxSize())
            Surface(color = Color.Black.copy(alpha = 0.72f), contentColor = Color.White, shape = MaterialTheme.shapes.extraSmall,
                modifier = Modifier.align(Alignment.BottomEnd).padding(7.dp)) {
                Text(durationText, style = MaterialTheme.typography.labelSmall,
                    modifier = Modifier.padding(horizontal = 6.dp, vertical = 3.dp))
            }
            if (queued) Surface(color = MaterialTheme.colorScheme.primaryContainer,
                shape = MaterialTheme.shapes.extraSmall, modifier = Modifier.align(Alignment.TopStart).padding(7.dp)) {
                Text("稍后再看", style = MaterialTheme.typography.labelSmall,
                    modifier = Modifier.padding(horizontal = 6.dp, vertical = 3.dp))
            }
        }
        val titleStyle = if (compact) MaterialTheme.typography.bodyMedium else MaterialTheme.typography.titleMedium
        val titleModifier = Modifier.padding(start = 10.dp, end = 10.dp, top = 10.dp)
        if (titleContent != null) {
            titleContent(titleStyle, titleModifier)
        } else {
            Text(title, style = titleStyle, fontWeight = FontWeight.SemiBold, maxLines = 2, minLines = 2,
                overflow = TextOverflow.Ellipsis, modifier = titleModifier)
        }
        Row(Modifier.padding(start = 10.dp), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                if (authorName.isNotBlank()) Text(authorName,
                    style = MaterialTheme.typography.labelMedium, maxLines = 1, overflow = TextOverflow.Ellipsis,
                    color = MaterialTheme.colorScheme.onSurfaceVariant)
                if (statsText.isNotEmpty()) Text(statsText,
                    style = MaterialTheme.typography.labelSmall, maxLines = 1, overflow = TextOverflow.Ellipsis,
                    color = MaterialTheme.colorScheme.onSurfaceVariant)
                if (publishedDate.isNotEmpty()) Text(publishedDate, style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            Box {
                IconButton(onClick = { menu = true }) { NicoIcon(NicoSymbol.MoreVertical, "视频选项", Modifier.size(18.dp)) }
                DropdownMenu(menu, onDismissRequest = { menu = false }) {
                    if (onRetryCreator != null) DropdownMenuItem(text = { Text("重试 UP 主信息") },
                        onClick = { menu = false; onRetryCreator() })
                    DropdownMenuItem(text = { Text(if (saved) "管理收藏" else "收藏视频") },
                        onClick = { menu = false; onSave() })
                    DropdownMenuItem(text = { Text(if (queued) "移出稍后再看" else "稍后再看") },
                        onClick = { menu = false; onQueue() })
                }
            }
        }
    }
}

@Composable
internal fun VideoThumbnail(url: String, modifier: Modifier = Modifier) {
    val context = LocalContext.current
    var loaded by remember(url) { mutableStateOf(false) }
    val request = remember(context, url) {
        ImageRequest.Builder(context)
            .data(url)
            .crossfade(true)
            .build()
    }
    Box(modifier.background(MaterialTheme.colorScheme.surfaceContainerHigh), contentAlignment = Alignment.Center) {
        if (!loaded) {
            NicoIcon(
                NicoSymbol.Tv,
                modifier = Modifier.size(36.dp),
                tint = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.45f),
            )
        }
        if (url.isNotBlank()) {
            AsyncImage(
                model = request,
                contentDescription = null,
                modifier = Modifier.fillMaxSize(),
                contentScale = ContentScale.Crop,
                onSuccess = { loaded = true },
                onError = { loaded = false },
            )
        }
    }
}

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
fun EmptyPanel(symbol: NicoSymbol, title: String, subtitle: String = "", action: (@Composable () -> Unit)? = null) {
    Column(Modifier.fillMaxWidth().padding(horizontal = 24.dp, vertical = 44.dp),
        horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(14.dp)) {
        Surface(
            shape = MaterialShapes.Cookie9Sided.toShape(),
            color = MaterialTheme.colorScheme.secondaryContainer,
            contentColor = MaterialTheme.colorScheme.onSecondaryContainer,
        ) {
            NicoIcon(symbol, modifier = Modifier.padding(24.dp).size(32.dp))
        }
        Text(title, style = MaterialTheme.typography.titleLarge)
        if (subtitle.isNotBlank()) Text(subtitle, style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            textAlign = androidx.compose.ui.text.style.TextAlign.Center)
        action?.invoke()
    }
}
