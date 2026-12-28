package com.orbitdesk.core.design.components

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.Send
import androidx.compose.material.icons.outlined.AttachFile
import androidx.compose.material.icons.outlined.BookmarkBorder
import androidx.compose.material.icons.outlined.ContentCopy
import androidx.compose.material.icons.outlined.Description
import androidx.compose.material.icons.outlined.PushPin
import androidx.compose.material.icons.outlined.Refresh
import androidx.compose.material.icons.outlined.Stop
import androidx.compose.material.icons.outlined.Tune
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.orbitdesk.core.design.theme.LocalOrbitColors
import com.orbitdesk.core.design.theme.LocalOrbitTypography
import com.orbitdesk.core.design.theme.OrbitRadius
import com.orbitdesk.core.design.theme.OrbitSpacing

/**
 * Reusable prompt composer with optional attachment trigger and send/stop button.
 */
@Composable
fun PromptComposer(
    value: String,
    onValueChange: (String) -> Unit,
    onSubmit: () -> Unit,
    modifier: Modifier = Modifier,
    placeholder: String = "Ask anything...",
    isStreaming: Boolean = false,
    onStop: (() -> Unit)? = null,
    attachmentsSupported: Boolean = false,
    onAttachClick: (() -> Unit)? = null,
    enabled: Boolean = true,
) {
    val colors = LocalOrbitColors.current
    val typography = LocalOrbitTypography.current

    GlassSurface(
        modifier = modifier.fillMaxWidth(),
        cornerRadius = OrbitRadius.card,
        contentPadding = PaddingValues(horizontal = OrbitSpacing.sm, vertical = OrbitSpacing.xs),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.Bottom,
            horizontalArrangement = Arrangement.spacedBy(OrbitSpacing.xs),
        ) {
            if (attachmentsSupported && onAttachClick != null) {
                IconButton(
                    onClick = onAttachClick,
                    enabled = enabled && !isStreaming,
                    modifier = Modifier.size(48.dp),
                ) {
                    Icon(
                        imageVector = Icons.Outlined.AttachFile,
                        contentDescription = "Attach file",
                        tint = colors.textSecondary,
                    )
                }
            }
            OutlinedTextField(
                value = value,
                onValueChange = onValueChange,
                modifier = Modifier.weight(1f),
                enabled = enabled,
                placeholder = {
                    Text(
                        text = placeholder,
                        style = typography.body,
                        color = colors.textMuted,
                    )
                },
                maxLines = 4,
                textStyle = typography.body.copy(color = colors.textPrimary),
                colors = OutlinedTextFieldDefaults.colors(
                    focusedBorderColor = Color.Transparent,
                    unfocusedBorderColor = Color.Transparent,
                    disabledBorderColor = Color.Transparent,
                ),
            )
            Box(
                modifier = Modifier
                    .size(48.dp)
                    .clip(CircleShape)
                    .background(colors.primaryActionBrush),
                contentAlignment = Alignment.Center,
            ) {
                IconButton(
                    onClick = if (isStreaming && onStop != null) onStop else onSubmit,
                    enabled = enabled && (isStreaming || value.isNotBlank()),
                ) {
                    Icon(
                        imageVector = if (isStreaming) Icons.Outlined.Stop else Icons.AutoMirrored.Outlined.Send,
                        contentDescription = if (isStreaming) "Stop generation" else "Send prompt",
                        tint = Color.White,
                    )
                }
            }
        }
    }
}

/**
 * Assistant or user message card with copy, save-to-notes, and retry controls.
 */
@Composable
fun ResponseCard(
    authorLabel: String,
    bodyText: String,
    modifier: Modifier = Modifier,
    modelLabel: String? = null,
    isAssistant: Boolean = true,
    statusLabel: String? = null,
    statusTone: StatusTone = StatusTone.Success,
    onCopy: (() -> Unit)? = null,
    onSaveToNotes: (() -> Unit)? = null,
    onRetry: (() -> Unit)? = null,
) {
    val colors = LocalOrbitColors.current
    val typography = LocalOrbitTypography.current

    GlassCard(
        modifier = modifier.fillMaxWidth(),
        cornerRadius = OrbitRadius.card,
        elevated = isAssistant,
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = authorLabel,
                    style = typography.sectionTitle,
                    color = colors.textPrimary,
                )
                if (modelLabel != null) {
                    Text(
                        text = modelLabel,
                        style = typography.numericDiagnostic,
                        color = colors.highlightCyan,
                    )
                }
            }
            if (statusLabel != null) {
                StatusPill(label = statusLabel, tone = statusTone)
            }
        }
        Spacer(modifier = Modifier.height(OrbitSpacing.xxs))
        Text(
            text = bodyText,
            style = typography.body,
            color = colors.textPrimary,
        )
        if (isAssistant && (onCopy != null || onSaveToNotes != null || onRetry != null)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(OrbitSpacing.xs),
            ) {
                if (onCopy != null) {
                    TextButton(onClick = onCopy) {
                        Icon(
                            imageVector = Icons.Outlined.ContentCopy,
                            contentDescription = null,
                            modifier = Modifier.size(16.dp),
                        )
                        Text(" Copy", style = typography.label)
                    }
                }
                if (onSaveToNotes != null) {
                    TextButton(onClick = onSaveToNotes) {
                        Icon(
                            imageVector = Icons.Outlined.BookmarkBorder,
                            contentDescription = null,
                            modifier = Modifier.size(16.dp),
                        )
                        Text(" Save", style = typography.label)
                    }
                }
                if (onRetry != null) {
                    TextButton(onClick = onRetry) {
                        Icon(
                            imageVector = Icons.Outlined.Refresh,
                            contentDescription = null,
                            modifier = Modifier.size(16.dp),
                        )
                        Text(" Retry", style = typography.label)
                    }
                }
            }
        }
    }
}

/**
 * Independent comparison column for 2–4 model Compare results.
 */
@Composable
fun CompareColumn(
    providerKey: String,
    accountLabel: String,
    modelLabel: String,
    statusLabel: String,
    statusTone: StatusTone,
    responseText: String,
    modifier: Modifier = Modifier,
    latencyText: String? = null,
    onCopy: () -> Unit,
    onSaveToNotes: () -> Unit,
) {
    val colors = LocalOrbitColors.current
    val typography = LocalOrbitTypography.current

    GlassCard(
        modifier = modifier.semantics { contentDescription = "Compare result for $accountLabel" },
        cornerRadius = OrbitRadius.card,
        elevated = true,
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(OrbitSpacing.xs),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            ProviderIcon(providerKey = providerKey, size = 34.dp)
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = accountLabel,
                    style = typography.sectionTitle,
                    color = colors.textPrimary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(
                    text = listOfNotNull(modelLabel, latencyText).joinToString(" · "),
                    style = typography.numericDiagnostic,
                    color = colors.textSecondary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
        StatusPill(label = statusLabel, tone = statusTone)
        Text(
            text = responseText,
            style = typography.body,
            color = colors.textPrimary,
        )
        Row(horizontalArrangement = Arrangement.spacedBy(OrbitSpacing.xs)) {
            TextButton(onClick = onCopy) {
                Icon(Icons.Outlined.ContentCopy, contentDescription = null, modifier = Modifier.size(16.dp))
                Text(" Copy", style = typography.label)
            }
            TextButton(onClick = onSaveToNotes) {
                Icon(Icons.Outlined.BookmarkBorder, contentDescription = null, modifier = Modifier.size(16.dp))
                Text(" Save", style = typography.label)
            }
        }
    }
}

/**
 * Note preview card for the offline Notes Library.
 */
@Composable
fun NoteCard(
    title: String,
    preview: String,
    updatedLabel: String,
    tagLabel: String,
    pinned: Boolean,
    modifier: Modifier = Modifier,
    onClick: () -> Unit,
) {
    val colors = LocalOrbitColors.current
    val typography = LocalOrbitTypography.current

    GlassCard(
        modifier = modifier.fillMaxWidth(),
        cornerRadius = OrbitRadius.card,
        onClick = onClick,
        contentDescriptionText = "Note $title, tag $tagLabel",
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(OrbitSpacing.sm),
            verticalAlignment = Alignment.Top,
        ) {
            Box(
                modifier = Modifier
                    .size(40.dp)
                    .clip(RoundedCornerShape(OrbitRadius.control))
                    .background(colors.accentViolet.copy(alpha = 0.18f)),
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    imageVector = Icons.Outlined.Description,
                    contentDescription = null,
                    tint = colors.accentViolet,
                    modifier = Modifier.size(20.dp),
                )
            }
            Column(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        text = title,
                        style = typography.sectionTitle,
                        color = colors.textPrimary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f),
                    )
                    if (pinned) {
                        Icon(
                            imageVector = Icons.Outlined.PushPin,
                            contentDescription = "Pinned",
                            tint = colors.statusAmber,
                            modifier = Modifier.size(16.dp),
                        )
                    }
                }
                Text(
                    text = preview,
                    style = typography.secondary,
                    color = colors.textSecondary,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    Text(text = "#$tagLabel", style = typography.label, color = colors.highlightCyan)
                    Text(text = updatedLabel, style = typography.numericDiagnostic, color = colors.textMuted)
                }
            }
        }
    }
}

/**
 * Prompt template card displaying shortcut, category, and placeholder variable hint.
 */
@Composable
fun PromptTemplateCard(
    title: String,
    description: String,
    category: String,
    shortcut: String,
    modifier: Modifier = Modifier,
    onClick: () -> Unit,
) {
    val colors = LocalOrbitColors.current
    val typography = LocalOrbitTypography.current

    GlassCard(
        modifier = modifier
            .fillMaxWidth()
            .defaultMinSize(minHeight = 84.dp),
        cornerRadius = OrbitRadius.card,
        onClick = onClick,
        contentDescriptionText = "Prompt template $title, category $category",
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(OrbitSpacing.sm),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Box(
                modifier = Modifier
                    .size(40.dp)
                    .clip(RoundedCornerShape(OrbitRadius.control))
                    .background(colors.accentCobalt.copy(alpha = 0.18f)),
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    imageVector = Icons.Outlined.Tune,
                    contentDescription = null,
                    tint = colors.accentCobalt,
                    modifier = Modifier.size(20.dp),
                )
            }
            Column(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        text = title,
                        style = typography.sectionTitle,
                        color = colors.textPrimary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f),
                    )
                    Text(
                        text = "/$shortcut",
                        style = typography.numericDiagnostic,
                        color = colors.highlightCyan,
                    )
                }
                Text(
                    text = description,
                    style = typography.secondary,
                    color = colors.textSecondary,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(
                    text = category,
                    style = typography.label,
                    color = colors.textMuted,
                )
            }
        }
    }
}
