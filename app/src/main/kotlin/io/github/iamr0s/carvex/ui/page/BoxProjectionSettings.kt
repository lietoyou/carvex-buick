package io.github.iamr0s.carvex.ui.page

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.github.iamr0s.carvex.BoxProjectionPrefs
import io.github.iamr0s.carvex.R
import io.github.iamr0s.carvex.session.CanvasLayout
import io.github.iamr0s.carvex.sessioncore.BridgeStore
import io.github.iamr0s.carvex.sessioncore.Options
import io.github.iamr0s.carvex.ui.component.Panel
import io.github.iamr0s.carvex.ui.component.SectionLabel
import io.github.iamr0s.carvex.ui.component.SwitchRow

private fun CanvasLayout.editFields() =
    BoxProjectionPrefs.numbers(this).mapTo(ArrayList<String>(6)) { it?.toString().orEmpty() }

@Composable
internal fun VideoSizeSettings() {
    val context = LocalContext.current
    val store = remember(context) { BoxProjectionPrefs(context) }
    var saved by remember(store) { mutableStateOf(store.read()) }
    var fields by rememberSaveable { mutableStateOf(saved.editFields()) }
    val options by BridgeStore.options.collectAsStateWithLifecycle()
    var dpiText by rememberSaveable { mutableStateOf(options.dpi.toString()) }
    val dpi = dpiText.toIntOrNull()?.takeIf { it in Options.REPORTED_DPI_RANGE }
    val layout = BoxProjectionPrefs.parse(fields)
    val focus = LocalFocusManager.current
    SectionLabel(stringResource(R.string.video_size_title))
    Panel {
        Column(Modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            val groups = listOf(R.string.box_base_size, R.string.box_content_size, R.string.box_position)
            for ((group, title) in groups.withIndex()) {
                val position = group == 2
                Text(stringResource(title), style = MaterialTheme.typography.titleSmall)
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    for (axis in 0..1) {
                        val index = 2 * group + axis
                        val label = when {
                            position -> if (axis == 0) R.string.box_x else R.string.box_y
                            else -> if (axis == 0) R.string.box_width else R.string.box_height
                        }
                        OutlinedTextField(
                            value = fields[index],
                            onValueChange = { value ->
                                if (value.length <= 4 && value.all(Char::isDigit)) {
                                    fields = ArrayList(fields).apply { this[index] = value }
                                }
                            },
                            label = { Text(stringResource(label)) },
                            placeholder = { Text(if (position) "0" else stringResource(R.string.box_auto_size)) },
                            modifier = Modifier.weight(1f),
                            singleLine = true,
                            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number,
                                imeAction = if (index == fields.lastIndex) ImeAction.Done else ImeAction.Next),
                        )
                    }
                }
                if (title == R.string.box_content_size) {
                    OutlinedTextField(
                        value = dpiText,
                        onValueChange = { value -> if (value.all(Char::isDigit)) dpiText = value },
                        label = { Text(stringResource(R.string.box_reported_dpi)) },
                        singleLine = true,
                        isError = dpi == null,
                        modifier = Modifier.fillMaxWidth(),
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number, imeAction = ImeAction.Next),
                    )
                    if (dpi == null) Text(
                        stringResource(R.string.box_invalid_dpi, Options.REPORTED_DPI_RANGE.first, Options.REPORTED_DPI_RANGE.last),
                        color = MaterialTheme.colorScheme.error,
                    )
                }
            }
            if (layout == null) Text(stringResource(R.string.box_invalid), color = MaterialTheme.colorScheme.error)
            Text(stringResource(R.string.box_layout_hint), style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant)
            FlowRow(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                Button(enabled = layout != null && dpi != null && (layout != saved || dpi != options.dpi), onClick = {
                    if (layout != null && dpi != null) {
                        if (dpi != options.dpi) BridgeStore.configure(BridgeStore.options.value.copy(dpi = dpi))
                        if (layout != saved) store.save(layout)
                        saved = layout
                        fields = layout.editFields()
                        dpiText = dpi.toString()
                        focus.clearFocus()
                    }
                }) { Text(stringResource(R.string.box_save)) }
                TextButton(enabled = fields != CanvasLayout().editFields() || dpiText != Options.DEFAULT_REPORTED_DPI.toString(), onClick = {
                    fields = CanvasLayout().editFields()
                    dpiText = Options.DEFAULT_REPORTED_DPI.toString()
                }) { Text(stringResource(R.string.box_reset)) }
            }
        }
    }
}

@Composable
internal fun PhoneMicSettings() {
    val context=LocalContext.current
    val store=remember(context){BoxProjectionPrefs(context)}
    var phoneMic by remember{mutableStateOf(store.phoneMic)}
    SectionLabel(stringResource(R.string.paper_mic_title))
    Panel {
        SwitchRow(stringResource(R.string.box_phone_mic),phoneMic){phoneMic=it;store.phoneMic=it}
    }
}
