package com.wifichat.ui

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.net.Uri
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Send
import androidx.compose.material.icons.filled.AttachFile
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Code
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.ContentPaste
import androidx.compose.material.icons.filled.CreateNewFolder
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.ExpandLess
import androidx.compose.material.icons.filled.ExpandMore
import androidx.compose.material.icons.filled.FolderZip
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.UploadFile
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.wifichat.data.model.ChatMessageDto
import com.wifichat.data.model.FolderManifest
import com.wifichat.data.model.UploadProgress
import com.wifichat.ui.theme.AccentBlue
import com.wifichat.ui.theme.AccentEmerald
import com.wifichat.ui.theme.DownloadCardDark
import com.wifichat.ui.theme.IncomingBorderDark
import com.wifichat.ui.theme.IncomingBubbleDark
import com.wifichat.ui.theme.OutgoingBorderDark
import com.wifichat.ui.theme.OutgoingBubbleDark
import com.wifichat.ui.theme.UploadCardDark
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

@Composable
fun ChatScreen(
    messages: List<ChatMessageDto>,
    hostClientId: String,
    darkTheme: Boolean,
    uploadProgress: UploadProgress?,
    parseFolderManifest: (String) -> FolderManifest?,
    onSend: (content: String, type: String) -> Unit,
    onEdit: (id: String, newContent: String, type: String) -> Unit,
    onDelete: (id: String) -> Unit,
    onPickFiles: (List<Uri>) -> Unit,
    onPickFolder: (Uri) -> Unit,
    onCancelUpload: () -> Unit,
    onSaveFile: (fileId: String, targetUri: Uri) -> Unit,
    onSaveFolderZip: (folderId: String, targetUri: Uri) -> Unit
) {
    val context = LocalContext.current
    val listState = rememberLazyListState()

    var composerText by remember { mutableStateOf("") }
    var isCodeMode by remember { mutableStateOf(false) }
    var editingMessage by remember { mutableStateOf<ChatMessageDto?>(null) }
    var pendingSaveFileId by remember { mutableStateOf<String?>(null) }
    var pendingSaveZipFolderId by remember { mutableStateOf<String?>(null) }

    val multiFilePicker = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenMultipleDocuments()
    ) { uris ->
        if (uris.isNotEmpty()) onPickFiles(uris)
    }

    val folderPicker = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocumentTree()
    ) { uri ->
        if (uri != null) onPickFolder(uri)
    }

    val saveFileLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.CreateDocument("*/*")
    ) { uri ->
        val fileId = pendingSaveFileId
        pendingSaveFileId = null
        if (uri != null && fileId != null) {
            onSaveFile(fileId, uri)
        }
    }

    val saveZipLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.CreateDocument("application/zip")
    ) { uri ->
        val folderId = pendingSaveZipFolderId
        pendingSaveZipFolderId = null
        if (uri != null && folderId != null) {
            onSaveFolderZip(folderId, uri)
        }
    }

    LaunchedEffect(messages.size) {
        if (messages.isNotEmpty()) {
            listState.animateScrollToItem(messages.size - 1)
        }
    }

    Column(modifier = Modifier.fillMaxSize()) {
        // Message List
        LazyColumn(
            state = listState,
            modifier = Modifier
                .weight(1f)
                .fillMaxWidth()
                .padding(horizontal = 12.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            if (messages.isEmpty()) {
                item {
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(top = 64.dp),
                        contentAlignment = Alignment.Center
                    ) {
                        Text(
                            text = "No messages yet. Start chatting or open the LAN URL in a browser.",
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            style = MaterialTheme.typography.bodyMedium
                        )
                    }
                }
            }

            items(messages, key = { it.id }) { msg ->
                val isMine = msg.senderId == hostClientId
                MessageBubble(
                    message = msg,
                    isOutgoing = isMine,
                    darkTheme = darkTheme,
                    parseFolderManifest = parseFolderManifest,
                    onCopy = {
                        copyToClipboard(context, msg.content)
                    },
                    onEdit = {
                        editingMessage = msg
                        composerText = msg.content
                        isCodeMode = msg.type == "code"
                    },
                    onDelete = {
                        onDelete(msg.id)
                    },
                    onPasteToComposer = {
                        composerText = if (composerText.isBlank()) {
                            msg.content
                        } else {
                            composerText + "\n" + msg.content
                        }
                    },
                    onDownloadFile = { fileId, fileName ->
                        pendingSaveFileId = fileId
                        saveFileLauncher.launch(fileName)
                    },
                    onDownloadFolderZip = { folderId, folderName ->
                        pendingSaveZipFolderId = folderId
                        val safeZip = if (folderName.lowercase().endsWith(".zip")) folderName else "$folderName.zip"
                        saveZipLauncher.launch(safeZip)
                    }
                )
            }
        }

        // Upload Progress Bar
        uploadProgress?.let { progress ->
            val fraction = if (progress.totalFiles > 0) {
                progress.completedFiles.toFloat() / progress.totalFiles.toFloat()
            } else 0f
            Surface(
                color = MaterialTheme.colorScheme.surfaceVariant,
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp)) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Text(
                            text = progress.label,
                            style = MaterialTheme.typography.labelMedium,
                            color = AccentEmerald,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f)
                        )
                        TextButton(onClick = onCancelUpload) {
                            Text("Cancel", color = MaterialTheme.colorScheme.error)
                        }
                    }
                    LinearProgressIndicator(
                        progress = { fraction.coerceIn(0f, 1f) },
                        modifier = Modifier.fillMaxWidth()
                    )
                }
            }
        }

        // Editing Banner
        editingMessage?.let { target ->
            Surface(
                color = MaterialTheme.colorScheme.surfaceVariant,
                modifier = Modifier.fillMaxWidth()
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 12.dp, vertical = 6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Text(
                        text = "Editing ${target.type} message",
                        style = MaterialTheme.typography.labelMedium,
                        color = AccentEmerald,
                        fontWeight = FontWeight.SemiBold
                    )
                    IconButton(
                        onClick = {
                            editingMessage = null
                            composerText = ""
                        },
                        modifier = Modifier.size(28.dp)
                    ) {
                        Icon(Icons.Default.Close, contentDescription = "Cancel edit")
                    }
                }
            }
        }

        // Composer
        Surface(
            color = MaterialTheme.colorScheme.surface,
            tonalElevation = 3.dp,
            modifier = Modifier.fillMaxWidth()
        ) {
            Column(modifier = Modifier.padding(horizontal = 10.dp, vertical = 8.dp)) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    FilterChip(
                        selected = isCodeMode,
                        onClick = { isCodeMode = !isCodeMode },
                        label = { Text(if (isCodeMode) "Code (LTR)" else "Code Mode") },
                        leadingIcon = {
                            Icon(
                                Icons.Default.Code,
                                contentDescription = null,
                                modifier = Modifier.size(16.dp)
                            )
                        }
                    )
                    Spacer(modifier = Modifier.weight(1f))
                    IconButton(onClick = { multiFilePicker.launch(arrayOf("*/*")) }) {
                        Icon(
                            Icons.Default.AttachFile,
                            contentDescription = "Send one or more files",
                            tint = AccentBlue
                        )
                    }
                    IconButton(onClick = { folderPicker.launch(null) }) {
                        Icon(
                            Icons.Default.CreateNewFolder,
                            contentDescription = "Send folder",
                            tint = AccentEmerald
                        )
                    }
                }

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.Bottom,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    CompositionLocalProvider(
                        LocalLayoutDirection provides if (isCodeMode) LayoutDirection.Ltr else LayoutDirection.Rtl
                    ) {
                        OutlinedTextField(
                            value = composerText,
                            onValueChange = { composerText = it },
                            placeholder = {
                                Text(if (isCodeMode) "Paste code here..." else "پیام خود را بنویسید...")
                            },
                            textStyle = if (isCodeMode) {
                                MaterialTheme.typography.bodyMedium.copy(
                                    fontFamily = FontFamily.Monospace,
                                    fontSize = 13.sp
                                )
                            } else {
                                MaterialTheme.typography.bodyMedium
                            },
                            maxLines = 6,
                            modifier = Modifier.weight(1f)
                        )
                    }

                    Button(
                        onClick = {
                            val text = composerText
                            if (text.isNotEmpty()) {
                                val mode = if (isCodeMode) "code" else "text"
                                val editTarget = editingMessage
                                if (editTarget != null) {
                                    onEdit(editTarget.id, text, mode)
                                    editingMessage = null
                                } else {
                                    onSend(text, mode)
                                }
                                composerText = ""
                            }
                        },
                        enabled = composerText.isNotEmpty(),
                        shape = RoundedCornerShape(12.dp),
                        contentPadding = ButtonDefaults.ContentPadding,
                        modifier = Modifier.height(52.dp)
                    ) {
                        Icon(
                            if (editingMessage != null) Icons.Default.Edit else Icons.AutoMirrored.Filled.Send,
                            contentDescription = "Send"
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun MessageBubble(
    message: ChatMessageDto,
    isOutgoing: Boolean,
    darkTheme: Boolean,
    parseFolderManifest: (String) -> FolderManifest?,
    onCopy: () -> Unit,
    onEdit: () -> Unit,
    onDelete: () -> Unit,
    onPasteToComposer: () -> Unit,
    onDownloadFile: (fileId: String, fileName: String) -> Unit,
    onDownloadFolderZip: (folderId: String, folderName: String) -> Unit
) {
    var menuExpanded by remember { mutableStateOf(false) }
    var folderExpanded by remember { mutableStateOf(false) }

    val isFileOrFolder = message.type == "file" || message.type == "folder"
    val bubbleBg = when {
        isFileOrFolder && isOutgoing -> if (darkTheme) UploadCardDark else Color(0xFFD1FAE5)
        isFileOrFolder && !isOutgoing -> if (darkTheme) DownloadCardDark else Color(0xFFE0F2FE)
        isOutgoing -> if (darkTheme) OutgoingBubbleDark else Color(0xFFDCFCE7)
        else -> if (darkTheme) IncomingBubbleDark else Color(0xFFFFFFFF)
    }

    val borderColor = if (isOutgoing) OutgoingBorderDark else IncomingBorderDark
    val alignment = if (isOutgoing) Alignment.End else Alignment.Start

    Column(
        modifier = Modifier.fillMaxWidth(),
        horizontalAlignment = alignment
    ) {
        Surface(
            color = bubbleBg,
            shape = RoundedCornerShape(14.dp),
            border = BorderStroke(1.dp, borderColor.copy(alpha = 0.45f)),
            modifier = Modifier.widthIn(max = 335.dp)
        ) {
            Column(modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp)) {
                // Header row with sender label + 3-dot menu
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Text(
                        text = message.senderLabel,
                        style = MaterialTheme.typography.labelSmall,
                        color = if (isOutgoing) AccentEmerald else AccentBlue,
                        fontWeight = FontWeight.Bold
                    )

                    Box {
                        IconButton(
                            onClick = { menuExpanded = true },
                            modifier = Modifier.size(26.dp)
                        ) {
                            Icon(
                                Icons.Default.MoreVert,
                                contentDescription = "Message actions",
                                modifier = Modifier.size(18.dp),
                                tint = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }

                        DropdownMenu(
                            expanded = menuExpanded,
                            onDismissRequest = { menuExpanded = false }
                        ) {
                            DropdownMenuItem(
                                text = { Text("کپی (Copy)") },
                                leadingIcon = { Icon(Icons.Default.ContentCopy, null) },
                                onClick = {
                                    menuExpanded = false
                                    onCopy()
                                }
                            )
                            if (!isFileOrFolder) {
                                DropdownMenuItem(
                                    text = { Text("ویرایش (Edit)") },
                                    leadingIcon = { Icon(Icons.Default.Edit, null) },
                                    onClick = {
                                        menuExpanded = false
                                        onEdit()
                                    }
                                )
                            }
                            if (!isFileOrFolder) {
                                DropdownMenuItem(
                                    text = { Text("پیست (Paste)") },
                                    leadingIcon = { Icon(Icons.Default.ContentPaste, null) },
                                    onClick = {
                                        menuExpanded = false
                                        onPasteToComposer()
                                    }
                                )
                            }
                            DropdownMenuItem(
                                text = { Text("حذف (Delete)", color = MaterialTheme.colorScheme.error) },
                                leadingIcon = {
                                    Icon(
                                        Icons.Default.Delete,
                                        null,
                                        tint = MaterialTheme.colorScheme.error
                                    )
                                },
                                onClick = {
                                    menuExpanded = false
                                    onDelete()
                                }
                            )
                        }
                    }
                }

                Spacer(modifier = Modifier.height(4.dp))

                when (message.type) {
                    "code" -> {
                        CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Ltr) {
                            Surface(
                                color = Color(0xFF070B12),
                                shape = RoundedCornerShape(8.dp),
                                border = BorderStroke(1.dp, Color(0xFF28344A)),
                                modifier = Modifier.fillMaxWidth()
                            ) {
                                Row(
                                    modifier = Modifier
                                        .horizontalScroll(rememberScrollState())
                                        .padding(10.dp)
                                ) {
                                    Text(
                                        text = message.content,
                                        color = Color(0xFFE2E8F0),
                                        fontFamily = FontFamily.Monospace,
                                        fontSize = 12.5.sp,
                                        lineHeight = 18.sp
                                    )
                                }
                            }
                        }
                    }
                    "file" -> {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(10.dp),
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Icon(
                                imageVector = if (isOutgoing) Icons.Default.UploadFile else Icons.Default.Download,
                                contentDescription = null,
                                tint = if (isOutgoing) AccentEmerald else AccentBlue,
                                modifier = Modifier.size(28.dp)
                            )
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = message.fileName ?: message.content,
                                    style = MaterialTheme.typography.bodyMedium,
                                    fontWeight = FontWeight.SemiBold,
                                    color = MaterialTheme.colorScheme.onSurface
                                )
                                Text(
                                    text = "${if (isOutgoing) "Uploaded" else "Received"} • ${formatBytes(message.fileSize ?: 0L)}",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                        }
                        message.fileId?.let { fId ->
                            Spacer(modifier = Modifier.height(8.dp))
                            Button(
                                onClick = { onDownloadFile(fId, message.fileName ?: "file.bin") },
                                colors = ButtonDefaults.buttonColors(
                                    containerColor = if (isOutgoing) AccentEmerald else AccentBlue
                                ),
                                modifier = Modifier.fillMaxWidth()
                            ) {
                                Icon(Icons.Default.Download, contentDescription = null, modifier = Modifier.size(16.dp))
                                Spacer(modifier = Modifier.width(6.dp))
                                Text("Save / Download")
                            }
                        }
                    }
                    "folder" -> {
                        val manifest = remember(message.content) { parseFolderManifest(message.content) }
                        if (manifest == null) {
                            Text(
                                text = message.fileName ?: "Folder bundle",
                                style = MaterialTheme.typography.bodyMedium
                            )
                        } else {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(10.dp),
                                modifier = Modifier.fillMaxWidth()
                            ) {
                                Icon(
                                    imageVector = Icons.Default.FolderZip,
                                    contentDescription = null,
                                    tint = if (isOutgoing) AccentEmerald else AccentBlue,
                                    modifier = Modifier.size(30.dp)
                                )
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(
                                        text = manifest.folderName,
                                        style = MaterialTheme.typography.bodyMedium,
                                        fontWeight = FontWeight.Bold,
                                        color = MaterialTheme.colorScheme.onSurface
                                    )
                                    Text(
                                        text = "${if (manifest.isBatch) "Batch" else "Folder"} • ${manifest.totalFiles} files • ${formatBytes(manifest.totalSize)}",
                                        style = MaterialTheme.typography.labelSmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant
                                    )
                                }
                            }

                            Spacer(modifier = Modifier.height(8.dp))
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                Button(
                                    onClick = { onDownloadFolderZip(manifest.folderId, manifest.folderName) },
                                    colors = ButtonDefaults.buttonColors(
                                        containerColor = if (isOutgoing) AccentEmerald else AccentBlue
                                    ),
                                    modifier = Modifier.weight(1f)
                                ) {
                                    Icon(Icons.Default.Download, null, modifier = Modifier.size(16.dp))
                                    Spacer(Modifier.width(4.dp))
                                    Text("ZIP")
                                }
                                OutlinedButton(
                                    onClick = { folderExpanded = !folderExpanded },
                                    modifier = Modifier.weight(1f)
                                ) {
                                    Icon(
                                        if (folderExpanded) Icons.Default.ExpandLess else Icons.Default.ExpandMore,
                                        null,
                                        modifier = Modifier.size(16.dp)
                                    )
                                    Spacer(Modifier.width(4.dp))
                                    Text(if (folderExpanded) "Hide" else "Files")
                                }
                            }

                            if (folderExpanded) {
                                Spacer(modifier = Modifier.height(8.dp))
                                Surface(
                                    color = if (darkTheme) Color(0xFF0A101B) else Color(0xFFF8FAFC),
                                    shape = RoundedCornerShape(8.dp),
                                    modifier = Modifier.fillMaxWidth()
                                ) {
                                    Column(
                                        modifier = Modifier.padding(8.dp),
                                        verticalArrangement = Arrangement.spacedBy(6.dp)
                                    ) {
                                        manifest.files.take(60).forEach { entry ->
                                            Row(
                                                modifier = Modifier.fillMaxWidth(),
                                                verticalAlignment = Alignment.CenterVertically,
                                                horizontalArrangement = Arrangement.SpaceBetween
                                            ) {
                                                Column(modifier = Modifier.weight(1f)) {
                                                    Text(
                                                        text = entry.relativePath,
                                                        style = MaterialTheme.typography.labelSmall,
                                                        fontFamily = FontFamily.Monospace,
                                                        maxLines = 1,
                                                        overflow = TextOverflow.Ellipsis,
                                                        color = MaterialTheme.colorScheme.onSurface
                                                    )
                                                    Text(
                                                        text = formatBytes(entry.size),
                                                        style = MaterialTheme.typography.labelSmall,
                                                        fontSize = 10.sp,
                                                        color = MaterialTheme.colorScheme.onSurfaceVariant
                                                    )
                                                }
                                                IconButton(
                                                    onClick = { onDownloadFile(entry.fileId, entry.fileName) },
                                                    modifier = Modifier.size(28.dp)
                                                ) {
                                                    Icon(
                                                        Icons.Default.Download,
                                                        contentDescription = "Save ${entry.fileName}",
                                                        modifier = Modifier.size(16.dp),
                                                        tint = if (isOutgoing) AccentEmerald else AccentBlue
                                                    )
                                                }
                                            }
                                        }
                                        if (manifest.files.size > 60) {
                                            Text(
                                                text = "... and ${manifest.files.size - 60} more files (use ZIP to download all)",
                                                style = MaterialTheme.typography.labelSmall,
                                                color = MaterialTheme.colorScheme.onSurfaceVariant
                                            )
                                        }
                                    }
                                }
                            }
                        }
                    }
                    else -> {
                        val isRtl = containsRtl(message.content)
                        CompositionLocalProvider(
                            LocalLayoutDirection provides if (isRtl) LayoutDirection.Rtl else LayoutDirection.Ltr
                        ) {
                            Text(
                                text = message.content,
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.onSurface
                            )
                        }
                    }
                }

                Spacer(modifier = Modifier.height(4.dp))
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.End,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    if (message.editedAt != null) {
                        Text(
                            text = "ویرایش‌شده • ",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                    Text(
                        text = formatTime(message.timestamp),
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }
        }
    }
}

private fun containsRtl(text: String): Boolean {
    return text.any { ch ->
        val dir = Character.getDirectionality(ch)
        dir == Character.DIRECTIONALITY_RIGHT_TO_LEFT ||
            dir == Character.DIRECTIONALITY_RIGHT_TO_LEFT_ARABIC
    }
}

private fun formatTime(epochMillis: Long): String {
    return SimpleDateFormat("HH:mm", Locale.getDefault()).format(Date(epochMillis))
}

private fun formatBytes(bytes: Long): String {
    if (bytes < 1024) return "$bytes B"
    val kb = bytes / 1024.0
    if (kb < 1024) return String.format(Locale.US, "%.1f KB", kb)
    val mb = kb / 1024.0
    return String.format(Locale.US, "%.2f MB", mb)
}

private fun copyToClipboard(context: Context, text: String) {
    val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
    cm.setPrimaryClip(ClipData.newPlainText("WIFIChat", text))
    Toast.makeText(context, "Copied full text", Toast.LENGTH_SHORT).show()
}
