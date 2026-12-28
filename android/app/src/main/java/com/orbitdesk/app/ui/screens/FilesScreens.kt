package com.orbitdesk.app.ui.screens

import android.net.Uri
import android.provider.OpenableColumns
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.FilterChip
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.orbitdesk.app.ui.OrbitSecurityRuntime
import com.orbitdesk.core.design.components.EmptyState
import com.orbitdesk.core.design.components.ErrorState
import com.orbitdesk.core.design.components.GlassCard
import com.orbitdesk.core.design.components.LoadingSkeleton
import com.orbitdesk.core.design.components.StatusPill
import com.orbitdesk.core.design.components.StatusTone
import com.orbitdesk.core.design.theme.LocalOrbitColors
import com.orbitdesk.core.design.theme.LocalOrbitTypography
import com.orbitdesk.core.design.theme.OrbitSpacing
import com.orbitdesk.feature.files.model.FileStorageBackendStatus
import com.orbitdesk.feature.files.model.StorageUsageSummary
import com.orbitdesk.feature.files.model.UploadState
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private const val FILES_DEFAULT_USER_ID = "local_owner"

/**
 * M5.5 Secure Private File Sharing screen:
 * File Library, real Android document picker upload with magic-byte MIME validation,
 * folder organization, search, upload recovery, short-lived expiring share links,
 * text preview, storage usage, and safe deletion.
 */
@Composable
fun FilesHubScreen(
    contentPadding: PaddingValues,
    securityRuntime: OrbitSecurityRuntime,
    onBack: () -> Unit,
) {
    val colors = LocalOrbitColors.current
    val typography = LocalOrbitTypography.current
    val context = LocalContext.current
    val scope = rememberCoroutineScope()

    val fileManager = securityRuntime.fileSharingManager
    val collabManager = securityRuntime.collaborationManager

    var selectedWorkspaceId by rememberSaveable { mutableStateOf<String?>(null) }
    var folderInput by rememberSaveable { mutableStateOf("/documents") }
    var searchQuery by rememberSaveable { mutableStateOf("") }
    var isBusy by remember { mutableStateOf(false) }
    var statusBanner by remember { mutableStateOf<String?>(null) }
    var errorBanner by remember { mutableStateOf<String?>(null) }
    var previewText by remember { mutableStateOf<String?>(null) }
    var previewTitle by remember { mutableStateOf<String?>(null) }
    var usageSummary by remember { mutableStateOf<StorageUsageSummary?>(null) }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(contentPadding)
            .padding(horizontal = OrbitSpacing.md, vertical = OrbitSpacing.sm),
        verticalArrangement = Arrangement.spacedBy(OrbitSpacing.sm),
    ) {
        OrbitSubScreenTopBar(title = "Secure Files", onBack = onBack)

        if (fileManager == null || collabManager == null) {
            ErrorState(
                title = "File Sharing Engine Unavailable",
                message = "SecureFileSharingManager is not initialized in this runtime.",
                retryLabel = "Go Back",
                onRetry = onBack,
            )
            return@Column
        }

        val workspaces by remember(collabManager) { collabManager.observeWorkspaces() }
            .collectAsStateWithLifecycle(initialValue = emptyList())
        val activeWorkspace = workspaces.firstOrNull { it.id == selectedWorkspaceId }
            ?: workspaces.firstOrNull()
        val effectiveWorkspaceId = activeWorkspace?.id

        val files by remember(fileManager, effectiveWorkspaceId) {
            if (effectiveWorkspaceId != null) fileManager.observeWorkspaceFiles(effectiveWorkspaceId) else flowOf(emptyList())
        }.collectAsStateWithLifecycle(initialValue = emptyList())

        LaunchedEffect(effectiveWorkspaceId, files.size) {
            if (effectiveWorkspaceId != null) {
                usageSummary = fileManager.getStorageUsage(effectiveWorkspaceId, FILES_DEFAULT_USER_ID).getOrNull()
            } else {
                usageSummary = null
            }
        }

        val documentPicker = rememberLauncherForActivityResult(
            contract = ActivityResultContracts.OpenDocument(),
        ) { uri: Uri? ->
            val wsId = effectiveWorkspaceId
            if (uri == null || wsId == null) return@rememberLauncherForActivityResult
            scope.launch {
                isBusy = true
                errorBanner = null
                val (fileName, declaredMime, bytes) = withContext(Dispatchers.IO) {
                    var resolvedName = "picked_file"
                    context.contentResolver.query(uri, null, null, null, null)?.use { cursor ->
                        val idx = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                        if (idx >= 0 && cursor.moveToFirst()) {
                            resolvedName = cursor.getString(idx) ?: resolvedName
                        }
                    }
                    val mime = context.contentResolver.getType(uri)
                    val data = context.contentResolver.openInputStream(uri)?.use { it.readBytes() } ?: ByteArray(0)
                    Triple(resolvedName, mime, data)
                }
                fileManager.uploadFile(
                    workspaceId = wsId,
                    actorUserId = FILES_DEFAULT_USER_ID,
                    rawFileName = fileName,
                    folderPath = folderInput,
                    declaredMimeType = declaredMime,
                    payload = bytes,
                ).onSuccess { stored ->
                    statusBanner = "Stored private file '${stored.sanitizedName}' (${stored.mimeType}, ${stored.byteSize}B, SHA-256 verified)."
                }.onFailure { err ->
                    errorBanner = err.message ?: "File validation or upload failed"
                }
                isBusy = false
            }
        }

        // Storage status card
        GlassCard {
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(text = "Private Storage Policy", style = typography.sectionTitle, color = colors.textPrimary)
                    StatusPill(
                        label = fileManager.backendStatus.label,
                        tone = if (fileManager.backendStatus == FileStorageBackendStatus.CONNECTED) {
                            StatusTone.Success
                        } else {
                            StatusTone.Warning
                        },
                    )
                }
                Text(
                    text = "Private by default · Magic-byte MIME validation · Max 25 MiB/file · Zero permanent public URLs · Expiring SHA-256 share links & access audit log.",
                    style = typography.secondary,
                    color = colors.textSecondary,
                )
                usageSummary?.let { u ->
                    val kb = u.totalBytes / 1024L
                    val quotaMb = u.quotaBytes / (1024L * 1024L)
                    Text(
                        text = "Workspace usage: ${u.totalFiles} file(s) · ${kb} KB / ${quotaMb} MB quota",
                        style = typography.label,
                        color = colors.accentCobalt,
                    )
                }
            }
        }

        if (isBusy) LoadingSkeleton(lines = 2)

        errorBanner?.let { err ->
            val denied = err.contains("PERMISSION_DENIED", ignoreCase = true)
            ErrorState(
                title = if (denied) "Permission Denied" else "File Security / Upload Blocked",
                message = err,
                retryLabel = "Dismiss",
                onRetry = { errorBanner = null },
            )
        }

        statusBanner?.let { msg ->
            GlassCard {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(text = msg, style = typography.secondary, color = colors.textPrimary, modifier = Modifier.weight(1f))
                    OutlinedButton(onClick = { statusBanner = null }) { Text("OK") }
                }
            }
        }

        if (workspaces.isEmpty()) {
            EmptyState(
                title = "Create a Workspace First",
                description = "All shared files are strictly scoped to an authorized workspace. Open AI Collaboration to create a workspace first.",
            )
            return@Column
        }

        // Workspace selector
        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            workspaces.forEach { ws ->
                FilterChip(
                    selected = ws.id == effectiveWorkspaceId,
                    onClick = { selectedWorkspaceId = ws.id },
                    label = { Text(ws.name) },
                )
            }
        }

        // Upload & Recovery controls
        GlassCard {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(text = "Upload Manager", style = typography.sectionTitle, color = colors.textPrimary)
                OutlinedTextField(
                    value = folderInput,
                    onValueChange = { folderInput = it },
                    label = { Text("Target folder (e.g. /documents)") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Button(
                        onClick = { documentPicker.launch(arrayOf("*/*")) },
                        modifier = Modifier.weight(1f),
                    ) {
                        Text("Pick & Upload File")
                    }
                    OutlinedButton(
                        onClick = {
                            scope.launch {
                                val count = fileManager.resumeInterruptedUploads()
                                statusBanner = "Upload recovery check complete: $count interrupted upload(s) recovered."
                            }
                        },
                    ) {
                        Text("Resume Pending")
                    }
                }
            }
        }

        // Search filter
        OutlinedTextField(
            value = searchQuery,
            onValueChange = { searchQuery = it },
            label = { Text("Filter files by name or folder") },
            singleLine = true,
            modifier = Modifier.fillMaxWidth(),
        )

        previewText?.let { text ->
            GlassCard(elevated = true) {
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(text = "Preview: ${previewTitle ?: "Document"}", style = typography.sectionTitle, color = colors.textPrimary)
                        OutlinedButton(onClick = { previewText = null }) { Text("Close") }
                    }
                    Text(text = text, style = typography.secondary, color = colors.textSecondary)
                }
            }
        }

        val visibleFiles = files.filter { f ->
            searchQuery.isBlank() ||
                f.sanitizedName.contains(searchQuery, ignoreCase = true) ||
                f.folderPath.contains(searchQuery, ignoreCase = true)
        }

        if (visibleFiles.isEmpty()) {
            EmptyState(
                title = "No Files in Workspace",
                description = "Pick any PDF, image, office doc, CSV, audio, video, or ZIP above. Magic-byte MIME verification runs automatically.",
            )
        } else {
            visibleFiles.forEach { file ->
                GlassCard {
                    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Column(modifier = Modifier.weight(1f)) {
                                Text(text = file.sanitizedName, style = typography.sectionTitle, color = colors.textPrimary)
                                Text(
                                    text = "${file.folderPath} · ${file.mimeType} · ${file.byteSize} B · Private",
                                    style = typography.label,
                                    color = colors.textSecondary,
                                )
                            }
                            StatusPill(
                                label = file.uploadState.wireName,
                                tone = when (file.uploadState) {
                                    UploadState.UPLOADED -> StatusTone.Success
                                    UploadState.INTERRUPTED, UploadState.PENDING, UploadState.UPLOADING -> StatusTone.Warning
                                    UploadState.FAILED -> StatusTone.Error
                                },
                            )
                        }
                        if (file.uploadState != UploadState.UPLOADED) {
                            LinearProgressIndicator(
                                progress = { file.progressFraction },
                                modifier = Modifier.fillMaxWidth(),
                            )
                        }
                        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            if (file.mimeType.startsWith("text/")) {
                                OutlinedButton(
                                    onClick = {
                                        scope.launch {
                                            fileManager.readAuthorizedPreviewText(file.id, FILES_DEFAULT_USER_ID)
                                                .onSuccess { content ->
                                                    previewTitle = file.sanitizedName
                                                    previewText = content
                                                }.onFailure { errorBanner = it.message }
                                        }
                                    },
                                ) { Text("Preview") }
                            }
                            OutlinedButton(
                                onClick = {
                                    scope.launch {
                                        fileManager.createExpiringShareLink(
                                            fileId = file.id,
                                            actorUserId = FILES_DEFAULT_USER_ID,
                                            ttlMs = 3_600_000L,
                                        ).onSuccess { link ->
                                            statusBanner = "Expiring 1h share token (SHA-256 stored only): ${link.oneTimeShareToken}"
                                        }.onFailure { errorBanner = it.message }
                                    }
                                },
                            ) { Text("Share Link") }
                            OutlinedButton(
                                onClick = {
                                    scope.launch {
                                        fileManager.deleteFile(file.id, FILES_DEFAULT_USER_ID)
                                            .onSuccess { statusBanner = "Deleted '${file.sanitizedName}' and purged private storage." }
                                            .onFailure { errorBanner = it.message }
                                    }
                                },
                            ) { Text("Delete") }
                        }
                    }
                }
            }
        }
    }
}
