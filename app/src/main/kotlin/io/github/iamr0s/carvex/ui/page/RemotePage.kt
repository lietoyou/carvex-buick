package io.github.iamr0s.carvex.ui.page

import android.view.MotionEvent
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Home
import androidx.compose.material.icons.filled.Mouse
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.SkipNext
import androidx.compose.material.icons.filled.SkipPrevious
import androidx.compose.material.icons.filled.TouchApp
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.pointerInteropFilter
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalViewConfiguration
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import io.github.iamr0s.carvex.R
import io.github.iamr0s.carvex.sessioncore.*
import io.github.iamr0s.carvex.ui.model.DeviceViewModel
import io.github.iamr0s.carvex.ui.tool.LocalAppInsets
import io.github.iamr0s.carvex.ui.tool.toPaddingValues

@Composable
internal fun RemoteEntry(enabled: Boolean, onClick: () -> Unit) {
    val colors = MaterialTheme.colorScheme
    Surface(onClick = onClick, enabled = enabled,
        modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp),
        shape = MaterialTheme.shapes.medium, color = colors.surfaceContainerLow,
        contentColor = if (enabled) colors.onSurface else colors.onSurfaceVariant) {
        Row(Modifier.padding(16.dp), verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            Icon(Icons.Default.TouchApp, null)
            Column(Modifier.weight(1f)) {
                Text(stringResource(R.string.remote_title), style = MaterialTheme.typography.titleMedium)
                if (!enabled) Text(stringResource(R.string.remote_waiting), style = MaterialTheme.typography.bodySmall)
            }
            if (enabled) Icon(Icons.AutoMirrored.Filled.KeyboardArrowRight, null)
        }
    }
}

@Composable
internal fun RemotePage(sessionId: String?, vm: DeviceViewModel, back: () -> Unit) {
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    var handle by remember { mutableStateOf<ProjectionRemote?>(null) }
    DisposableEffect(sessionId, vm, lifecycle) {
        fun release() { handle?.close(); handle = null }
        val observer = LifecycleEventObserver { _, event ->
            when (event) {
                Lifecycle.Event.ON_RESUME -> if (handle == null && sessionId != null) handle = vm.openRemote(sessionId)
                Lifecycle.Event.ON_PAUSE -> release()
                else -> Unit
            }
        }
        lifecycle.addObserver(observer)
        onDispose { lifecycle.removeObserver(observer); release() }
    }
    val live = handle != null
    val config = LocalViewConfiguration.current
    var mouse by remember(handle) { mutableStateOf<MousePad?>(null) }
    Box(Modifier.fillMaxSize().background(Color(0xff131415)).padding(LocalAppInsets.current.content.toPaddingValues()),
        contentAlignment = Alignment.Center) {
        Column(Modifier.widthIn(max = 680.dp).fillMaxSize().padding(horizontal = 20.dp, vertical = 8.dp),
            horizontalAlignment = Alignment.CenterHorizontally) {
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                RemoteKey(Icons.Default.Close, R.string.remote_close, true, back)
                RemoteKey(Icons.AutoMirrored.Filled.ArrowBack, R.string.remote_back, live, { handle?.press(RemoteButton.BACK) })
                RemoteKey(Icons.Default.Home, R.string.remote_home, live, { handle?.press(RemoteButton.HOME) })
                val mouseLabel = stringResource(R.string.remote_mouse)
                RemoteHint(mouseLabel) {
                    IconToggleButton(checked = mouse != null, enabled = handle?.supportsCursor == true,
                        onCheckedChange = { enabled ->
                            mouse = if (enabled) MousePad(config.touchSlop, config.longPressTimeoutMillis) else null
                            handle?.cursor(mouse?.point)
                        }, modifier = Modifier.size(48.dp).background(
                            if (mouse != null) Color(0xffe4e5e6) else Color(0xff333536), CircleShape)) {
                        Icon(Icons.Default.Mouse, mouseLabel, tint = when {
                            mouse != null -> Color(0xff202122)
                            handle?.supportsCursor == true -> Color.White
                            else -> Color.Gray
                        })
                    }
                }
            }
            Spacer(Modifier.height(10.dp))
            key(handle, mouse) { TouchPad(handle, mouse, Modifier.weight(1f).fillMaxWidth()) }
            Spacer(Modifier.height(10.dp))
            Row(Modifier.widthIn(max = 368.dp).fillMaxWidth(), verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceEvenly) {
                RemoteKey(Icons.Default.SkipPrevious, R.string.remote_previous, live, { handle?.press(RemoteButton.PREVIOUS) })
                RemoteKey(null, R.string.remote_toggle, live, { handle?.press(RemoteButton.PLAY_PAUSE) })
                RemoteKey(Icons.Default.SkipNext, R.string.remote_next, live, { handle?.press(RemoteButton.NEXT) })
            }
        }
    }
}

@Composable
private fun RemoteKey(icon: ImageVector?, label: Int, enabled: Boolean, click: () -> Unit) {
    val name = stringResource(label)
    RemoteHint(name) {
        IconButton(onClick = click, enabled = enabled,
            modifier = Modifier.size(if (icon == null) 60.dp else 48.dp)
                .background(if (icon == null) Color(0xffe4e5e6) else Color(0xff333536), CircleShape)
                .semantics { contentDescription = name }) {
            val tint = if (!enabled) Color.Gray else if (icon == null) Color(0xff202122) else Color.White
            if (icon != null) Icon(icon, null, tint = tint)
            else Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(Icons.Default.PlayArrow, null, Modifier.size(20.dp), tint = tint)
                Icon(Icons.Default.Pause, null, Modifier.size(18.dp), tint = tint)
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun RemoteHint(label: String, content: @Composable () -> Unit) {
    TooltipBox(positionProvider = TooltipDefaults.rememberTooltipPositionProvider(TooltipAnchorPosition.Above),
        tooltip = { PlainTooltip { Text(label) } }, state = rememberTooltipState(), content = content)
}

@OptIn(ExperimentalComposeUiApi::class)
@Composable
private fun TouchPad(remote: ProjectionRemote?, mouse: MousePad?, modifier: Modifier) {
    var extent by remember { mutableStateOf(IntSize.Zero) }
    var contacts by remember { mutableStateOf(emptyList<PadPoint>()) }
    var pointer by remember { mutableStateOf(mouse?.point) }
    val label = stringResource(R.string.remote_pad)
    val shape = RoundedCornerShape(8.dp)
    Canvas(modifier.clip(shape).background(Color(0xff2b2d2e)).border(1.dp, Color(0xff434647), shape)
        .semantics { contentDescription = label }.onSizeChanged { extent = it }
        .pointerInteropFilter { event ->
            if (remote == null || extent.width < 1 || extent.height < 1) return@pointerInteropFilter false
            if (mouse != null) {
                when (event.actionMasked) {
                    MotionEvent.ACTION_DOWN -> mouse.down(event.x, event.y, event.eventTime)
                    MotionEvent.ACTION_MOVE, MotionEvent.ACTION_UP -> {
                        for (i in 0 until event.historySize)
                            mouse.move(event.getHistoricalX(i), event.getHistoricalY(i), extent.width, extent.height)
                        mouse.move(event.x, event.y, extent.width, extent.height)
                        if (pointer != mouse.point) {
                            pointer = mouse.point
                            remote.cursor(mouse.point)
                        }
                        if (event.actionMasked == MotionEvent.ACTION_UP && mouse.up(event.eventTime))
                            remote.tapCursor(mouse.point, event.eventTime)
                    }
                    MotionEvent.ACTION_POINTER_DOWN, MotionEvent.ACTION_CANCEL -> mouse.cancel()
                }
                return@pointerInteropFilter true
            }
            val frame = PadTouch.from(event, extent.width, extent.height)
            remote.touch(frame)
            contacts = when (event.actionMasked) {
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> emptyList()
                MotionEvent.ACTION_POINTER_UP -> frame.points.filterIndexed { i, _ -> i != event.actionIndex }
                else -> frame.points
            }
            true
        }) {
        val step = 6.dp.toPx()
        for (x in -1..1) for (y in -1..1)
            drawCircle(Color(0xff656869), 1.25.dp.toPx(), center + Offset(x * step, y * step))
        for (p in contacts) drawCircle(Color.White.copy(alpha = .22f), 14.dp.toPx(), Offset(p.x * size.width, p.y * size.height))
        pointer?.let { p ->
            val at = Offset(p.x * (size.width - 1), p.y * (size.height - 1))
            drawCircle(Color.Black, 7.dp.toPx(), at)
            drawCircle(Color.White, 5.dp.toPx(), at)
        }
    }
}
