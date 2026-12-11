package io.github.iamr0s.carvex.ui.page

import io.github.iamr0s.carvex.ui.component.*
import io.github.iamr0s.carvex.ui.host.HostEntries
import io.github.iamr0s.carvex.sessioncore.DeviceHistory
import io.github.iamr0s.carvex.ui.model.*
import io.github.iamr0s.carvex.ui.screen.Nav
import io.github.iamr0s.carvex.ui.theme.AppColors

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material3.Button
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material3.TextButton
import androidx.compose.material3.AlertDialog
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.mutableStateOf
import androidx.compose.material.icons.filled.ChevronRight
import androidx.compose.material.icons.filled.ExpandMore
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.FilledTonalIconButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.ui.window.Dialog
import androidx.compose.foundation.layout.heightIn
import androidx.compose.material3.IconButton
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.DeleteOutline
import androidx.compose.material.icons.filled.Add
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.Box
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.filled.Star
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import io.github.iamr0s.carvex.BuildConfig
import io.github.iamr0s.carvex.sessioncore.Stage
import io.github.iamr0s.carvex.Permissions
import io.github.iamr0s.carvex.R
import io.github.iamr0s.carvex.ui.model.Device
import io.github.iamr0s.carvex.ui.model.DeviceViewModel
import io.github.iamr0s.carvex.ui.model.Link
import io.github.iamr0s.carvex.ui.model.UiState
import io.github.iamr0s.carvex.ui.tool.LocalAppInsets
import io.github.iamr0s.carvex.ui.tool.toPaddingValues

@Composable
fun DevicesPage(
    state: UiState,
    vm: DeviceViewModel,
    nav: Nav,
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    var permissionRevision by remember { mutableIntStateOf(0) }
    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) permissionRevision++
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }
    val missingPermissions = remember(permissionRevision) { Permissions.missing(context) }
    LaunchedEffect(missingPermissions.isEmpty()) {
        if (missingPermissions.isEmpty()) vm.refresh()
    }
    val permissionLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions(),
    ) { permissionRevision++ }

    val now = rememberNow()
    val connecting = state.link as? Link.Connecting
    val connectedId = (state.link as? Link.Connected)?.deviceId
    var devicesOpen by rememberSaveable { mutableStateOf(false) }
    val favoriteSlots by FavoriteDevices.slots.collectAsStateWithLifecycle()
    var pickingSlot by rememberSaveable { mutableIntStateOf(-1) }
    val hostPackage = HostEntries.host(context)
    val hostUnavailable = stringResource(R.string.host_entry_unavailable)
    val notNearbyMessage = stringResource(R.string.favorite_not_nearby)
    val visibleDevices = state.devices.filter { it.id != connectedId }
    val history by DeviceHistory.entries.collectAsStateWithLifecycle()
    val slotCandidates = (visibleDevices.map { FavoriteDevices.Slot(it.name, it.address) to true } +
        history.map { FavoriteDevices.Slot(it.name, it.address) to false })
        .distinctBy { it.first.address.uppercase() }

    val cs = MaterialTheme.colorScheme

    val safe = LocalAppInsets.current.content.toPaddingValues()
    val direction = LocalLayoutDirection.current
    LazyColumn(
        modifier.fillMaxSize(),
        contentPadding = PaddingValues(
            start = safe.calculateLeftPadding(direction),
            // 与设置/诊断两页对齐：ScreenTitle 自己已有 12dp 上边距，这里再叠加就会低一截。
            top = safe.calculateTopPadding(),
            end = safe.calculateRightPadding(direction),
            bottom = safe.calculateBottomPadding() + 16.dp,
        ),
    ) {
        item(key = "devices-title") {
            ScreenTitle(stringResource(R.string.nav_devices))
        }
        if (missingPermissions.isNotEmpty()) {
            item(key = "permission-card") {
                PermissionCard(
                    modifier = Modifier.animateItem(),
                    onRequest = { permissionLauncher.launch(Permissions.requested()) },
                )
            }
        }
        item(key = "status-card") {
            StatusCard(
                state,
                onClick = nav.openManage,
                onDisconnect = vm::disconnect,
                modifier = Modifier.animateItem(),
            )
        }
        item(key = "device-limit") {
            Text(
                stringResource(R.string.one_device_limit),
                style = MaterialTheme.typography.bodySmall,
                color = cs.onSurfaceVariant,
                modifier = Modifier.animateItem().padding(horizontal = 20.dp, vertical = 6.dp),
            )
        }
        if (hostPackage != null) {
            item(key = "host-entries") {
                Row(
                    Modifier.animateItem().fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp),
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    FilledTonalButton(
                        onClick = {
                            val intent = HostEntries.settings(context, hostPackage)
                            if (intent == null) vm.say(hostUnavailable)
                            else runCatching { context.startActivity(intent) }.onFailure { vm.say(hostUnavailable) }
                        },
                        modifier = Modifier.weight(1f),
                    ) { Text(stringResource(R.string.host_settings)) }
                }
            }
        }
        if (BuildConfig.FLAVOR == "xiaomi") {
            item(key = "projection-remote") {
                RemoteEntry(enabled = state.progress.remoteSession != null, onClick = nav.openRemote)
            }
            }
        item(key = "favorites") {
            Column(
                Modifier.animateItem().fillMaxWidth().padding(start = 16.dp, end = 16.dp, top = 18.dp, bottom = 6.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                Text(
                    stringResource(R.string.favorite_devices),
                    style = MaterialTheme.typography.labelLarge,
                    color = cs.onSurfaceVariant,
                )
                repeat(FavoriteDevices.COUNT) { index ->
                    FavoriteSlotRow(
                        slot = favoriteSlots.getOrNull(index),
                        onOpen = {
                            if (favoriteSlots.getOrNull(index) == null) {
                                pickingSlot = index
                            } else {
                                val address = favoriteSlots[index]?.address
                                val device = state.devices.firstOrNull { it.address.equals(address, true) }
                                if (device != null) nav.askMethod(device.id, false)
                                else {
                                    vm.say(notNearbyMessage)
                                    vm.refresh()
                                }
                            }
                        },
                        onClear = { FavoriteDevices.put(index, null) },
                    )
                }
            }
        }
        item(key = "device-list-button") {
            FilledTonalButton(
                onClick = { devicesOpen = true },
                modifier = Modifier.animateItem().fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp),
            ) {
                Text(stringResource(R.string.device_list_all))
                if (visibleDevices.isNotEmpty()) {
                    Text("  " + visibleDevices.size + "", style = MaterialTheme.typography.labelMedium)
                }
            }
        }
    }
    if (devicesOpen) {
        Dialog(onDismissRequest = { devicesOpen = false }) {
            Surface(
                modifier = Modifier.fillMaxWidth(0.95f).heightIn(max = 560.dp),
                shape = MaterialTheme.shapes.extraLarge,
                color = cs.surfaceContainerHigh,
                tonalElevation = 6.dp,
            ) {
                Column {
                    Row(
                        Modifier.fillMaxWidth().padding(start = 20.dp, end = 8.dp, top = 16.dp, bottom = 8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Column(Modifier.weight(1f)) {
                            Text(stringResource(R.string.device_list), style = MaterialTheme.typography.titleMedium)
                            Text(
                                stringResource(
                                    R.string.devices_last_scan,
                                    agoText(state.lastScan, now),
                                    state.settings.deviceName,
                                ),
                                style = MaterialTheme.typography.bodySmall,
                                color = cs.onSurfaceVariant,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                        IconButton(onClick = vm::refresh, enabled = !state.scanning) {
                            Icon(Icons.Default.Refresh, stringResource(R.string.refresh_devices))
                        }
                    }
                    HorizontalDivider(color = cs.outlineVariant.copy(alpha = 0.6f))
                    if (visibleDevices.isEmpty()) {
                        Text(
                            stringResource(
                                when {
                                    missingPermissions.isNotEmpty() -> R.string.devices_missing_permission_body
                                    state.scanning -> R.string.devices_scanning_body
                                    else -> R.string.devices_empty_body
                                },
                            ),
                            modifier = Modifier.padding(20.dp),
                            style = MaterialTheme.typography.bodyMedium,
                            color = cs.onSurfaceVariant,
                        )
                    } else {
                        LazyColumn(Modifier.weight(1f, fill = false)) {
                            items(visibleDevices, key = { "dlg-${it.id}" }) { device ->
                                CompactDeviceRow(
                                    device = device,
                                    busy = connecting != null,
                                    progress = state.progress.detail.takeIf { connecting?.deviceId == device.id },
                                    onConnect = {
                                        devicesOpen = false
                                        nav.askMethod(device.id, false)
                                    },
                                )
                            }
                        }
                    }
                    Row(
                        Modifier.fillMaxWidth().padding(8.dp),
                        horizontalArrangement = Arrangement.End,
                    ) {
                        TextButton(onClick = { devicesOpen = false }) {
                            Text(stringResource(R.string.action_cancel))
                        }
                    }
                }
            }
        }
    }
    if (pickingSlot >= 0) {
        Dialog(onDismissRequest = { pickingSlot = -1 }) {
            Surface(
                modifier = Modifier.fillMaxWidth(0.92f).heightIn(max = 520.dp),
                shape = MaterialTheme.shapes.extraLarge,
                color = cs.surfaceContainerHigh,
                tonalElevation = 6.dp,
            ) {
                Column {
                    Text(
                        stringResource(R.string.favorite_pick),
                        style = MaterialTheme.typography.titleMedium,
                        modifier = Modifier.padding(start = 20.dp, end = 20.dp, top = 18.dp, bottom = 8.dp),
                    )
                    HorizontalDivider(color = cs.outlineVariant.copy(alpha = 0.6f))
                    if (slotCandidates.isEmpty()) {
                        Text(
                            stringResource(R.string.devices_empty_body),
                            modifier = Modifier.padding(20.dp),
                            style = MaterialTheme.typography.bodyMedium,
                            color = cs.onSurfaceVariant,
                        )
                    } else {
                        LazyColumn(Modifier.weight(1f, fill = false)) {
                            items(slotCandidates, key = { "pick-${it.first.address}" }) { candidate ->
                                val slot = candidate.first
                                CompactSlotRow(slot, candidate.second) {
                                    FavoriteDevices.put(pickingSlot, slot)
                                    pickingSlot = -1
                                }
                            }
                        }
                    }
                    Row(
                        Modifier.fillMaxWidth().padding(8.dp),
                        horizontalArrangement = Arrangement.End,
                    ) {
                        TextButton(onClick = { pickingSlot = -1 }) {
                            Text(stringResource(R.string.action_cancel))
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun PermissionCard(
    modifier: Modifier = Modifier,
    onRequest: () -> Unit,
) {
    val cs = MaterialTheme.colorScheme
    Surface(
        modifier = modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp),
        shape = MaterialTheme.shapes.large,
        color = cs.tertiaryContainer,
        contentColor = cs.onTertiaryContainer,
        border = BorderStroke(1.dp, cs.outlineVariant),
    ) {
        Column(Modifier.padding(16.dp)) {
            Text(stringResource(R.string.permissions_needed), style = MaterialTheme.typography.titleMedium)
            Text(
                stringResource(R.string.permissions_body),
                style = MaterialTheme.typography.bodyMedium,
                modifier = Modifier.padding(top = 4.dp, bottom = 12.dp),
            )
            Button(onClick = onRequest) { Text(stringResource(R.string.grant_permissions)) }
        }
    }
}

@Composable
private fun DevicePlaceholder(
    title: String,
    body: String,
    modifier: Modifier = Modifier,
) {
    Surface(
        modifier = modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp),
        shape = MaterialTheme.shapes.large,
        color = MaterialTheme.colorScheme.surfaceContainerLow,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
    ) {
        Column(Modifier.padding(horizontal = 16.dp, vertical = 18.dp)) {
            Text(title, style = MaterialTheme.typography.titleMedium)
            Text(
                body,
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(top = 4.dp),
            )
        }
    }
}

/**
 * Connection state for the Devices page. The detail page reuses this card without the action.
 */
@Composable
fun StatusCard(
    state: UiState,
    onClick: (() -> Unit)?,
    onDisconnect: (() -> Unit)?,
    modifier: Modifier = Modifier,
) {
    val cs = MaterialTheme.colorScheme
    val x = AppColors.extra
    val link = state.link
    val connected = link is Link.Connected

    val (container, content) = when (link) {
        is Link.Connected -> x.okContainer to x.ok
        is Link.Connecting -> cs.secondaryContainer to cs.onSecondaryContainer
        Link.Idle -> cs.surfaceContainerLow to cs.onSurfaceVariant
    }
    val bg by animateColorAsState(container, tween(350), label = "statusBg")
    val fg by animateColorAsState(content, tween(350), label = "statusFg")

    val pop = remember { Animatable(1f) }
    LaunchedEffect(connected) {
        if (connected) {
            pop.snapTo(0.96f)
            pop.animateTo(1f, spring(dampingRatio = 0.45f, stiffness = 300f))
        }
    }

    val device = when (link) {
        is Link.Connected -> state.device(link.deviceId)
        is Link.Connecting -> state.device(link.deviceId)
        Link.Idle -> null
    }

    Surface(
        onClick = { onClick?.invoke() },
        enabled = connected && onClick != null,
        color = bg,
        contentColor = fg,
        shape = MaterialTheme.shapes.large,
        border = if (link is Link.Idle) BorderStroke(1.dp, cs.outlineVariant) else null,
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 4.dp)
            .graphicsLayer { scaleX = pop.value; scaleY = pop.value },
    ) {
        Column {
            Row(Modifier.padding(16.dp), verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    val progress = state.progress
                    val status = if (progress.stage.connected) {
                        stringResource(R.string.status_connected_progress, progress.stage.title)
                    } else progress.stage.title
                    val big = device?.name ?: stringResource(R.string.status_no_device)
                    Text(
                        stringResource(R.string.status_version_progress, BuildConfig.VERSION_NAME, status),
                        style = MaterialTheme.typography.labelLarge,
                    )
                    Text(
                        big,
                        style = MaterialTheme.typography.titleLarge,
                        color = if (link is Link.Idle) cs.onSurface else fg,
                    )
                    Text(state.progress.detail, style = MaterialTheme.typography.bodyMedium)
                }
                if ((link is Link.Connected || link is Link.Connecting) && onDisconnect != null) {
                    OutlinedButton(
                        onClick = onDisconnect,
                        border = BorderStroke(1.5.dp, cs.error),
                        colors = ButtonDefaults.outlinedButtonColors(contentColor = cs.error),
                    ) {
                        Text(
                            stringResource(
                                if (link is Link.Connecting) R.string.action_stop
                                else R.string.action_disconnect,
                            ),
                        )
                    }
                }
            }
            if (state.progress.stage !in setOf(Stage.IDLE, Stage.FAILED, Stage.STREAMING)) {
                LinearProgressIndicator(
                    modifier = Modifier.fillMaxWidth().height(3.dp),
                    color = fg,
                    trackColor = Color.Transparent,
                )
            }
        }
    }
}

@Composable
private fun RefreshButton(scanning: Boolean, onClick: () -> Unit) {
    val angle = remember { Animatable(0f) }
    LaunchedEffect(scanning) {
        if (scanning) {
            angle.snapTo(0f)
            angle.animateTo(360f, tween(900, easing = CubicBezierEasing(0.45f, 0f, 0.25f, 1f)))
        }
    }
    FilledTonalIconButton(onClick = onClick, enabled = !scanning) {
        Icon(Icons.Default.Refresh, contentDescription = stringResource(R.string.refresh_devices), modifier = Modifier.rotate(angle.value))
    }
}

@Composable
private fun DeviceRow(
    device: Device,
    busy: Boolean,
    progress: String?,
    onConnect: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val cs = MaterialTheme.colorScheme
    Surface(
        onClick = onConnect,
        enabled = !busy,
        modifier = modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp),
        shape = MaterialTheme.shapes.large,
        color = cs.surfaceContainerLow,
        border = BorderStroke(1.dp, cs.outlineVariant),
    ) {
        Row(
            Modifier.padding(start = 16.dp, end = 12.dp, top = 10.dp, bottom = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(Modifier.weight(1f)) {
                Text(device.name, style = MaterialTheme.typography.bodyLarge)
                Text(
                    progress ?: stringResource(device.signal.labelRes),
                    style = MaterialTheme.typography.bodySmall,
                    color = cs.onSurfaceVariant,
                )
            }
        }
    }
}

/** 常用设备的一行：空行提示"添加"，已填行右侧有删除键。 */
@Composable
private fun FavoriteSlotRow(
    slot: FavoriteDevices.Slot?,
    onOpen: () -> Unit,
    onClear: () -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    Surface(
        onClick = onOpen,
        modifier = Modifier.fillMaxWidth(),
        shape = MaterialTheme.shapes.medium,
        color = if (slot == null) colors.surfaceContainerLowest else colors.surfaceContainerHigh,
        border = BorderStroke(1.dp, colors.outlineVariant),
        contentColor = colors.onSurface,
    ) {
        Row(
            Modifier.fillMaxWidth().padding(start = 14.dp, end = 4.dp, top = 10.dp, bottom = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            if (slot == null) {
                Icon(Icons.Default.Add, null, tint = colors.onSurfaceVariant)
            } else {
                Icon(Icons.Default.Star, null, tint = colors.primary, modifier = Modifier.size(18.dp))
            }
            Column(Modifier.weight(1f)) {
                Text(
                    slot?.name?.ifBlank { slot.address } ?: stringResource(R.string.favorite_slot_empty),
                    style = MaterialTheme.typography.bodyLarge,
                    color = if (slot == null) colors.onSurfaceVariant else colors.onSurface,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                if (slot != null) {
                    Text(
                        slot.address,
                        style = MaterialTheme.typography.labelSmall,
                        color = colors.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
            if (slot != null) {
                IconButton(onClick = onClear) {
                    Icon(Icons.Default.DeleteOutline, stringResource(R.string.action_delete), tint = colors.onSurfaceVariant, modifier = Modifier.size(20.dp))
                }
            }
        }
    }
}

/** 选择设备时的一行：附近/不在附近都列出来。 */
@Composable
private fun CompactSlotRow(
    slot: FavoriteDevices.Slot,
    nearby: Boolean,
    onPick: () -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    Surface(onClick = onPick, color = Color.Transparent) {
        Row(
            Modifier.fillMaxWidth().padding(start = 20.dp, end = 16.dp, top = 10.dp, bottom = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Column(Modifier.weight(1f)) {
                Text(slot.name.ifBlank { slot.address }, style = MaterialTheme.typography.bodyLarge, maxLines = 1, overflow = TextOverflow.Ellipsis)
                Text(slot.address, style = MaterialTheme.typography.labelSmall, color = colors.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
            if (!nearby) {
                Text(
                    stringResource(R.string.favorite_not_nearby_badge),
                    style = MaterialTheme.typography.labelSmall,
                    color = colors.onSurfaceVariant,
                )
            }
            Icon(Icons.AutoMirrored.Filled.KeyboardArrowRight, null, tint = colors.onSurfaceVariant)
        }
    }
}

/** 设备弹窗里的紧凑行：名称 + 地址/进度 + 箭头。 */
@Composable
private fun CompactDeviceRow(
    device: Device,
    busy: Boolean,
    progress: String?,
    onConnect: () -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    Surface(onClick = onConnect, enabled = !busy, color = Color.Transparent) {
        Row(
            Modifier.fillMaxWidth().padding(start = 20.dp, end = 16.dp, top = 10.dp, bottom = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Column(Modifier.weight(1f)) {
                Text(
                    device.name,
                    style = MaterialTheme.typography.bodyLarge,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(
                    progress ?: device.address,
                    style = MaterialTheme.typography.labelSmall,
                    color = colors.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            Icon(Icons.AutoMirrored.Filled.KeyboardArrowRight, null, tint = colors.onSurfaceVariant)
        }
    }
}
