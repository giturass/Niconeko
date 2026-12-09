package io.ericlee.niconeko.ui.components

import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.IconButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.dp

/** Shared native search field for video and live queries. */
@Composable
fun NicoSearchField(value: String, onValueChange: (String) -> Unit, placeholder: String,
    onSearch: (String) -> Unit, modifier: Modifier = Modifier, showSubmitButton: Boolean = true) {
    val focus = LocalFocusManager.current
    val submit = { onSearch(value); focus.clearFocus() }
    OutlinedTextField(value = value, onValueChange = onValueChange, modifier = modifier.fillMaxWidth(),
        placeholder = { Text(placeholder) }, singleLine = true, shape = RoundedCornerShape(28.dp),
        leadingIcon = { NicoIcon(NicoSymbol.Search) },
        trailingIcon = if (showSubmitButton) {
            { IconButton(onClick = submit) { NicoIcon(NicoSymbol.Arrow, "执行搜索") } }
        } else null,
        keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
        keyboardActions = KeyboardActions(onSearch = { submit() }))
}
