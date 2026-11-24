package io.github.iamr0s.carvex.ui.page

import androidx.compose.foundation.layout.*
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import io.github.iamr0s.carvex.BoxProjectionPrefs
import io.github.iamr0s.carvex.R
import io.github.iamr0s.carvex.session.CanvasLayout
import io.github.iamr0s.carvex.session.CanvasSize
import io.github.iamr0s.carvex.ui.component.Panel
import io.github.iamr0s.carvex.ui.component.SectionLabel
import io.github.iamr0s.carvex.ui.component.SwitchRow

@Composable
internal fun BoxProjectionSettings() {
    val context=LocalContext.current
    val store=remember(context){BoxProjectionPrefs(context)}
    var phoneMic by remember{mutableStateOf(store.phoneMic)}
    var saved by remember{mutableStateOf(store.read())}
    var editing by remember{mutableStateOf(false)}
    var selectionFailed by remember{mutableStateOf(false)}
    val picker=rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()){uri->
        if(uri!=null)selectionFailed=!store.wallpaper(uri)
    }
    val auto=stringResource(R.string.box_auto_size)
    fun dimensions(size:CanvasSize?)=size?.let{"${it.width} × ${it.height}"}?:auto
    SectionLabel(stringResource(R.string.box_canvas))
    Panel {
        TextButton(onClick={editing=true}){
            Text(stringResource(R.string.box_layout_summary,dimensions(saved.canvas),dimensions(saved.content),saved.left,saved.bottom))
        }
        Row{
            TextButton(onClick={picker.launch(arrayOf("image/*"))}){Text(stringResource(R.string.box_wallpaper))}
            TextButton(onClick={store.wallpaper(null);selectionFailed=false}){Text(stringResource(R.string.box_default_wallpaper))}
        }
        if(selectionFailed)Text(stringResource(R.string.box_wallpaper_failed),color=MaterialTheme.colorScheme.error)
        SwitchRow(stringResource(R.string.box_phone_mic),phoneMic){phoneMic=it;store.phoneMic=it}
    }
    if(editing){
        fun fieldsFor(layout:CanvasLayout)=BoxProjectionPrefs.numbers(layout).map{it?.toString().orEmpty()}
        var fields by remember(saved){mutableStateOf(fieldsFor(saved))}
        val valid=BoxProjectionPrefs.parse(fields)
        val labels=listOf(R.string.box_width,R.string.box_height,R.string.box_input_w,R.string.box_input_h,R.string.box_left,R.string.box_bottom)
        AlertDialog(onDismissRequest={editing=false},title={Text(stringResource(R.string.box_canvas))},text={
            Column(Modifier.verticalScroll(rememberScrollState()),verticalArrangement=Arrangement.spacedBy(6.dp)){
                Text(stringResource(R.string.box_layout_hint),style=MaterialTheme.typography.bodySmall)
                for(pair in 0..2)Row(horizontalArrangement=Arrangement.spacedBy(8.dp)){
                    for(i in pair*2..pair*2+1)OutlinedTextField(value=fields[i],onValueChange={value->
                        if(value.length<=4&&value.all(Char::isDigit))fields=fields.toMutableList().also{it[i]=value}
                    },label={Text(stringResource(labels[i]))},placeholder={Text(if(i<4)auto else "0")},singleLine=true,modifier=Modifier.weight(1f),
                        keyboardOptions=KeyboardOptions(keyboardType=KeyboardType.Number))
                }
                if(valid==null)Text(stringResource(R.string.box_invalid),color=MaterialTheme.colorScheme.error)
                TextButton(onClick={fields=fieldsFor(CanvasLayout())}){Text(stringResource(R.string.box_reset))}
            }
        },confirmButton={TextButton(enabled=valid!=null,onClick={valid?.let{store.save(it);saved=it};editing=false}){
            Text(stringResource(android.R.string.ok))}},dismissButton={TextButton(onClick={editing=false}){Text(stringResource(android.R.string.cancel))}})
    }
}
