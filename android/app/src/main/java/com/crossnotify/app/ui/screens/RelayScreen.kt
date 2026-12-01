package com.crossnotify.app.ui.screens

import android.content.Intent
import android.provider.Settings
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.NotificationsActive
import androidx.compose.material.icons.filled.QrCode2
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FloatingActionButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.crossnotify.app.data.api.ConnectionTestResult
import com.crossnotify.app.data.api.SubscriberDeviceDto
import com.crossnotify.app.data.db.RelayChannelEntity
import com.crossnotify.app.ui.MainViewModel
import com.crossnotify.app.ui.components.PermissionsHealthSection
import com.crossnotify.app.ui.components.queryPermissionHealth
import com.crossnotify.app.ui.theme.parseHexColor
import com.crossnotify.app.util.AppIcon
import java.text.DateFormat
import java.util.Date

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun RelayScreen(
    viewModel: MainViewModel,
    onScanRelayQr: () -> Unit,
    onShareSubscriberQrWithBiometric: (RelayChannelEntity, SubscriberDeviceDto?) -> Unit
) {
    val channels by viewModel.relayChannels.collectAsState()
    val servers by viewModel.servers.collectAsState()
    val outboxItems by viewModel.outboxItems.collectAsState()
    val channelInfoMap by viewModel.channelInfoMap.collectAsState()
    val installedApps by viewModel.installedApps.collectAsState()

    var selectedChannelId by remember { mutableStateOf<String?>(null) }
    val selectedChannel = channels.firstOrNull { it.channelId == selectedChannelId }

    if (selectedChannel != null) {
        val server = servers.firstOrNull { it.id == selectedChannel.serverId }
        val filterPackages by viewModel.observeFilterPackages(selectedChannel.channelId)
            .collectAsState(initial = emptyList())
        val liveInfo = channelInfoMap[selectedChannel.channelId]

        LaunchedEffect(selectedChannel.channelId) {
            viewModel.refreshRelayChannelInfo(selectedChannel.channelId)
        }

        RelayChannelDetailContent(
            channel = selectedChannel,
            serverName = server?.name ?: "Server",
            serverUrl = server?.url ?: "",
            subscriberCount = liveInfo?.subscriberCount,
            subscribers = liveInfo?.subscribers ?: emptyList(),
            filterPackages = filterPackages.toSet(),
            installedApps = installedApps,
            onBack = { selectedChannelId = null },
            onRefreshInfo = { viewModel.refreshRelayChannelInfo(selectedChannel.channelId) },
            onTestConnection = { onResult ->
                viewModel.testRelayConnection(selectedChannel.channelId, onResult)
            },
            onShareQr = { onShareSubscriberQrWithBiometric(selectedChannel, null) },
            onReplaceSubscriberQr = { sub ->
                onShareSubscriberQrWithBiometric(selectedChannel, sub)
            },
            onToggleSubscriberActions = { subscriberId, allow ->
                viewModel.updateRelaySubscriberAllowActions(
                    channelId = selectedChannel.channelId,
                    subscriberId = subscriberId,
                    allowActions = allow
                ) {
                    viewModel.refreshRelayChannelInfo(selectedChannel.channelId)
                }
            },
            onToggleSendAppName = { viewModel.setRelaySendAppName(selectedChannel.channelId, it) },
            onChangeFilterMode = { viewModel.setRelayFilterMode(selectedChannel.channelId, it) },
            onTogglePackageFilter = { pkg, checked ->
                viewModel.toggleRelayAppFilter(selectedChannel.channelId, pkg, checked)
            },
            onRemoveChannel = {
                viewModel.removeRelayChannel(selectedChannel.channelId) {
                    selectedChannelId = null
                }
            }
        )
        return
    }

    val serverById = remember(servers) { servers.associateBy { it.id } }
    val context = LocalContext.current
    var healthState by remember { mutableStateOf(queryPermissionHealth(context)) }

    val lifecycleOwner = LocalLifecycleOwner.current
    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                healthState = queryPermissionHealth(context)
                viewModel.syncRelayChannels()
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    var showMissingListenerDialog by remember { mutableStateOf(false) }

    val handleScanRelayQr = {
        val currentHealth = queryPermissionHealth(context)
        healthState = currentHealth
        if (!currentHealth.notificationListenerGranted) {
            showMissingListenerDialog = true
        } else {
            onScanRelayQr()
        }
    }

    Scaffold(
        contentWindowInsets = WindowInsets(0, 0, 0, 0),
        topBar = {
            TopAppBar(
                expandedHeight = 56.dp,
                windowInsets = WindowInsets(0, 0, 0, 0),
                title = {
                    Column {
                        Text("Relay Channels", fontWeight = FontWeight.Bold)
                        Text(
                            text = "Encrypt & forward notifications from this phone",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                },
                actions = {
                    IconButton(onClick = { viewModel.syncRelayChannels() }) {
                        Icon(Icons.Default.Refresh, contentDescription = "Refresh Channels")
                    }
                }
            )
        },
        floatingActionButton = {
            FloatingActionButton(onClick = handleScanRelayQr) {
                Row(
                    modifier = Modifier.padding(horizontal = 16.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Icon(Icons.Default.Add, contentDescription = null)
                    Spacer(modifier = Modifier.width(8.dp))
                    Text("Add Relay Channel")
                }
            }
        }
    ) { padding ->
        LazyColumn(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding),
            contentPadding = PaddingValues(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            if (channels.isEmpty() && !healthState.allGranted) {
                item {
                    PermissionsHealthSection(hasRelayChannels = false)
                }
            }

            if (channels.isEmpty()) {
                item {
                    Card(
                        modifier = Modifier.fillMaxWidth(),
                        colors = CardDefaults.cardColors(
                            containerColor = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.5f)
                        )
                    ) {
                        Column(
                            modifier = Modifier.padding(24.dp),
                            horizontalAlignment = Alignment.CenterHorizontally
                        ) {
                            Icon(
                                imageVector = Icons.Default.QrCode2,
                                contentDescription = null,
                                modifier = Modifier.size(48.dp),
                                tint = MaterialTheme.colorScheme.primary
                            )
                            Spacer(modifier = Modifier.height(12.dp))
                            Text(
                                text = "No Relay Channels Configured",
                                style = MaterialTheme.typography.titleMedium,
                                fontWeight = FontWeight.SemiBold
                            )
                            Spacer(modifier = Modifier.height(6.dp))
                            Text(
                                text = "Open your CrossNotify Server Dashboard, click 'Add relay phone', and scan the cn-relay QR code here.",
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                            Spacer(modifier = Modifier.height(16.dp))
                            Button(onClick = handleScanRelayQr) {
                                Icon(Icons.Default.Add, contentDescription = null)
                                Spacer(modifier = Modifier.width(8.dp))
                                Text("Scan Dashboard QR (cn-relay)")
                            }
                        }
                    }
                }
            } else {
                items(channels, key = { it.channelId }) { channel ->
                    val server = serverById[channel.serverId]
                    val queuedCount = outboxItems.count { it.channelId == channel.channelId }
                    val todayCount = viewModel.getTodayRelayCount(channel.channelId)

                    Card(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable { selectedChannelId = channel.channelId }
                    ) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(16.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Box(
                                modifier = Modifier
                                    .size(16.dp)
                                    .clip(CircleShape)
                                    .background(parseHexColor(channel.color))
                            )
                            Spacer(modifier = Modifier.width(12.dp))
                            Column(modifier = Modifier.weight(1f)) {
                                Row(verticalAlignment = Alignment.CenterVertically) {
                                    Text(
                                        text = channel.name,
                                        style = MaterialTheme.typography.titleMedium,
                                        fontWeight = FontWeight.SemiBold
                                    )
                                    Spacer(modifier = Modifier.width(8.dp))
                                    Surface(
                                        color = if (channel.active) {
                                            MaterialTheme.colorScheme.primaryContainer
                                        } else {
                                            MaterialTheme.colorScheme.errorContainer
                                        },
                                        shape = MaterialTheme.shapes.small
                                    ) {
                                        Text(
                                            text = if (channel.active) "ACTIVE" else "REVOKED",
                                            style = MaterialTheme.typography.labelSmall,
                                            modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp)
                                        )
                                    }
                                }
                                Text(
                                    text = "${server?.name ?: "Server"} • ${server?.url ?: ""}",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                                Text(
                                    text = "Today relayed: $todayCount" +
                                        if (queuedCount > 0) " • Outbox queued: $queuedCount" else "",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.primary
                                )
                            }
                            IconButton(onClick = { onShareSubscriberQrWithBiometric(channel, null) }) {
                                Icon(
                                    imageVector = Icons.Default.QrCode2,
                                    contentDescription = "Share with subscriber"
                                )
                            }
                        }
                    }
                }
            }
        }
    }

    if (showMissingListenerDialog) {
        AlertDialog(
            onDismissRequest = { showMissingListenerDialog = false },
            icon = {
                Icon(
                    imageVector = Icons.Default.NotificationsActive,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.primary
                )
            },
            title = {
                Text(
                    text = "Notification Access Required",
                    fontWeight = FontWeight.Bold
                )
            },
            text = {
                Text(
                    text = "CrossNotify requires Notification Access so it can intercept and relay incoming notifications from this device. Please grant Notification Access in Android Settings before adding a relay channel."
                )
            },
            confirmButton = {
                Button(
                    onClick = {
                        showMissingListenerDialog = false
                        context.startActivity(Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS).apply {
                            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                        })
                    }
                ) {
                    Text("Grant in Settings")
                }
            },
            dismissButton = {
                TextButton(onClick = { showMissingListenerDialog = false }) {
                    Text("Cancel")
                }
            }
        )
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun RelayChannelDetailContent(
    channel: RelayChannelEntity,
    serverName: String,
    serverUrl: String,
    subscriberCount: Int?,
    subscribers: List<SubscriberDeviceDto>,
    filterPackages: Set<String>,
    installedApps: List<com.crossnotify.app.ui.InstalledAppInfo>,
    onBack: () -> Unit,
    onRefreshInfo: () -> Unit,
    onTestConnection: ((ConnectionTestResult) -> Unit) -> Unit,
    onShareQr: () -> Unit,
    onReplaceSubscriberQr: (SubscriberDeviceDto) -> Unit,
    onToggleSubscriberActions: (subscriberId: String, allowActions: Boolean) -> Unit,
    onToggleSendAppName: (Boolean) -> Unit,
    onChangeFilterMode: (String) -> Unit,
    onTogglePackageFilter: (String, Boolean) -> Unit,
    onRemoveChannel: () -> Unit
) {
    var searchQuery by remember { mutableStateOf("") }
    var showRemoveConfirm by remember { mutableStateOf(false) }
    var isTestingConnection by remember { mutableStateOf(false) }
    var connectionTestResult by remember { mutableStateOf<ConnectionTestResult?>(null) }

    val filteredApps = remember(installedApps, searchQuery, filterPackages) {
        val q = searchQuery.trim().lowercase()
        installedApps.filter {
            q.isEmpty() || it.label.lowercase().contains(q) || it.packageName.lowercase().contains(q)
        }
    }

    Scaffold(
        contentWindowInsets = WindowInsets(0, 0, 0, 0),
        topBar = {
            TopAppBar(
                expandedHeight = 56.dp,
                windowInsets = WindowInsets(0, 0, 0, 0),
                title = { Text(channel.name, fontWeight = FontWeight.Bold) },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Back")
                    }
                },
                actions = {
                    IconButton(onClick = onRefreshInfo) {
                        Icon(Icons.Default.Refresh, contentDescription = "Refresh channel info")
                    }
                }
            )
        }
    ) { padding ->
        LazyColumn(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding),
            contentPadding = PaddingValues(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            item {
                Card(modifier = Modifier.fillMaxWidth()) {
                    Column(modifier = Modifier.padding(16.dp)) {
                        Text(
                            text = "$serverName ($serverUrl)",
                            style = MaterialTheme.typography.bodyMedium,
                            fontWeight = FontWeight.Medium
                        )
                        Spacer(modifier = Modifier.height(4.dp))
                        Text(
                            text = "Active Subscribers: ${subscriberCount?.toString() ?: "…"} • E2E Key ID: ${channel.kid}",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                        Spacer(modifier = Modifier.height(12.dp))
                        Button(
                            onClick = onShareQr,
                            enabled = channel.active,
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Icon(Icons.Default.QrCode2, contentDescription = null)
                            Spacer(modifier = Modifier.width(8.dp))
                            Text("Share with Subscriber (Biometric + QR)")
                        }
                    }
                }
            }

            item {
                Card(modifier = Modifier.fillMaxWidth()) {
                    Column(modifier = Modifier.padding(16.dp)) {
                        Text(
                            text = "Server Connection",
                            style = MaterialTheme.typography.titleSmall,
                            fontWeight = FontWeight.SemiBold
                        )
                        Spacer(modifier = Modifier.height(4.dp))
                        Text(
                            text = "Verify relay authentication, TLS handshake, and network reachability with $serverName.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                        Spacer(modifier = Modifier.height(10.dp))
                        Button(
                            onClick = {
                                isTestingConnection = true
                                connectionTestResult = null
                                onTestConnection { result ->
                                    isTestingConnection = false
                                    connectionTestResult = result
                                }
                            },
                            enabled = !isTestingConnection
                        ) {
                            if (isTestingConnection) {
                                CircularProgressIndicator(
                                    modifier = Modifier.size(16.dp),
                                    strokeWidth = 2.dp,
                                    color = MaterialTheme.colorScheme.onPrimary
                                )
                                Spacer(modifier = Modifier.width(8.dp))
                                Text("Testing...")
                            } else {
                                Icon(Icons.Default.Refresh, contentDescription = null)
                                Spacer(modifier = Modifier.width(8.dp))
                                Text("Test Connection")
                            }
                        }
                        if (connectionTestResult != null) {
                            Spacer(modifier = Modifier.height(8.dp))
                            val result = connectionTestResult!!
                            Text(
                                text = result.message,
                                style = MaterialTheme.typography.bodySmall,
                                fontWeight = FontWeight.Medium,
                                color = if (result.isSuccess) {
                                    MaterialTheme.colorScheme.primary
                                } else {
                                    MaterialTheme.colorScheme.error
                                }
                            )
                        }
                    }
                }
            }

            item {
                Card(modifier = Modifier.fillMaxWidth()) {
                    Column(modifier = Modifier.padding(16.dp)) {
                        val activeSubscribers = remember(subscribers) {
                            subscribers.filter { it.status == "active" }
                        }
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text(
                                text = "Paired Subscribers (${activeSubscribers.size})",
                                style = MaterialTheme.typography.titleSmall,
                                fontWeight = FontWeight.SemiBold
                            )
                            IconButton(
                                onClick = onRefreshInfo,
                                modifier = Modifier.size(24.dp)
                            ) {
                                Icon(
                                    imageVector = Icons.Default.Refresh,
                                    contentDescription = "Refresh subscribers",
                                    modifier = Modifier.size(16.dp)
                                )
                            }
                        }
                        Spacer(modifier = Modifier.height(4.dp))

                        if (activeSubscribers.isEmpty()) {
                            Text(
                                text = "No subscriber phones paired with this channel yet.",
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                            Spacer(modifier = Modifier.height(2.dp))
                            Text(
                                text = "Tap 'Share with Subscriber' above to pair a phone.",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.8f)
                            )
                        } else {
                            Column(
                                verticalArrangement = Arrangement.spacedBy(10.dp),
                                modifier = Modifier.padding(top = 8.dp)
                            ) {
                                activeSubscribers.forEachIndexed { index, sub ->
                                    if (index > 0) {
                                        HorizontalDivider(modifier = Modifier.padding(vertical = 4.dp))
                                    }
                                    Column {
                                        Row(
                                            modifier = Modifier.fillMaxWidth(),
                                            horizontalArrangement = Arrangement.SpaceBetween,
                                            verticalAlignment = Alignment.CenterVertically
                                        ) {
                                            Column(modifier = Modifier.weight(1f)) {
                                                Text(
                                                    text = sub.deviceName ?: "Android Device",
                                                    style = MaterialTheme.typography.bodyMedium,
                                                    fontWeight = FontWeight.SemiBold
                                                )
                                                if (!sub.deviceModel.isNullOrBlank() || !sub.appVersion.isNullOrBlank()) {
                                                    val metaParts = listOfNotNull(
                                                        sub.deviceModel?.takeIf { it.isNotBlank() },
                                                        sub.appVersion?.takeIf { it.isNotBlank() }?.let { "v$it" }
                                                    )
                                                    Text(
                                                        text = metaParts.joinToString(" • "),
                                                        style = MaterialTheme.typography.bodySmall,
                                                        color = MaterialTheme.colorScheme.onSurfaceVariant
                                                    )
                                                }
                                            }
                                            Surface(
                                                color = if (sub.deliveryMode == "immediate_preview") {
                                                    MaterialTheme.colorScheme.secondaryContainer
                                                } else {
                                                    MaterialTheme.colorScheme.surfaceVariant
                                                },
                                                shape = MaterialTheme.shapes.small
                                            ) {
                                                Text(
                                                    text = if (sub.deliveryMode == "immediate_preview") "IMMEDIATE" else "BATTERY SAVER",
                                                    style = MaterialTheme.typography.labelSmall,
                                                    modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp)
                                                )
                                            }
                                        }
                                        Spacer(modifier = Modifier.height(4.dp))
                                        Row(
                                            modifier = Modifier.fillMaxWidth(),
                                            horizontalArrangement = Arrangement.SpaceBetween
                                        ) {
                                            val createdStr = sub.createdAt?.takeIf { it > 0 }?.let { formatRelayDate(it) }
                                            if (createdStr != null) {
                                                Text(
                                                    text = "Paired: $createdStr",
                                                    style = MaterialTheme.typography.labelSmall,
                                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                                )
                                            }
                                            val seenStr = sub.lastSeenAt?.takeIf { it > 0 }?.let { formatRelayDate(it) } ?: "Never"
                                            Text(
                                                text = "Last seen: $seenStr",
                                                style = MaterialTheme.typography.labelSmall,
                                                color = MaterialTheme.colorScheme.onSurfaceVariant
                                            )
                                        }
                                        Spacer(modifier = Modifier.height(6.dp))
                                        Row(
                                            modifier = Modifier.fillMaxWidth(),
                                            horizontalArrangement = Arrangement.SpaceBetween,
                                            verticalAlignment = Alignment.CenterVertically
                                        ) {
                                            Text(
                                                text = "Allow notification actions",
                                                style = MaterialTheme.typography.bodySmall,
                                                color = MaterialTheme.colorScheme.onSurfaceVariant
                                            )
                                            Switch(
                                                checked = sub.allowActions,
                                                onCheckedChange = { allow ->
                                                    onToggleSubscriberActions(sub.subscriberId, allow)
                                                }
                                            )
                                        }
                                        Spacer(modifier = Modifier.height(6.dp))
                                        OutlinedButton(
                                            onClick = { onReplaceSubscriberQr(sub) },
                                            modifier = Modifier.fillMaxWidth()
                                        ) {
                                            Icon(
                                                imageVector = Icons.Default.QrCode2,
                                                contentDescription = null,
                                                modifier = Modifier.size(16.dp)
                                            )
                                            Spacer(modifier = Modifier.width(6.dp))
                                            Text("Replace / Re-pair Device")
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
            }

            item {
                Card(modifier = Modifier.fillMaxWidth()) {
                    Column(modifier = Modifier.padding(16.dp)) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = "Show app name in battery-saver notifications",
                                    style = MaterialTheme.typography.bodyMedium,
                                    fontWeight = FontWeight.Medium
                                )
                                Text(
                                    text = "Sends the source app name (e.g. 'WhatsApp') so battery-saver notifications show '${channel.name} • WhatsApp'.",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                            Switch(
                                checked = channel.sendAppName,
                                onCheckedChange = onToggleSendAppName
                            )
                        }
                    }
                }
            }

            item {
                Card(modifier = Modifier.fillMaxWidth()) {
                    Column(modifier = Modifier.padding(16.dp)) {
                        Text(
                            text = "App Filter Mode",
                            style = MaterialTheme.typography.titleSmall,
                            fontWeight = FontWeight.SemiBold
                        )
                        Spacer(modifier = Modifier.height(8.dp))
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(IntrinsicSize.Max),
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            FilterChip(
                                selected = channel.filterMode == "deny_list",
                                onClick = { onChangeFilterMode("deny_list") },
                                modifier = Modifier
                                    .weight(1f)
                                    .fillMaxHeight(),
                                label = {
                                    Text(
                                        text = "Deny-List\n(Block Checked)",
                                        textAlign = TextAlign.Center,
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .padding(vertical = 4.dp)
                                    )
                                }
                            )
                            FilterChip(
                                selected = channel.filterMode == "allow_list",
                                onClick = { onChangeFilterMode("allow_list") },
                                modifier = Modifier
                                    .weight(1f)
                                    .fillMaxHeight(),
                                label = {
                                    Text(
                                        text = "Allow-List\n(Only Checked)",
                                        textAlign = TextAlign.Center,
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .padding(vertical = 4.dp)
                                    )
                                }
                            )
                        }
                        Spacer(modifier = Modifier.height(8.dp))
                        OutlinedTextField(
                            value = searchQuery,
                            onValueChange = { searchQuery = it },
                            label = { Text("Search installed apps or package name") },
                            leadingIcon = { Icon(Icons.Default.Search, contentDescription = null) },
                            modifier = Modifier.fillMaxWidth(),
                            singleLine = true
                        )
                    }
                }
            }

            items(filteredApps, key = { it.packageName }) { app ->
                val isSelected = app.packageName in filterPackages
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clickable { onTogglePackageFilter(app.packageName, !isSelected) }
                        .padding(vertical = 6.dp, horizontal = 4.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Checkbox(
                        checked = isSelected,
                        onCheckedChange = { checked -> onTogglePackageFilter(app.packageName, checked) }
                    )
                    Spacer(modifier = Modifier.width(8.dp))
                    AppIcon(
                        packageName = app.packageName,
                        modifier = Modifier.size(36.dp)
                    )
                    Spacer(modifier = Modifier.width(12.dp))
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = app.label,
                            style = MaterialTheme.typography.bodyMedium,
                            fontWeight = FontWeight.Medium
                        )
                        Text(
                            text = app.packageName,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
                HorizontalDivider()
            }

            item {
                Spacer(modifier = Modifier.height(12.dp))
                OutlinedButton(
                    onClick = { showRemoveConfirm = true },
                    colors = ButtonDefaults.outlinedButtonColors(
                        contentColor = MaterialTheme.colorScheme.error
                    ),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Icon(Icons.Default.Delete, contentDescription = null)
                    Spacer(modifier = Modifier.width(8.dp))
                    Text("Remove & Revoke Relay Channel")
                }
            }
        }
    }

    if (showRemoveConfirm) {
        AlertDialog(
            onDismissRequest = { showRemoveConfirm = false },
            title = { Text("Remove Relay Channel?") },
            text = {
                Text("This will revoke '${channel.name}' on the server, notify all subscribers, and delete the local E2E encryption key.")
            },
            confirmButton = {
                Button(
                    onClick = {
                        showRemoveConfirm = false
                        onRemoveChannel()
                    },
                    colors = ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.error)
                ) {
                    Text("Revoke & Remove")
                }
            },
            dismissButton = {
                TextButton(onClick = { showRemoveConfirm = false }) {
                    Text("Cancel")
                }
            }
        )
    }
}

private fun formatRelayDate(epochMs: Long): String {
    if (epochMs <= 0L) return "Never"
    return DateFormat.getDateTimeInstance(DateFormat.SHORT, DateFormat.SHORT).format(Date(epochMs))
}
