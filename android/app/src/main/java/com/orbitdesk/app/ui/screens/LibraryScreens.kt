package com.orbitdesk.app.ui.screens

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Add
import androidx.compose.material.icons.outlined.Search
import androidx.compose.material3.Button
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import com.orbitdesk.app.ui.OrbitRoute
import com.orbitdesk.core.design.components.EmptyState
import com.orbitdesk.core.design.components.GlassCard
import com.orbitdesk.core.design.components.NoteCard
import com.orbitdesk.core.design.components.PromptTemplateCard
import com.orbitdesk.core.design.theme.LocalOrbitColors
import com.orbitdesk.core.design.theme.LocalOrbitTypography
import com.orbitdesk.core.design.theme.OrbitSpacing

/**
 * Primary Library Tab uniting Notes (Screen 11) and Prompt Library (Screen 12).
 */
@Composable
fun LibraryHubScreen(
    contentPadding: PaddingValues,
    onNavigate: (String) -> Unit,
) {
    val colors = LocalOrbitColors.current
    val typography = LocalOrbitTypography.current
    var activeSegment by rememberSaveable { mutableStateOf(0) }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(contentPadding)
            .padding(horizontal = OrbitSpacing.md, vertical = OrbitSpacing.md),
        verticalArrangement = Arrangement.spacedBy(OrbitSpacing.md),
    ) {
        Text(text = "Library", style = typography.displayHero, color = colors.textPrimary)
        Row(horizontalArrangement = Arrangement.spacedBy(OrbitSpacing.xs)) {
            FilterChip(
                selected = activeSegment == 0,
                onClick = { activeSegment = 0 },
                label = { Text("Notes") },
            )
            FilterChip(
                selected = activeSegment == 1,
                onClick = { activeSegment = 1 },
                label = { Text("Prompt Templates") },
            )
        }

        if (activeSegment == 0) {
            NoteCard(
                title = "OrbitDesk Architecture Notes",
                preview = "Offline Markdown storage and SAF export wire into Room in M3 & M7.",
                updatedLabel = "Shell",
                tagLabel = "Work",
                pinned = true,
                onClick = { onNavigate(OrbitRoute.NOTE_EDITOR) },
            )
            Button(onClick = { onNavigate(OrbitRoute.NOTES) }, modifier = Modifier.fillMaxWidth()) {
                Text("Open Full Notes Workspace")
            }
        } else {
            PromptTemplateCard(
                title = "Code Review & Fix",
                description = "Inspect code with {{language}} and {{focus}} variables.",
                category = "Productivity",
                shortcut = "code",
                onClick = { onNavigate(OrbitRoute.PROMPT_EDITOR) },
            )
            Button(onClick = { onNavigate(OrbitRoute.PROMPTS) }, modifier = Modifier.fillMaxWidth()) {
                Text("Open Full Prompt Library")
            }
        }
    }
}

/**
 * Screen 11a: Notes List.
 */
@Composable
fun NotesScreen(
    contentPadding: PaddingValues,
    onBack: () -> Unit,
    onOpenEditor: () -> Unit,
) {
    val colors = LocalOrbitColors.current
    var query by rememberSaveable { mutableStateOf("") }
    var filter by rememberSaveable { mutableStateOf("All") }
    val filters = listOf("All", "Pinned", "Work", "Personal")

    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(contentPadding),
    ) {
        OrbitSubScreenTopBar(
            title = "Notes",
            onBack = onBack,
            actions = {
                IconButton(onClick = onOpenEditor) {
                    Icon(Icons.Outlined.Add, contentDescription = "Create note", tint = colors.textPrimary)
                }
            },
        )
        Column(
            modifier = Modifier
                .fillMaxSize()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = OrbitSpacing.md, vertical = OrbitSpacing.xs),
            verticalArrangement = Arrangement.spacedBy(OrbitSpacing.sm),
        ) {
            OutlinedTextField(
                value = query,
                onValueChange = { query = it },
                modifier = Modifier.fillMaxWidth(),
                placeholder = { Text("Search offline notes...") },
                leadingIcon = { Icon(Icons.Outlined.Search, contentDescription = null) },
                singleLine = true,
            )
            Row(horizontalArrangement = Arrangement.spacedBy(OrbitSpacing.xs)) {
                filters.forEach { item ->
                    FilterChip(
                        selected = filter == item,
                        onClick = { filter = item },
                        label = { Text(item) },
                    )
                }
            }
            EmptyState(
                title = "Offline Markdown Notebook Ready",
                description = "Room persistence, tags, pinning, and SAF Markdown import/export activate in M3 & M7.",
                actionLabel = "Open Note Editor",
                onAction = onOpenEditor,
            )
        }
    }
}

/**
 * Screen 11b: Note Editor.
 */
@Composable
fun NoteEditorScreen(
    contentPadding: PaddingValues,
    onBack: () -> Unit,
) {
    val colors = LocalOrbitColors.current
    val typography = LocalOrbitTypography.current
    var title by rememberSaveable { mutableStateOf("") }
    var body by rememberSaveable { mutableStateOf("") }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(contentPadding),
    ) {
        OrbitSubScreenTopBar(title = "Note Editor", onBack = onBack)
        Column(
            modifier = Modifier
                .fillMaxSize()
                .verticalScroll(rememberScrollState())
                .padding(OrbitSpacing.md),
            verticalArrangement = Arrangement.spacedBy(OrbitSpacing.sm),
        ) {
            OutlinedTextField(
                value = title,
                onValueChange = { title = it },
                modifier = Modifier.fillMaxWidth(),
                label = { Text("Note Title") },
                singleLine = true,
            )
            OutlinedTextField(
                value = body,
                onValueChange = { body = it },
                modifier = Modifier.fillMaxWidth(),
                label = { Text("Markdown Content") },
                minLines = 8,
            )
            Text(
                text = "Local Room save and SAF export wire in M3 & M7.",
                style = typography.secondary,
                color = colors.textSecondary,
            )
            Button(
                onClick = onBack,
                enabled = title.isNotBlank() || body.isNotBlank(),
                modifier = Modifier.fillMaxWidth(),
            ) {
                Text("Done")
            }
        }
    }
}

/**
 * Screen 12a: Prompt Template Library.
 */
@Composable
fun PromptLibraryScreen(
    contentPadding: PaddingValues,
    onBack: () -> Unit,
    onOpenEditor: () -> Unit,
) {
    val colors = LocalOrbitColors.current
    var filter by rememberSaveable { mutableStateOf("All") }
    val categories = listOf("All", "Creative", "Productivity", "Code")

    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(contentPadding),
    ) {
        OrbitSubScreenTopBar(
            title = "Prompt Library",
            onBack = onBack,
            actions = {
                IconButton(onClick = onOpenEditor) {
                    Icon(Icons.Outlined.Add, contentDescription = "Create template", tint = colors.textPrimary)
                }
            },
        )
        Column(
            modifier = Modifier
                .fillMaxSize()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = OrbitSpacing.md, vertical = OrbitSpacing.xs),
            verticalArrangement = Arrangement.spacedBy(OrbitSpacing.sm),
        ) {
            Row(horizontalArrangement = Arrangement.spacedBy(OrbitSpacing.xs)) {
                categories.forEach { cat ->
                    FilterChip(
                        selected = filter == cat,
                        onClick = { filter = cat },
                        label = { Text(cat) },
                    )
                }
            }
            PromptTemplateCard(
                title = "Summarize Key Points",
                description = "Extract action items and decisions from {{source}}.",
                category = "Productivity",
                shortcut = "sum",
                onClick = onOpenEditor,
            )
            PromptTemplateCard(
                title = "Code Review & Fix",
                description = "Audit {{language}} code for correctness, security, and edge cases.",
                category = "Code",
                shortcut = "code",
                onClick = onOpenEditor,
            )
            OutlinedButton(onClick = onOpenEditor, modifier = Modifier.fillMaxWidth()) {
                Text("Create Custom Template")
            }
        }
    }
}

/**
 * Screen 12b: Prompt Template Editor.
 */
@Composable
fun PromptEditorScreen(
    contentPadding: PaddingValues,
    onBack: () -> Unit,
) {
    val colors = LocalOrbitColors.current
    val typography = LocalOrbitTypography.current
    var name by rememberSaveable { mutableStateOf("") }
    var shortcut by rememberSaveable { mutableStateOf("") }
    var templateBody by rememberSaveable { mutableStateOf("") }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(contentPadding),
    ) {
        OrbitSubScreenTopBar(title = "Prompt Editor", onBack = onBack)
        Column(
            modifier = Modifier
                .fillMaxSize()
                .verticalScroll(rememberScrollState())
                .padding(OrbitSpacing.md),
            verticalArrangement = Arrangement.spacedBy(OrbitSpacing.sm),
        ) {
            OutlinedTextField(
                value = name,
                onValueChange = { name = it },
                modifier = Modifier.fillMaxWidth(),
                label = { Text("Template Name") },
                singleLine = true,
            )
            OutlinedTextField(
                value = shortcut,
                onValueChange = { shortcut = it },
                modifier = Modifier.fillMaxWidth(),
                label = { Text("Shortcut (e.g. sum)") },
                singleLine = true,
            )
            OutlinedTextField(
                value = templateBody,
                onValueChange = { templateBody = it },
                modifier = Modifier.fillMaxWidth(),
                label = { Text("Prompt Body (supports {{variables}})") },
                minLines = 6,
            )
            GlassCard {
                Text(
                    text = "Offline Room storage & SAF JSON import/export activate in M7.",
                    style = typography.secondary,
                    color = colors.textSecondary,
                )
            }
            Button(
                onClick = onBack,
                enabled = name.isNotBlank() && templateBody.isNotBlank(),
                modifier = Modifier.fillMaxWidth(),
            ) {
                Text("Save Shell Draft")
            }
        }
    }
}
