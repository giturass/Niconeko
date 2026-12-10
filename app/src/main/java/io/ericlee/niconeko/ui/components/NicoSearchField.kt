package io.ericlee.niconeko.ui.components

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp

/** Shared native search field for video and live queries. */
@Composable
fun NicoSearchField(value: String, onValueChange: (String) -> Unit, placeholder: String,
    onSearch: (String) -> Unit, modifier: Modifier = Modifier, showSubmitButton: Boolean = true,
    tonal: Boolean = false) {
    val focus = LocalFocusManager.current
    val submit = { onSearch(value); focus.clearFocus() }
    if (tonal) {
        BasicTextField(value = value, onValueChange = onValueChange, modifier = modifier.fillMaxWidth(),
            singleLine = true, textStyle = MaterialTheme.typography.bodyLarge.copy(color = MaterialTheme.colorScheme.onSurface),
            cursorBrush = SolidColor(MaterialTheme.colorScheme.primary),
            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
            keyboardActions = KeyboardActions(onSearch = { submit() }),
            decorationBox = { input ->
                Surface(shape = RoundedCornerShape(28.dp), color = MaterialTheme.colorScheme.surfaceContainerHigh) {
                    Row(Modifier.padding(18.dp), horizontalArrangement = Arrangement.spacedBy(14.dp),
                        verticalAlignment = Alignment.CenterVertically) {
                        NicoIcon(NicoSymbol.Search)
                        Box(Modifier.weight(1f)) {
                            if (value.isEmpty()) Text(placeholder, style = MaterialTheme.typography.bodyLarge,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                maxLines = 1, overflow = TextOverflow.Ellipsis)
                            input()
                        }
                        if (showSubmitButton) IconButton(onClick = submit) { NicoIcon(NicoSymbol.Arrow, "执行搜索") }
                    }
                }
            })
    } else OutlinedTextField(value = value, onValueChange = onValueChange, modifier = modifier.fillMaxWidth(),
        placeholder = { Text(placeholder) }, singleLine = true, shape = RoundedCornerShape(28.dp),
        leadingIcon = { NicoIcon(NicoSymbol.Search) },
        trailingIcon = if (showSubmitButton) {
            { IconButton(onClick = submit) { NicoIcon(NicoSymbol.Arrow, "执行搜索") } }
        } else null,
        keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
        keyboardActions = KeyboardActions(onSearch = { submit() }))
}
