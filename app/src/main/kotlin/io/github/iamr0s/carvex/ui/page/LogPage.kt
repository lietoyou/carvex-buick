package io.github.iamr0s.carvex.ui.page

import android.content.Intent

import io.github.iamr0s.carvex.ui.component.*
import io.github.iamr0s.carvex.ui.model.*
import io.github.iamr0s.carvex.sessioncore.BridgeStore
import io.github.iamr0s.carvex.ui.theme.AppColors
import io.github.iamr0s.carvex.ui.theme.ExtraColors

import android.content.ClipData
import android.content.ClipboardManager
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.FileDownload
import androidx.compose.material.icons.filled.Share
import androidx.compose.material.icons.filled.ExpandMore
import androidx.compose.material.icons.filled.DeleteOutline
import androidx.compose.material3.AlertDialog
import androidx.core.content.FileProvider
import androidx.compose.material3.Tab
import androidx.compose.material3.PrimaryTabRow
import androidx.compose.material3.FilledTonalIconButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.github.iamr0s.carvex.ui.model.DeviceViewModel
import io.github.iamr0s.carvex.ui.model.LogGroup
import io.github.iamr0s.carvex.ui.model.UiState
import io.github.iamr0s.carvex.R
import io.github.iamr0s.carvex.ui.tool.LocalAppInsets
import io.github.iamr0s.carvex.ui.tool.toPaddingValues
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@Composable
fun LogPage(
    state: UiState,
    vm: DeviceViewModel,
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val exportedMessage = stringResource(R.string.log_exported)
    val exportFailedMessage = stringResource(R.string.log_export_failed)
    val shareTitle = stringResource(R.string.action_share)
    val deleteFailedMessage = stringResource(R.string.diag_delete_failed)
    val copiedMessage = stringResource(R.string.log_copied)
    val x = AppColors.extra
    val safe = LocalAppInsets.current.content.toPaddingValues()
    val direction = LocalLayoutDirection.current
    val journal = BridgeStore.journal
    val history by journal.history.collectAsStateWithLifecycle()
    val active by journal.recording.collectAsStateWithLifecycle()
    val error by journal.error.collectAsStateWithLifecycle()
    var historyTab by rememberSaveable { mutableStateOf(false) }
    var exportKey by rememberSaveable { mutableStateOf<String?>(null) }
    var deleteKey by rememberSaveable { mutableStateOf<String?>(null) }

    // Export: the system file picker lets the user choose where to save the .txt file.
    val export = rememberLauncherForActivityResult(
        ActivityResultContracts.CreateDocument("text/plain"),
    ) { uri ->
        val key = exportKey
        if (uri != null) {
            scope.launch {
                try {
                    withContext(Dispatchers.IO) {
                        checkNotNull(context.contentResolver.openOutputStream(uri)).use {
                            if (key != null) journal.export(key,it)
                            else it.write(vm.logText().toByteArray(Charsets.UTF_8))
                        }
                    }
                    vm.say(exportedMessage)
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (_: Exception) {
                    vm.say(exportFailedMessage)
                }
            }
        }
    }
    fun save(key: String?) {
        exportKey = key
        export.launch(if (key != null) "projection-$key.txt" else "device-log.txt")
    }
    // Share: write the same text into cache/logs and hand it to the system chooser, so the log can
    // go straight into a chat app without hunting through the file manager.
    fun share(key: String?) {
        scope.launch {
            try {
                val file = withContext(Dispatchers.IO) {
                    val dir = java.io.File(context.cacheDir, "logs").apply { mkdirs() }
                    java.io.File(dir, if (key != null) "projection-$key.txt" else "device-log.txt").also { out ->
                        out.outputStream().use { stream ->
                            if (key != null) journal.export(key, stream)
                            else stream.write(vm.logText().toByteArray(Charsets.UTF_8))
                        }
                    }
                }
                val uri = FileProvider.getUriForFile(context, context.packageName + ".logs", file)
                val send = Intent(Intent.ACTION_SEND).apply {
                    type = "text/plain"
                    putExtra(Intent.EXTRA_STREAM, uri)
                    putExtra(Intent.EXTRA_SUBJECT, file.name)
                    addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                }
                context.startActivity(Intent.createChooser(send, shareTitle))
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                vm.say(exportFailedMessage)
            }
        }
    }
    deleteKey?.let { key ->
        AlertDialog(onDismissRequest = { deleteKey = null },
            title = { Text(stringResource(R.string.diag_delete)) }, text = { Text(key) },
            confirmButton = { TextButton(onClick = {
                deleteKey = null
                scope.launch {
                    try { journal.delete(key) } catch (e: CancellationException) { throw e }
                    catch (_: Exception) { vm.say(deleteFailedMessage) }
                }
            }) { Text(stringResource(R.string.diag_delete)) } },
            dismissButton = { TextButton(onClick = { deleteKey = null }) { Text(stringResource(R.string.action_cancel)) } })
    }

    Column(
        modifier.fillMaxSize().padding(
            start = safe.calculateLeftPadding(direction),
            top = safe.calculateTopPadding(),
            end = safe.calculateRightPadding(direction),
            bottom = safe.calculateBottomPadding(),
        ),
    ) {
        ScreenTitle(stringResource(R.string.nav_diagnostics)) {
            if (!historyTab) {
                FilledTonalIconButton(onClick = {
                    scope.launch {
                        try {
                            val text = vm.logText()
                            val clipboard = context.getSystemService(ClipboardManager::class.java)
                            clipboard.setPrimaryClip(ClipData.newPlainText("device-log", text))
                            vm.say(copiedMessage)
                        } catch (cancelled: CancellationException) {
                            throw cancelled
                        } catch (_: Exception) {
                            vm.say(exportFailedMessage)
                        }
                    }
                }) {
                    Icon(Icons.Default.ContentCopy, contentDescription = stringResource(R.string.action_copy))
                }
                Spacer(Modifier.width(8.dp))
            }
            IconButton(onClick = { share(active ?: history.firstOrNull()?.key?.takeIf { historyTab }) }) {
                Icon(
                    Icons.Default.Share,
                    contentDescription = stringResource(R.string.action_share),
                )
            }
            IconButton(onClick = { save(active ?: history.firstOrNull()?.key?.takeIf { historyTab }) }) {
                Icon(
                    Icons.Default.FileDownload,
                    contentDescription = stringResource(R.string.action_export),
                )
            }
        }
        PrimaryTabRow(selectedTabIndex = if (historyTab) 1 else 0) {
            Tab(selected = !historyTab, onClick = { historyTab = false }, text = { Text(stringResource(R.string.diag_live)) })
            Tab(selected = historyTab, onClick = { historyTab = true }, text = { Text(stringResource(R.string.diag_history)) })
        }
        error?.let { Text(stringResource(R.string.diag_error,it),Modifier.padding(horizontal=16.dp),color=MaterialTheme.colorScheme.error) }
        active?.let { Text(stringResource(R.string.diag_active,it.substringAfter('-')),Modifier.padding(horizontal=16.dp,vertical=6.dp)) }
        if (historyTab) {
            LazyColumn(Modifier.fillMaxSize()) {
                if (history.isEmpty()) item { Text(stringResource(R.string.diag_empty),Modifier.padding(20.dp)) }
                items(history,key={it.key}) { entry ->
                    Row(Modifier.fillMaxWidth().padding(horizontal=16.dp,vertical=4.dp),verticalAlignment=Alignment.CenterVertically) {
                        Column(Modifier.weight(1f)) {
                            Text(java.text.DateFormat.getDateTimeInstance().format(java.util.Date(entry.startedMillis)))
                            val status = stringResource(when(entry.status) {
                                "failed" -> R.string.diag_failed
                                "interrupted" -> R.string.diag_interrupted
                                else -> R.string.diag_complete
                            })
                            Text("$status · ${entry.sessionId} · ${android.text.format.Formatter.formatFileSize(context,entry.bytes)}",
                                style=MaterialTheme.typography.bodySmall)
                        }
                        IconButton(onClick={share(entry.key)}) { Icon(Icons.Default.Share,stringResource(R.string.action_share)) }
                        IconButton(onClick={save(entry.key)}) { Icon(Icons.Default.FileDownload,stringResource(R.string.action_export)) }
                        IconButton(onClick={deleteKey=entry.key}) { Icon(Icons.Default.DeleteOutline,stringResource(R.string.diag_delete)) }
                    }
                }
            }
            return@Column
        }
        Row(
            Modifier.fillMaxWidth().padding(horizontal = 20.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                stringResource(R.string.logs_hint),
                modifier = Modifier.weight(1f),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            val allClosed = state.logs.all { !it.open }
            IconButton(enabled=state.logs.isNotEmpty(),onClick=vm::clearLogs) {
                Icon(Icons.Default.DeleteOutline,stringResource(R.string.diag_clear))
            }
            TextButton(onClick = { vm.setAllGroups(allClosed) }) {
                Text(stringResource(if (allClosed) R.string.unfold_all else R.string.fold_all))
            }
        }

        LazyColumn(
            Modifier
                .weight(1f, fill = false)
                .padding(horizontal = 16.dp, vertical = 8.dp)
                .clip(MaterialTheme.shapes.large)
                .background(x.logBg),
        ) {
            items(state.logs, key = { it.id }) { group ->
                LogGroupView(group, x) { vm.toggleGroup(group.id) }
            }
        }
    }
}

@Composable
private fun LogGroupView(group: LogGroup, x: ExtraColors, onToggle: () -> Unit) {
    val angle by animateFloatAsState(if (group.open) 0f else -90f, tween(250), label = "chevron")
    Column {
        Row(
            Modifier
                .fillMaxWidth()
                .background(x.logHeader)
                .clickable(
                    onClickLabel = stringResource(if (group.open) R.string.action_fold else R.string.action_unfold),
                    onClick = onToggle,
                )
                .heightIn(min = 44.dp)
                .padding(horizontal = 14.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Icon(Icons.Default.ExpandMore, contentDescription = null, modifier = Modifier.rotate(angle), tint = Color.White)
            Spacer(Modifier.width(8.dp))
            Text(
                "${group.time} ${group.title}",
                modifier = Modifier.weight(1f),
                color = Color.White,
                fontWeight = FontWeight.Medium,
                fontSize = 13.sp,
            )
            Text("${group.lines.size}", color = x.logDim, fontSize = 13.sp)
        }
        AnimatedVisibility(visible = group.open) {
            Text(
                text = groupText(group, x),
                fontFamily = FontFamily.Monospace,
                fontSize = 12.5.sp,
                lineHeight = 21.sp,
                color = x.logText,
                softWrap = false, // long lines stay on one line...
                modifier = Modifier
                    .horizontalScroll(rememberScrollState()) // ...and scroll sideways
                    .padding(horizontal = 14.dp, vertical = 8.dp),
            )
        }
    }
}

private fun groupText(group: LogGroup, x: ExtraColors): AnnotatedString = buildAnnotatedString {
    group.lines.forEachIndexed { i, line ->
        if (i > 0) append('\n')
        withStyle(SpanStyle(color = x.logDim)) { append(line.time) }
        append(' ')
        val levelColor = when (line.level) {
            "WARN" -> x.warn
            "ERROR" -> x.bad
            else -> x.info
        }
        withStyle(SpanStyle(color = levelColor)) { append(line.level.padEnd(5)) }
        append(line.message)
    }
}
