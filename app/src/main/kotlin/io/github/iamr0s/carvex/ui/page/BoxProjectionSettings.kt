package io.github.iamr0s.carvex.ui.page

import androidx.compose.foundation.layout.*
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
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
import io.github.iamr0s.carvex.BoxProjectionPrefs
import io.github.iamr0s.carvex.R
import io.github.iamr0s.carvex.session.CanvasLayout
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
            }
            if (layout == null) Text(stringResource(R.string.box_invalid), color = MaterialTheme.colorScheme.error)
            Text(stringResource(R.string.box_layout_hint), style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant)
            FlowRow(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                Button(enabled = layout != null && layout != saved, onClick = {
                    layout?.let {
                        store.save(it)
                        saved = it
                        fields = it.editFields()
                        focus.clearFocus()
                    }
                }) { Text(stringResource(R.string.box_save)) }
                TextButton(enabled = fields != CanvasLayout().editFields(), onClick = {
                    fields = CanvasLayout().editFields()
                }) { Text(stringResource(R.string.box_reset)) }
            }
        }
    }
}

@Composable
internal fun ProjectionOptions() {
    val context=LocalContext.current
    val store=remember(context){BoxProjectionPrefs(context)}
    var phoneMic by remember{mutableStateOf(store.phoneMic)}
    var selectionFailed by remember{mutableStateOf(false)}
    val picker=rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()){uri->
        if(uri!=null)selectionFailed=!store.wallpaper(uri)
    }
    SectionLabel(stringResource(R.string.box_projection_options))
    Panel {
        FlowRow{
            TextButton(onClick={picker.launch(arrayOf("image/*"))}){Text(stringResource(R.string.box_wallpaper))}
            TextButton(onClick={store.wallpaper(null);selectionFailed=false}){Text(stringResource(R.string.box_default_wallpaper))}
        }
        if(selectionFailed)Text(stringResource(R.string.box_wallpaper_failed),color=MaterialTheme.colorScheme.error)
        SwitchRow(stringResource(R.string.box_phone_mic),phoneMic){phoneMic=it;store.phoneMic=it}
    }
}
