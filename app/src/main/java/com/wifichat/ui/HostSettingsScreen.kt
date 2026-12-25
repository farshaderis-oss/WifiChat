package com.wifichat.ui

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.widget.Toast
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.DeleteSweep
import androidx.compose.material.icons.filled.Devices
import androidx.compose.material.icons.filled.LockReset
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Security
import androidx.compose.material.icons.filled.Stop
import androidx.compose.material.icons.filled.VerifiedUser
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.wifichat.data.model.InternetStatus
import com.wifichat.data.model.LogEntry
import com.wifichat.data.model.ServerState
import com.wifichat.security.PostQuantumCryptoManager
import com.wifichat.security.SessionManager
import com.wifichat.ui.theme.AccentAmber
import com.wifichat.ui.theme.AccentBlue
import com.wifichat.ui.theme.AccentDanger
import com.wifichat.ui.theme.AccentEmerald
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

@Composable
fun HostSettingsScreen(
    serverState: ServerState,
    logs: List<LogEntry>,
    approvedDevices: List<SessionManager.Session>,
    usingDefaultPassword: Boolean,
    isHardwareKeystoreBacked: Boolean,
    pqcSelfTestPassed: Boolean?,
    flagSecureEnabled: Boolean,
    initialHostLabel: String,
    onStartServer: () -> Unit,
    onStopServer: () -> Unit,
    onRefreshIp: () -> Unit,
    onUpdatePassword: (String) -> Unit,
    onUpdatePort: (String) -> Unit,
    onUpdateHostLabel: (String) -> Unit,
    onUpdateTunnelUrl: (String) -> Unit,
    onUpdateRelayUrl: (String) -> Unit,
    onToggleUpnp: (Boolean) -> Unit,
    onRefreshInternet: () -> Unit,
    onTestExternal: () -> Unit,
    onToggleFlagSecure: (Boolean) -> Unit,
    onRunPqcSelfTest: () -> Unit,
    onRevokeDevice: (String) -> Unit,
    onRevokeSessions: () -> Unit,
    onClearLogs: () -> Unit
) {
    val context = LocalContext.current
    var newPassword by remember { mutableStateOf("") }
    var portInput by remember(serverState.port) { mutableStateOf(serverState.port.toString()) }
    var labelInput by remember(initialHostLabel) { mutableStateOf(initialHostLabel) }
    var tunnelInput by remember(serverState.tunnelUrl) { mutableStateOf(serverState.tunnelUrl) }
    var relayInput by remember(serverState.relayUrl) { mutableStateOf(serverState.relayUrl) }
    val qrTarget = serverState.smartInviteUrl.ifBlank { serverState.serverUrl }
    val qrBitmap = remember(qrTarget) { QrCodeGenerator.generate(qrTarget, 420) }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(14.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        // Server Status Card
        Card(
            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
            border = BorderStroke(
                1.dp,
                if (serverState.isRunning) AccentEmerald.copy(alpha = 0.6f) else MaterialTheme.colorScheme.outline
            ),
            modifier = Modifier.fillMaxWidth()
        ) {
            Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = if (serverState.isRunning) "● Server Running (v3.0)" else "○ Server Stopped",
                        color = if (serverState.isRunning) AccentEmerald else MaterialTheme.colorScheme.onSurfaceVariant,
                        fontWeight = FontWeight.Bold,
                        style = MaterialTheme.typography.titleMedium
                    )
                    IconButton(onClick = onRefreshIp) {
                        Icon(Icons.Default.Refresh, contentDescription = "Refresh WLAN IP")
                    }
                }

                Surface(
                    color = MaterialTheme.colorScheme.surfaceVariant,
                    shape = RoundedCornerShape(8.dp),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Text(
                            text = serverState.serverUrl,
                            fontFamily = FontFamily.Monospace,
                            fontWeight = FontWeight.Bold,
                            color = AccentBlue,
                            fontSize = 15.sp
                        )
                        IconButton(
                            onClick = {
                                val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                                cm.setPrimaryClip(ClipData.newPlainText("WIFIChat URL", serverState.serverUrl))
                                Toast.makeText(context, "LAN URL copied", Toast.LENGTH_SHORT).show()
                            },
                            modifier = Modifier.size(28.dp)
                        ) {
                            Icon(Icons.Default.ContentCopy, contentDescription = "Copy URL", modifier = Modifier.size(18.dp))
                        }
                    }
                }

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    Text(
                        text = "WS Clients: ${serverState.connectedClients}",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    Text(
                        text = "Approved Devices: ${approvedDevices.size}",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }

                serverState.lastError?.let { err ->
                    Text(text = "Error: $err", color = AccentDanger, style = MaterialTheme.typography.bodySmall)
                }

                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    if (!serverState.isRunning) {
                        Button(
                            onClick = onStartServer,
                            modifier = Modifier.weight(1f)
                        ) {
                            Icon(Icons.Default.PlayArrow, null, modifier = Modifier.size(18.dp))
                            Spacer(Modifier.width(6.dp))
                            Text("Start Server")
                        }
                    } else {
                        Button(
                            onClick = onStopServer,
                            colors = ButtonDefaults.buttonColors(containerColor = AccentDanger),
                            modifier = Modifier.weight(1f)
                        ) {
                            Icon(Icons.Default.Stop, null, modifier = Modifier.size(18.dp))
                            Spacer(Modifier.width(6.dp))
                            Text("Stop Server")
                        }
                    }
                }
            }
        }

        // Hybrid PQC & Hardware Hardening Card
        Card(
            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
            border = BorderStroke(1.dp, AccentEmerald.copy(alpha = 0.5f)),
            modifier = Modifier.fillMaxWidth()
        ) {
            Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Icon(Icons.Default.Security, null, tint = AccentEmerald, modifier = Modifier.size(20.dp))
                    Text(
                        text = "Post-Quantum & Keystore Hardening",
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.Bold
                    )
                }
                Text(
                    text = PostQuantumCryptoManager.SUITE_NAME,
                    fontFamily = FontFamily.Monospace,
                    fontSize = 11.5.sp,
                    color = AccentBlue
                )
                if (serverState.identityFingerprint.isNotBlank()) {
                    Text(
                        text = "Host Fingerprint: ${serverState.identityFingerprint}",
                        fontFamily = FontFamily.Monospace,
                        fontSize = 10.5.sp,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                Text(
                    text = "Android Keystore: ${if (isHardwareKeystoreBacked) "Hardware-Backed (TEE/StrongBox)" else "Software-Backed Keystore"}",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                val pqcText = when (pqcSelfTestPassed) {
                    true -> "● Hybrid PQC Self-Test: PASSED"
                    false -> "● Hybrid PQC Self-Test: FAILED"
                    null -> "○ Hybrid PQC Self-Test: Pending..."
                }
                val pqcColor = when (pqcSelfTestPassed) {
                    true -> AccentEmerald
                    false -> AccentDanger
                    null -> AccentAmber
                }
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(text = pqcText, color = pqcColor, style = MaterialTheme.typography.bodySmall, fontWeight = FontWeight.SemiBold)
                    TextButton(onClick = onRunPqcSelfTest) {
                        Text("Run Test")
                    }
                }

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text("FLAG_SECURE (Block Screenshots)", style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.SemiBold)
                        Text(
                            text = "Prevents screenshots & Recents previews on this device",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                    Switch(
                        checked = flagSecureEnabled,
                        onCheckedChange = onToggleFlagSecure
                    )
                }
            }
        }

        // Built-In Internet Access (No 3rd-Party App Required) Card
        Card(
            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
            border = BorderStroke(
                1.dp,
                when (serverState.internetStatus) {
                    InternetStatus.DIRECT_PUBLIC_UPNP,
                    InternetStatus.DIRECT_PUBLIC_NATPMP -> AccentEmerald.copy(alpha = 0.7f)
                    InternetStatus.BEHIND_CGNAT -> AccentAmber.copy(alpha = 0.8f)
                    else -> MaterialTheme.colorScheme.outline
                }
            ),
            modifier = Modifier.fillMaxWidth()
        ) {
            Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = "Built-In Internet Access (v3.0)",
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.Bold
                    )
                    IconButton(onClick = onRefreshInternet, modifier = Modifier.size(28.dp)) {
                        Icon(Icons.Default.Refresh, contentDescription = "Refresh Public IP & UPnP", modifier = Modifier.size(18.dp))
                    }
                }

                val statusColor = when (serverState.internetStatus) {
                    InternetStatus.DIRECT_PUBLIC_UPNP,
                    InternetStatus.DIRECT_PUBLIC_NATPMP -> AccentEmerald
                    InternetStatus.BEHIND_CGNAT -> AccentAmber
                    InternetStatus.RELAY_FALLBACK -> AccentBlue
                    InternetStatus.CHECKING -> AccentBlue
                    InternetStatus.LAN_ONLY -> MaterialTheme.colorScheme.onSurfaceVariant
                }
                Text(
                    text = "● Status: ${serverState.internetStatus.label}",
                    color = statusColor,
                    style = MaterialTheme.typography.bodySmall,
                    fontWeight = FontWeight.Bold
                )

                Surface(
                    color = MaterialTheme.colorScheme.surfaceVariant,
                    shape = RoundedCornerShape(8.dp),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Column(modifier = Modifier.padding(10.dp), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                        Text("LAN IP: ${serverState.ipAddress}:${serverState.port}", fontFamily = FontFamily.Monospace, fontSize = 11.5.sp)
                        Text("Public IP (STUN): ${serverState.publicIp.ifBlank { "Detecting..." }}", fontFamily = FontFamily.Monospace, fontSize = 11.5.sp)
                        if (serverState.routerWanIp.isNotBlank()) {
                            Text("Router WAN IP: ${serverState.routerWanIp}", fontFamily = FontFamily.Monospace, fontSize = 11.5.sp)
                        }
                        if (serverState.portMappingDetail.isNotBlank()) {
                            Text(
                                text = "Port Map (${serverState.portMappingProtocol}): ${serverState.portMappingDetail}",
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }
                }

                if (serverState.internetStatus == InternetStatus.BEHIND_CGNAT) {
                    Surface(
                        color = AccentAmber.copy(alpha = 0.14f),
                        shape = RoundedCornerShape(8.dp),
                        border = BorderStroke(1.dp, AccentAmber.copy(alpha = 0.5f)),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Row(
                            modifier = Modifier.padding(10.dp),
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalAlignment = Alignment.Top
                        ) {
                            Icon(Icons.Default.Warning, null, tint = AccentAmber, modifier = Modifier.size(18.dp))
                            Text(
                                text = "هشدار CGNAT: اپراتور/مودم شما پشت NAT اشتراکی (CGNAT) است. هیچ گوشی به‌تنهایی بدون آدرس عمومی/رله نمی‌تواند اتصال ورودی مستقیم از اینترنت بگیرد. برای حل آن از وای‌فای خانگی با IP عمومی و UPnP فعال استفاده کنید یا یک آدرس DDNS / رله اختیاری در پایین وارد نمایید.",
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurface
                            )
                        }
                    }
                }

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text("Auto Port-Forward (UPnP / NAT-PMP)", style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.SemiBold)
                        Text(
                            text = "Opens router port ${serverState.port} automatically without external apps",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                    Switch(
                        checked = serverState.upnpEnabled,
                        onCheckedChange = onToggleUpnp
                    )
                }

                Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                    OutlinedButton(
                        onClick = onTestExternal,
                        modifier = Modifier.weight(1f)
                    ) {
                        Text("Test External Access")
                    }
                    OutlinedButton(
                        onClick = {
                            val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                            cm.setPrimaryClip(ClipData.newPlainText("WIFIChat Smart Invite", qrTarget))
                            Toast.makeText(context, "Smart invite link copied", Toast.LENGTH_SHORT).show()
                        },
                        modifier = Modifier.weight(1f)
                    ) {
                        Text("Copy Invite Link")
                    }
                }

                serverState.reachability?.let { r ->
                    Surface(
                        color = if (r.reachable) AccentEmerald.copy(alpha = 0.14f) else AccentDanger.copy(alpha = 0.12f),
                        shape = RoundedCornerShape(8.dp),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Text(
                            text = r.diagnosis,
                            style = MaterialTheme.typography.labelSmall,
                            color = if (r.reachable) AccentEmerald else AccentDanger,
                            modifier = Modifier.padding(9.dp)
                        )
                    }
                }

                OutlinedTextField(
                    value = tunnelInput,
                    onValueChange = { tunnelInput = it },
                    label = { Text("Custom Direct / DDNS / HTTPS URL (optional)") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
                Button(
                    onClick = { onUpdateTunnelUrl(tunnelInput) },
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Text("Save Direct / DDNS URL")
                }

                OutlinedTextField(
                    value = relayInput,
                    onValueChange = { relayInput = it },
                    label = { Text("Optional WebSocket Relay URL (for CGNAT)") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
                OutlinedButton(
                    onClick = { onUpdateRelayUrl(relayInput) },
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Text("Save Optional Relay URL")
                }

                if (qrBitmap != null) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(top = 4.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(4.dp)
                    ) {
                        Text(
                            text = "Smart Invite QR Code (LAN-First → Internet Fallback)",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                        Image(
                            bitmap = qrBitmap,
                            contentDescription = "WIFIChat Smart Invite QR Code",
                            modifier = Modifier
                                .size(172.dp)
                                .background(Color.White, RoundedCornerShape(10.dp))
                                .padding(6.dp)
                        )
                    }
                }
            }
        }

        // Approved Devices & Instant Revocation Card
        Card(
            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
            border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline),
            modifier = Modifier.fillMaxWidth()
        ) {
            Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Icon(Icons.Default.Devices, null, tint = AccentBlue, modifier = Modifier.size(20.dp))
                    Text(
                        text = "Approved Devices (${approvedDevices.size})",
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.Bold
                    )
                }

                if (approvedDevices.isEmpty()) {
                    Text(
                        text = "No paired devices yet. New devices require your 6-digit SAS approval.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                } else {
                    approvedDevices.forEach { dev ->
                        Surface(
                            color = MaterialTheme.colorScheme.surfaceVariant,
                            shape = RoundedCornerShape(8.dp),
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(horizontal = 10.dp, vertical = 8.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.SpaceBetween
                            ) {
                                Column(modifier = Modifier.weight(1f)) {
                                    Row(
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                                    ) {
                                        Icon(Icons.Default.VerifiedUser, null, tint = AccentEmerald, modifier = Modifier.size(14.dp))
                                        Text(dev.clientLabel, fontWeight = FontWeight.Bold, style = MaterialTheme.typography.bodyMedium)
                                    }
                                    Text(
                                        text = "${dev.channel} • ${dev.remoteIp}",
                                        style = MaterialTheme.typography.labelSmall,
                                        color = if (dev.channel == "LAN") AccentEmerald else AccentAmber
                                    )
                                }
                                TextButton(onClick = { onRevokeDevice(dev.clientId) }) {
                                    Text("Revoke", color = AccentDanger)
                                }
                            }
                        }
                    }
                }

                OutlinedButton(
                    onClick = onRevokeSessions,
                    colors = ButtonDefaults.outlinedButtonColors(contentColor = AccentDanger),
                    border = BorderStroke(1.dp, AccentDanger.copy(alpha = 0.6f)),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Icon(Icons.Default.LockReset, null, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.width(6.dp))
                    Text("Revoke All Devices & Sessions")
                }
            }
        }

        // Password & Network Card
        Card(
            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
            border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline),
            modifier = Modifier.fillMaxWidth()
        ) {
            Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text("Password & Network Settings", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)

                if (usingDefaultPassword) {
                    Surface(
                        color = AccentAmber.copy(alpha = 0.15f),
                        shape = RoundedCornerShape(8.dp),
                        border = BorderStroke(1.dp, AccentAmber.copy(alpha = 0.5f)),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Row(
                            modifier = Modifier.padding(10.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            Icon(Icons.Default.Warning, null, tint = AccentAmber, modifier = Modifier.size(18.dp))
                            Text(
                                text = "Default password active (wifichat1234). Change it for security.",
                                style = MaterialTheme.typography.bodySmall,
                                color = AccentAmber
                            )
                        }
                    }
                }

                OutlinedTextField(
                    value = newPassword,
                    onValueChange = { newPassword = it },
                    label = { Text("New Host Password (min 4 chars)") },
                    visualTransformation = PasswordVisualTransformation(),
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
                Button(
                    onClick = {
                        onUpdatePassword(newPassword)
                        newPassword = ""
                    },
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Text("Save Password (PBKDF2 Hash)")
                }

                Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                    OutlinedTextField(
                        value = portInput,
                        onValueChange = { portInput = it.filter { ch -> ch.isDigit() } },
                        label = { Text("Port (1024-65535)") },
                        singleLine = true,
                        modifier = Modifier.weight(1f)
                    )
                    Button(onClick = { onUpdatePort(portInput) }, modifier = Modifier.height(54.dp)) {
                        Text("Apply")
                    }
                }

                Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                    OutlinedTextField(
                        value = labelInput,
                        onValueChange = { labelInput = it },
                        label = { Text("Host Display Label") },
                        singleLine = true,
                        modifier = Modifier.weight(1f)
                    )
                    Button(onClick = { onUpdateHostLabel(labelInput) }, modifier = Modifier.height(54.dp)) {
                        Text("Save")
                    }
                }
            }
        }

        // Live Logs Card
        Card(
            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
            border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline),
            modifier = Modifier.fillMaxWidth()
        ) {
            Column(modifier = Modifier.padding(14.dp)) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text("Live Server Logs", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
                    IconButton(onClick = onClearLogs) {
                        Icon(Icons.Default.DeleteSweep, contentDescription = "Clear logs")
                    }
                }

                Surface(
                    color = Color(0xFF070B12),
                    shape = RoundedCornerShape(8.dp),
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(220.dp)
                ) {
                    if (logs.isEmpty()) {
                        Text(
                            text = "No log events yet.",
                            color = Color(0xFF94A3B8),
                            fontFamily = FontFamily.Monospace,
                            fontSize = 11.5.sp,
                            modifier = Modifier.padding(10.dp)
                        )
                    } else {
                        LazyColumn(
                            modifier = Modifier
                                .fillMaxSize()
                                .padding(8.dp),
                            verticalArrangement = Arrangement.spacedBy(4.dp)
                        ) {
                            items(logs.asReversed()) { entry ->
                                val levelColor = when (entry.level) {
                                    "ERROR" -> AccentDanger
                                    "WARN" -> AccentAmber
                                    else -> AccentEmerald
                                }
                                Text(
                                    text = "[${formatLogTime(entry.timestamp)}] [${entry.level}] ${entry.message}",
                                    color = levelColor,
                                    fontFamily = FontFamily.Monospace,
                                    fontSize = 11.sp,
                                    lineHeight = 15.sp
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}

private fun formatLogTime(epochMillis: Long): String {
    return SimpleDateFormat("HH:mm:ss", Locale.getDefault()).format(Date(epochMillis))
}
