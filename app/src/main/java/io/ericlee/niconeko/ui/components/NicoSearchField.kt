package io.ericlee.niconeko.ui.components

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.input.TextFieldLineLimits
import androidx.compose.foundation.text.input.TextFieldState
import androidx.compose.foundation.text.input.clearText
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp

/** Shared native search field for video and live queries. */
@Composable
fun NicoSearchField(
    state: TextFieldState,
    placeholder: String,
    onSearch: (String) -> Unit,
    modifier: Modifier = Modifier,
    showSubmitButton: Boolean = true,
    tonal: Boolean = false,
    trailingBadgeText: String? = null,
) {
    val focus = LocalFocusManager.current
    val submit = { onSearch(state.text.toString()); focus.clearFocus() }
    if (tonal) {
        val isDark = MaterialTheme.colorScheme.background.luminance() < 0.5f
        BasicTextField(
            state = state,
            modifier = modifier.fillMaxWidth(),
            lineLimits = TextFieldLineLimits.SingleLine,
            textStyle = MaterialTheme.typography.bodyMedium.copy(color = MaterialTheme.colorScheme.onSurface),
            cursorBrush = SolidColor(MaterialTheme.colorScheme.primary),
            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
            onKeyboardAction = { submit() },
            decorator = { input ->
                Surface(
                    shape = CircleShape,
                    color = if (isDark) {
                        MaterialTheme.colorScheme.surfaceContainer
                    } else {
                        MaterialTheme.colorScheme.surfaceContainerLow
                    },
                    border = BorderStroke(
                        1.dp,
                        MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.65f),
                    ),
                    shadowElevation = if (isDark) 0.dp else 1.dp,
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(46.dp),
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxSize()
                            .padding(start = 15.dp, end = 8.dp),
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        NicoIcon(
                            symbol = NicoSymbol.Search,
                            modifier = Modifier.size(19.dp),
                            tint = MaterialTheme.colorScheme.primary,
                        )
                        Box(
                            modifier = Modifier.weight(1f),
                            contentAlignment = Alignment.CenterStart,
                        ) {
                            if (state.text.isEmpty()) {
                                Text(
                                    text = placeholder,
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }
                            input()
                        }
                        when {
                            state.text.isNotEmpty() -> {
                                IconButton(
                                    onClick = { state.clearText(); onSearch("") },
                                    modifier = Modifier.size(30.dp),
                                ) {
                                    NicoIcon(
                                        symbol = NicoSymbol.Close,
                                        description = "清除搜索",
                                        modifier = Modifier.size(16.dp),
                                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                    )
                                }
                                IconButton(
                                    onClick = submit,
                                    modifier = Modifier.size(30.dp),
                                ) {
                                    NicoIcon(
                                        symbol = NicoSymbol.Arrow,
                                        description = "执行搜索",
                                        modifier = Modifier.size(18.dp),
                                        tint = MaterialTheme.colorScheme.primary,
                                    )
                                }
                            }
                            !trailingBadgeText.isNullOrBlank() -> {
                                Surface(
                                    shape = CircleShape,
                                    color = MaterialTheme.colorScheme.tertiaryContainer.copy(alpha = 0.85f),
                                ) {
                                    Text(
                                        text = trailingBadgeText,
                                        style = MaterialTheme.typography.labelSmall,
                                        fontWeight = FontWeight.Medium,
                                        color = MaterialTheme.colorScheme.onTertiaryContainer,
                                        maxLines = 1,
                                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp),
                                    )
                                }
                            }
                            showSubmitButton -> {
                                IconButton(
                                    onClick = submit,
                                    modifier = Modifier.size(30.dp),
                                ) {
                                    NicoIcon(
                                        symbol = NicoSymbol.Arrow,
                                        description = "执行搜索",
                                        modifier = Modifier.size(18.dp),
                                        tint = MaterialTheme.colorScheme.primary,
                                    )
                                }
                            }
                        }
                    }
                }
            },
        )
    } else OutlinedTextField(
        state = state,
        modifier = modifier.fillMaxWidth(),
        placeholder = { Text(placeholder) },
        lineLimits = TextFieldLineLimits.SingleLine,
        shape = RoundedCornerShape(28.dp),
        leadingIcon = {
            NicoIcon(NicoSymbol.Search, tint = MaterialTheme.colorScheme.primary)
        },
        trailingIcon = if (showSubmitButton) {
            { IconButton(onClick = submit) { NicoIcon(NicoSymbol.Arrow, "执行搜索") } }
        } else null,
        keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
        onKeyboardAction = { submit() },
    )
}
