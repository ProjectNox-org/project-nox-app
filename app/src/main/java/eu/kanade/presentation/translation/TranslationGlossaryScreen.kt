package eu.kanade.presentation.translation

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Delete
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import cafe.adriel.voyager.navigator.LocalNavigator
import cafe.adriel.voyager.navigator.currentOrThrow
import eu.kanade.domain.ui.UiPreferences
import eu.kanade.domain.ui.model.AppBackgroundStyle
import eu.kanade.presentation.components.AppBar
import eu.kanade.presentation.theme.background.LocalNoxBackgroundActive
import eu.kanade.presentation.theme.background.NoxAppBackground
import eu.kanade.presentation.util.Screen
import tachiyomi.presentation.core.util.collectAsState as collectPrefAsState
import uy.kohesive.injekt.Injekt
import uy.kohesive.injekt.api.get
import eu.kanade.translation.memory.AiGlossaryGenerator
import eu.kanade.translation.memory.AiGlossaryResult
import eu.kanade.translation.memory.GlossaryCategory
import eu.kanade.translation.memory.GlossaryPresetType
import eu.kanade.translation.memory.GlossaryPresets
import eu.kanade.translation.memory.GlossarySaveResult
import eu.kanade.translation.memory.LearnedGlossaryFile
import eu.kanade.translation.memory.LearnedGlossaryStore
import eu.kanade.translation.memory.TranslationGlossaryManager
import eu.kanade.translation.memory.TranslationMemoryEntry
import eu.kanade.translation.memory.TranslationMemoryEntryType
import eu.kanade.translation.translator.ComicTranslationContext
import kotlinx.coroutines.launch
import tachiyomi.core.common.i18n.stringResource
import tachiyomi.i18n.MR
import tachiyomi.i18n.action_apply
import tachiyomi.i18n.action_cancel
import tachiyomi.i18n.action_clear
import tachiyomi.i18n.action_webview_back
import tachiyomi.i18n.at.ATMR
import tachiyomi.i18n.at.translation_glossary_add_multiple
import tachiyomi.i18n.at.translation_glossary_add_multiple_description
import tachiyomi.i18n.at.translation_glossary_add_multiple_hint
import tachiyomi.i18n.at.translation_glossary_add_multiple_title
import tachiyomi.i18n.at.translation_glossary_bulk_none
import tachiyomi.i18n.at.translation_glossary_bulk_saved
import tachiyomi.i18n.at.translation_glossary_bulk_saved_skipped
import tachiyomi.i18n.at.translation_glossary_clear_confirm_text
import tachiyomi.i18n.at.translation_glossary_clear_confirm_title
import tachiyomi.i18n.at.translation_glossary_cleared
import tachiyomi.i18n.at.translation_glossary_description
import tachiyomi.i18n.at.translation_glossary_empty
import tachiyomi.i18n.at.translation_glossary_learned_corrections
import tachiyomi.i18n.at.translation_glossary_original_text
import tachiyomi.i18n.at.translation_glossary_preferred_translation
import tachiyomi.i18n.at.translation_glossary_protect_summary
import tachiyomi.i18n.at.translation_glossary_protected_suffix
import tachiyomi.i18n.at.translation_glossary_remove_term
import tachiyomi.i18n.at.translation_glossary_result_created
import tachiyomi.i18n.at.translation_glossary_result_invalid_source
import tachiyomi.i18n.at.translation_glossary_result_invalid_target
import tachiyomi.i18n.at.translation_glossary_result_same_text
import tachiyomi.i18n.at.translation_glossary_result_updated
import tachiyomi.i18n.at.translation_glossary_save_list
import tachiyomi.i18n.at.translation_glossary_save_term
import tachiyomi.i18n.at.translation_glossary_term_removed
import tachiyomi.i18n.at.translation_glossary_terms_list
import tachiyomi.i18n.at.translation_glossary_title
import tachiyomi.i18n.at.translation_glossary_type_label
import tachiyomi.i18n.at.translation_glossary_type_manual_correction
import tachiyomi.i18n.at.translation_glossary_type_name
import tachiyomi.i18n.at.translation_glossary_type_technique
import tachiyomi.i18n.at.translation_glossary_type_term
import tachiyomi.i18n.at.translation_glossary_type_title
import tachiyomi.presentation.core.i18n.stringResource
import tachiyomi.i18n.at.glossary_learned_clear_all
import tachiyomi.i18n.at.glossary_learned_clear_manga
import tachiyomi.i18n.at.glossary_learned_empty
import tachiyomi.i18n.at.glossary_learned_section_sub
import tachiyomi.i18n.at.glossary_learned_section_title
import tachiyomi.i18n.glossary_ai_desc
import tachiyomi.i18n.glossary_ai_generate_action
import tachiyomi.i18n.glossary_ai_generated
import tachiyomi.i18n.glossary_ai_generating
import tachiyomi.i18n.glossary_ai_missing_key
import tachiyomi.i18n.glossary_ai_title
import tachiyomi.i18n.glossary_genre_auto_filtered
import tachiyomi.i18n.glossary_genre_picker_hint
import tachiyomi.i18n.glossary_preset_applied
import tachiyomi.i18n.glossary_preset_confirm
import tachiyomi.i18n.glossary_smart_applied
import tachiyomi.i18n.glossary_terms_manga
import tachiyomi.i18n.glossary_terms_manhwa
import tachiyomi.i18n.glossary_work_terms_title
import tachiyomi.i18n.media_type_manga

class TranslationGlossaryScreen(
    private val mangaTitle: String,
    private val mangaDescription: String = "",
    private val mangaGenresText: String = "",
) : Screen() {

    @OptIn(ExperimentalMaterial3Api::class)
    @Composable
    override fun Content() {
        val navigator = LocalNavigator.currentOrThrow
        val context = LocalContext.current
        val coroutineScope = rememberCoroutineScope()
        val translationContext = remember(mangaTitle) {
            ComicTranslationContext(mangaTitle = mangaTitle, chapterName = "")
        }
        var entries by remember { mutableStateOf(TranslationGlossaryManager.list(translationContext)) }
        var source by remember { mutableStateOf("") }
        var target by remember { mutableStateOf("") }
        var message by remember { mutableStateOf<String?>(null) }
        var showClearDialog by remember { mutableStateOf(false) }
        var showClearLearnedAllDialog by remember { mutableStateOf(false) }
        var showBulkDialog by remember { mutableStateOf(false) }
        var showSmartFilterDialog by remember { mutableStateOf(false) }
        var showAiConfirmDialog by remember { mutableStateOf(false) }
        var isGeneratingAi by remember { mutableStateOf(false) }
        var selectedPreset by remember { mutableStateOf<GlossaryPresetType?>(null) }
        var entryType by remember { mutableStateOf(TranslationMemoryEntryType.TERM) }
        var isProtected by remember { mutableStateOf(false) }
        var learnedCorrectionCount by remember {
            mutableStateOf(TranslationGlossaryManager.learnedCorrectionCount(translationContext))
        }
        var learnedFiles by remember {
            mutableStateOf(
                LearnedGlossaryStore.listAllFiles().filter {
                    it.mangaTitle.equals(mangaTitle.trim(), ignoreCase = true)
                },
            )
        }
        var totalLearnedLibraries by remember {
            mutableStateOf(LearnedGlossaryStore.listAllFiles().sumOf { it.terms.size })
        }

        fun refresh() {
            entries = TranslationGlossaryManager.list(translationContext)
            learnedCorrectionCount = TranslationGlossaryManager.learnedCorrectionCount(translationContext)
            val allLearned = LearnedGlossaryStore.listAllFiles()
            learnedFiles = allLearned.filter {
                it.mangaTitle.equals(mangaTitle.trim(), ignoreCase = true)
            }
            totalLearnedLibraries = allLearned.sumOf { it.terms.size }
        }

        val scrollBehavior = TopAppBarDefaults.pinnedScrollBehavior()
        val parentBgActive = LocalNoxBackgroundActive.current
        val uiPreferences = remember { Injekt.get<UiPreferences>() }
        val backgroundStyle by uiPreferences.appBackgroundStyle.collectPrefAsState()
        val isBackgroundActive = parentBgActive || backgroundStyle != AppBackgroundStyle.NONE
        val body: @Composable () -> Unit = {
        Scaffold(
            containerColor = if (isBackgroundActive) Color.Transparent else MaterialTheme.colorScheme.background,
            topBar = {
                AppBar(
                    title = stringResource(ATMR.strings.translation_glossary_title),
                    navigateUp = navigator::pop,
                    scrollBehavior = scrollBehavior,
                    backgroundColor = if (isBackgroundActive) Color.Transparent else null,
                    actions = {
                        if (entries.isNotEmpty()) {
                            TextButton(onClick = { showClearDialog = true }) {
                                Text(stringResource(MR.strings.action_clear))
                            }
                        }
                    },
                )
            },
        ) { contentPadding ->
            LazyColumn(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(contentPadding)
                    .padding(horizontal = 16.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                item {
                    Column {
                        Text(
                            text = mangaTitle,
                            style = MaterialTheme.typography.titleMedium,
                            modifier = Modifier.padding(top = 12.dp, bottom = 4.dp),
                        )
                        Text(
                            text = stringResource(ATMR.strings.translation_glossary_description),
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.padding(bottom = 12.dp),
                        )
                        if (learnedCorrectionCount > 0) {
                            Text(
                                text = stringResource(
                                    ATMR.strings.translation_glossary_learned_corrections,
                                    learnedCorrectionCount,
                                ),
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.primary,
                                modifier = Modifier.padding(bottom = 10.dp),
                            )
                        }

                        GlossaryTypeSelector(
                            selected = entryType,
                            onSelected = {
                                entryType = it
                                if (it == TranslationMemoryEntryType.NAME) isProtected = true
                            },
                        )
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            Checkbox(
                                checked = isProtected,
                                onCheckedChange = { isProtected = it },
                            )
                            Text(
                                text = stringResource(ATMR.strings.translation_glossary_protect_summary),
                                style = MaterialTheme.typography.bodySmall,
                            )
                        }

                        OutlinedTextField(
                            value = source,
                            onValueChange = { source = it },
                            label = { Text(stringResource(ATMR.strings.translation_glossary_original_text)) },
                            singleLine = true,
                            modifier = Modifier.fillMaxWidth(),
                        )
                        OutlinedTextField(
                            value = target,
                            onValueChange = { target = it },
                            label = { Text(stringResource(ATMR.strings.translation_glossary_preferred_translation)) },
                            singleLine = true,
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(top = 8.dp),
                        )
                        Row(
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            modifier = Modifier.padding(top = 10.dp, bottom = 6.dp),
                        ) {
                            Button(
                                onClick = {
                                    val (msg, isSuccess) = when (
                                        TranslationGlossaryManager.save(
                                            context = translationContext,
                                            source = source,
                                            target = target,
                                            type = entryType,
                                            isProtected = isProtected,
                                        )
                                    ) {
                                        GlossarySaveResult.CREATED -> context.stringResource(
                                            ATMR.strings.translation_glossary_result_created,
                                        ) to
                                            true
                                        GlossarySaveResult.UPDATED -> context.stringResource(
                                            ATMR.strings.translation_glossary_result_updated,
                                        ) to
                                            true
                                        GlossarySaveResult.INVALID_SOURCE -> context.stringResource(
                                            ATMR.strings.translation_glossary_result_invalid_source,
                                        ) to
                                            false
                                        GlossarySaveResult.INVALID_TARGET -> context.stringResource(
                                            ATMR.strings.translation_glossary_result_invalid_target,
                                        ) to
                                            false
                                        GlossarySaveResult.SAME_TEXT -> context.stringResource(
                                            ATMR.strings.translation_glossary_result_same_text,
                                        ) to
                                            false
                                    }
                                    message = msg
                                    if (isSuccess) {
                                        source = ""
                                        target = ""
                                        refresh()
                                    }
                                },
                            ) {
                                Text(stringResource(ATMR.strings.translation_glossary_save_term))
                            }
                            TextButton(onClick = { showBulkDialog = true }) {
                                Text(stringResource(ATMR.strings.translation_glossary_add_multiple))
                            }
                        }
                        Row(
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(bottom = 6.dp),
                        ) {
                            FilledTonalButton(
                                onClick = { showAiConfirmDialog = true },
                                enabled = !isGeneratingAi,
                                modifier = Modifier.weight(1f),
                            ) {
                                if (isGeneratingAi) {
                                    CircularProgressIndicator(
                                        modifier = Modifier.size(16.dp),
                                        strokeWidth = 2.dp,
                                    )
                                    Spacer(modifier = Modifier.width(6.dp))
                                    Text("Gerando…")
                                } else {
                                    Text("✨ Gerar com IA")
                                }
                            }
                            FilledTonalButton(
                                onClick = { showSmartFilterDialog = true },
                                enabled = !isGeneratingAi,
                                modifier = Modifier.weight(1f),
                            ) {
                                Text("🎯 Termos da Obra")
                            }
                        }
                        Row(
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(bottom = 8.dp),
                        ) {
                            OutlinedButton(
                                onClick = { selectedPreset = GlossaryPresetType.MANHWA },
                                enabled = !isGeneratingAi,
                                modifier = Modifier.weight(1f),
                            ) {
                                Text(stringResource(MR.strings.glossary_terms_manhwa))
                            }
                            OutlinedButton(
                                onClick = { selectedPreset = GlossaryPresetType.MANGA },
                                enabled = !isGeneratingAi,
                                modifier = Modifier.weight(1f),
                            ) {
                                Text(stringResource(MR.strings.glossary_terms_manga))
                            }
                        }
                        message?.let {
                            Text(
                                text = it,
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.primary,
                                modifier = Modifier.padding(bottom = 6.dp),
                            )
                        }
                    }
                }

                if (entries.isEmpty()) {
                    item {
                        Text(
                            text = stringResource(ATMR.strings.translation_glossary_empty),
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.padding(top = 16.dp),
                        )
                    }
                } else {
                    items(entries, key = TranslationMemoryEntry::source) { entry ->
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(vertical = 6.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Column(modifier = Modifier.weight(1f)) {
                                Text(entry.source, style = MaterialTheme.typography.bodyLarge)
                                Text(
                                    text = entry.type.displayLabel(entry.isProtected),
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.primary,
                                )
                                Text(
                                    text = entry.target,
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                            IconButton(
                                onClick = {
                                    TranslationGlossaryManager.remove(translationContext, entry.source)
                                    refresh()
                                    message = context.stringResource(ATMR.strings.translation_glossary_term_removed)
                                },
                            ) {
                                Icon(
                                    imageVector = Icons.Outlined.Delete,
                                    contentDescription = stringResource(ATMR.strings.translation_glossary_remove_term),
                                )
                            }
                        }
                    }
                }
                item {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(top = 16.dp, bottom = 20.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Text(
                            text = stringResource(ATMR.strings.glossary_learned_section_title),
                            style = MaterialTheme.typography.titleMedium,
                        )
                        Text(
                            text = stringResource(ATMR.strings.glossary_learned_section_sub),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        Row(
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            if (learnedFiles.isNotEmpty()) {
                                OutlinedButton(
                                    onClick = {
                                        learnedFiles.forEach { f ->
                                            LearnedGlossaryStore.clearManga(f.mangaTitle, f.sourceLanguage, f.targetLanguage)
                                        }
                                        refresh()
                                        message = context.stringResource(ATMR.strings.translation_glossary_cleared)
                                    },
                                    modifier = Modifier.weight(1f),
                                ) {
                                    Text(stringResource(ATMR.strings.glossary_learned_clear_manga))
                                }
                            }
                            if (totalLearnedLibraries > 0) {
                                OutlinedButton(
                                    onClick = { showClearLearnedAllDialog = true },
                                    modifier = Modifier.weight(1f),
                                ) {
                                    Text(stringResource(ATMR.strings.glossary_learned_clear_all))
                                }
                            }
                        }
                        if (learnedFiles.isEmpty()) {
                            Text(
                                text = stringResource(ATMR.strings.glossary_learned_empty),
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        } else {
                            learnedFiles.forEach { file: LearnedGlossaryFile ->
                                Text(
                                    text = "${file.sourceLanguage} → ${file.targetLanguage} (${file.terms.size})",
                                    style = MaterialTheme.typography.labelMedium,
                                    color = MaterialTheme.colorScheme.primary,
                                    modifier = Modifier.padding(top = 4.dp),
                                )
                                file.terms.forEach { learnedTerm ->
                                    Row(
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .padding(vertical = 4.dp),
                                        verticalAlignment = Alignment.CenterVertically,
                                    ) {
                                        Column(modifier = Modifier.weight(1f)) {
                                            Text(learnedTerm.src, style = MaterialTheme.typography.bodyMedium)
                                            Text(
                                                text = "${learnedTerm.dst} • ${learnedTerm.origin}",
                                                style = MaterialTheme.typography.bodySmall,
                                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                            )
                                        }
                                        IconButton(
                                            onClick = {
                                                LearnedGlossaryStore.removeTerm(
                                                    mangaTitle = file.mangaTitle,
                                                    sourceLanguage = file.sourceLanguage,
                                                    targetLanguage = file.targetLanguage,
                                                    termSource = learnedTerm.src,
                                                )
                                                refresh()
                                                message = context.stringResource(ATMR.strings.translation_glossary_term_removed)
                                            },
                                        ) {
                                            Icon(
                                                imageVector = Icons.Outlined.Delete,
                                                contentDescription = stringResource(ATMR.strings.translation_glossary_remove_term),
                                            )
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }

        if (showClearDialog) {
            AlertDialog(
                onDismissRequest = { showClearDialog = false },
                title = { Text(stringResource(ATMR.strings.translation_glossary_clear_confirm_title)) },
                text = { Text(stringResource(ATMR.strings.translation_glossary_clear_confirm_text)) },
                confirmButton = {
                    TextButton(
                        onClick = {
                            TranslationGlossaryManager.clear(translationContext)
                            refresh()
                            showClearDialog = false
                            message = context.stringResource(ATMR.strings.translation_glossary_cleared)
                        },
                    ) {
                        Text(stringResource(MR.strings.action_clear))
                    }
                },
                dismissButton = {
                    TextButton(onClick = { showClearDialog = false }) {
                        Text(stringResource(MR.strings.action_cancel))
                    }
                },
            )
        }

        if (showBulkDialog) {
            BulkGlossaryDialog(
                type = entryType,
                isProtected = isProtected,
                onDismiss = { showBulkDialog = false },
                onSave = { bulkText ->
                    val result = TranslationGlossaryManager.saveMany(
                        context = translationContext,
                        text = bulkText,
                        type = entryType,
                        isProtected = isProtected,
                    )
                    refresh()
                    showBulkDialog = false
                    message = when {
                        result.saved == 0 -> context.stringResource(ATMR.strings.translation_glossary_bulk_none)
                        result.skipped > 0 -> context.stringResource(
                            ATMR.strings.translation_glossary_bulk_saved_skipped,
                            result.saved,
                            result.skipped,
                        )
                        else -> context.stringResource(ATMR.strings.translation_glossary_bulk_saved, result.saved)
                    }
                },
            )
        }

        selectedPreset?.let { preset ->
            val presetName = when (preset) {
                GlossaryPresetType.MANHWA -> stringResource(MR.strings.glossary_terms_manhwa)
                GlossaryPresetType.MANGA -> stringResource(MR.strings.glossary_terms_manga)
            }
            val presetCount = GlossaryPresets.getEntries(preset).size
            AlertDialog(
                onDismissRequest = { selectedPreset = null },
                title = { Text(presetName) },
                text = {
                    Text(
                        stringResource(MR.strings.glossary_preset_confirm, presetCount, presetName),
                    )
                },
                confirmButton = {
                    TextButton(
                        onClick = {
                            val count = TranslationGlossaryManager.applyPreset(translationContext, preset)
                            refresh()
                            selectedPreset = null
                            message = context.stringResource(MR.strings.glossary_preset_applied, count, presetName)
                        },
                    ) {
                        Text(stringResource(MR.strings.action_apply))
                    }
                },
                dismissButton = {
                    TextButton(onClick = { selectedPreset = null }) {
                        Text(stringResource(MR.strings.action_cancel))
                    }
                },
            )
        }

        if (showSmartFilterDialog) {
            SmartWorkGlossaryDialog(
                mangaTitle = mangaTitle,
                mangaGenresText = mangaGenresText,
                mangaDescription = mangaDescription,
                onDismiss = { showSmartFilterDialog = false },
                onApply = { categories ->
                    val count = TranslationGlossaryManager.applyCategories(translationContext, categories)
                    refresh()
                    showSmartFilterDialog = false
                    message = context.stringResource(MR.strings.glossary_smart_applied, count)
                },
            )
        }

        if (showClearLearnedAllDialog) {
            AlertDialog(
                onDismissRequest = { showClearLearnedAllDialog = false },
                title = { Text(stringResource(ATMR.strings.glossary_learned_clear_all)) },
                text = { Text(stringResource(ATMR.strings.translation_glossary_clear_confirm_text)) },
                confirmButton = {
                    TextButton(
                        onClick = {
                            LearnedGlossaryStore.clearAll()
                            refresh()
                            showClearLearnedAllDialog = false
                            message = context.stringResource(ATMR.strings.translation_glossary_cleared)
                        },
                    ) {
                        Text(stringResource(MR.strings.action_clear))
                    }
                },
                dismissButton = {
                    TextButton(onClick = { showClearLearnedAllDialog = false }) {
                        Text(stringResource(MR.strings.action_cancel))
                    }
                },
            )
        }

        if (showAiConfirmDialog) {
            AlertDialog(
                onDismissRequest = { showAiConfirmDialog = false },
                title = { Text(stringResource(MR.strings.glossary_ai_title)) },
                text = {
                    Text(
                        stringResource(MR.strings.glossary_ai_desc, mangaTitle),
                    )
                },
                confirmButton = {
                    TextButton(
                        onClick = {
                            showAiConfirmDialog = false
                            isGeneratingAi = true
                            message = context.stringResource(MR.strings.glossary_ai_generating, mangaTitle)
                            coroutineScope.launch {
                                val result = try {
                                    AiGlossaryGenerator.generateAndApply(
                                        context = translationContext,
                                        mangaTitle = mangaTitle,
                                        mangaGenresText = mangaGenresText,
                                        mangaDescription = mangaDescription,
                                    )
                                } finally {
                                    isGeneratingAi = false
                                }
                                when (result) {
                                    is AiGlossaryResult.Success -> {
                                        refresh()
                                        message = context.stringResource(
                                            MR.strings.glossary_ai_generated,
                                            result.addedCount,
                                            result.providerLabel,
                                            result.modelName,
                                        )
                                    }
                                    AiGlossaryResult.MissingApiKey -> {
                                        message = context.stringResource(MR.strings.glossary_ai_missing_key)
                                    }
                                    is AiGlossaryResult.Failure -> {
                                        message = result.reason
                                    }
                                }
                            }
                        },
                    ) {
                        Text(stringResource(MR.strings.glossary_ai_generate_action))
                    }
                },
                dismissButton = {
                    TextButton(onClick = { showAiConfirmDialog = false }) {
                        Text(stringResource(MR.strings.action_cancel))
                    }
                },
            )
        }
        }

        if (parentBgActive) {
            body()
        } else {
            CompositionLocalProvider(LocalNoxBackgroundActive provides isBackgroundActive) {
                NoxAppBackground(
                    modifier = Modifier.fillMaxSize(),
                    animationsOverride = if (navigator.lastItem != this) false else null,
                ) {
                    body()
                }
            }
        }
    }
}

@Composable
private fun SmartWorkGlossaryDialog(
    mangaTitle: String,
    mangaGenresText: String,
    mangaDescription: String,
    onDismiss: () -> Unit,
    onApply: (Set<GlossaryCategory>) -> Unit,
) {
    val initialRec = remember(mangaTitle, mangaGenresText, mangaDescription) {
        GlossaryPresets.recommendForWork(
            title = mangaTitle,
            genresText = mangaGenresText,
            description = mangaDescription,
        )
    }
    var activeType by remember { mutableStateOf(initialRec.detectedType) }
    var selectedCategories by remember { mutableStateOf(initialRec.matchedCategories) }

    val availableCategories = remember(activeType) { GlossaryPresets.getCategories(activeType) }
    val selectedEntriesCount = remember(selectedCategories) {
        GlossaryPresets.getEntriesForCategories(selectedCategories).size
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(MR.strings.glossary_work_terms_title)) },
        text = {
            Column(
                modifier = Modifier.verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                Text(
                    text = if (initialRec.usedFallbackAll) {
                        stringResource(MR.strings.glossary_genre_picker_hint)
                    } else {
                        stringResource(MR.strings.glossary_genre_auto_filtered)
                    },
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    FilterChip(
                        selected = activeType == GlossaryPresetType.MANHWA,
                        onClick = {
                            activeType = GlossaryPresetType.MANHWA
                            selectedCategories = GlossaryPresets.recommendForWork(
                                title = mangaTitle,
                                genresText = mangaGenresText,
                                description = mangaDescription,
                                forcedType = GlossaryPresetType.MANHWA,
                            ).matchedCategories
                        },
                        label = { Text("Manhwa") },
                    )
                    FilterChip(
                        selected = activeType == GlossaryPresetType.MANGA,
                        onClick = {
                            activeType = GlossaryPresetType.MANGA
                            selectedCategories = GlossaryPresets.recommendForWork(
                                title = mangaTitle,
                                genresText = mangaGenresText,
                                description = mangaDescription,
                                forcedType = GlossaryPresetType.MANGA,
                            ).matchedCategories
                        },
                        label = { Text(stringResource(MR.strings.media_type_manga)) },
                    )
                }
                availableCategories.forEach { category ->
                    val checked = category in selectedCategories
                    val catCount = GlossaryPresets.getEntriesForCategory(category).size
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable {
                                selectedCategories = if (checked) {
                                    selectedCategories - category
                                } else {
                                    selectedCategories + category
                                }
                            },
                    ) {
                        Checkbox(
                            checked = checked,
                            onCheckedChange = { isChecked ->
                                selectedCategories = if (isChecked) {
                                    selectedCategories + category
                                } else {
                                    selectedCategories - category
                                }
                            },
                        )
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = category.label,
                                style = MaterialTheme.typography.bodyMedium,
                            )
                            Text(
                                text = "$catCount termos",
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }
                }
            }
        },
        confirmButton = {
            TextButton(
                enabled = selectedEntriesCount > 0,
                onClick = { onApply(selectedCategories) },
            ) {
                Text("${stringResource(MR.strings.action_apply)} ($selectedEntriesCount)")
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text(stringResource(MR.strings.action_cancel))
            }
        },
    )
}

@Composable
private fun GlossaryTypeSelector(
    selected: TranslationMemoryEntryType,
    onSelected: (TranslationMemoryEntryType) -> Unit,
) {
    Text(stringResource(ATMR.strings.translation_glossary_type_label), style = MaterialTheme.typography.labelLarge)
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            GlossaryTypeChip(
                TranslationMemoryEntryType.TERM,
                stringResource(ATMR.strings.translation_glossary_type_term),
                selected,
                onSelected,
            )
            GlossaryTypeChip(
                TranslationMemoryEntryType.NAME,
                stringResource(ATMR.strings.translation_glossary_type_name),
                selected,
                onSelected,
            )
        }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            GlossaryTypeChip(
                TranslationMemoryEntryType.TITLE,
                stringResource(ATMR.strings.translation_glossary_type_title),
                selected,
                onSelected,
            )
            GlossaryTypeChip(
                TranslationMemoryEntryType.TECHNIQUE,
                stringResource(ATMR.strings.translation_glossary_type_technique),
                selected,
                onSelected,
            )
        }
    }
}

@Composable
private fun GlossaryTypeChip(
    type: TranslationMemoryEntryType,
    label: String,
    selected: TranslationMemoryEntryType,
    onSelected: (TranslationMemoryEntryType) -> Unit,
) {
    FilterChip(
        selected = selected == type,
        onClick = { onSelected(type) },
        label = { Text(label) },
    )
}

@Composable
private fun BulkGlossaryDialog(
    type: TranslationMemoryEntryType,
    isProtected: Boolean,
    onDismiss: () -> Unit,
    onSave: (String) -> Unit,
) {
    var text by remember { mutableStateOf("") }
    val protectedNameHint = if (type == TranslationMemoryEntryType.NAME && isProtected) {
        stringResource(ATMR.strings.translation_glossary_add_multiple_hint)
    } else {
        ""
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(ATMR.strings.translation_glossary_add_multiple_title)) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(stringResource(ATMR.strings.translation_glossary_add_multiple_description, protectedNameHint))
                OutlinedTextField(
                    value = text,
                    onValueChange = { text = it },
                    label = { Text(stringResource(ATMR.strings.translation_glossary_terms_list)) },
                    placeholder = { Text("Shadow Monarch => Monarca das Sombras") },
                    minLines = 6,
                    maxLines = 12,
                    modifier = Modifier.fillMaxWidth(),
                )
            }
        },
        confirmButton = {
            TextButton(
                enabled = text.isNotBlank(),
                onClick = { onSave(text) },
            ) {
                Text(stringResource(ATMR.strings.translation_glossary_save_list))
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text(stringResource(MR.strings.action_cancel))
            }
        },
    )
}

@Composable
private fun TranslationMemoryEntryType.displayLabel(isProtected: Boolean): String {
    val label = when (this) {
        TranslationMemoryEntryType.TERM -> stringResource(ATMR.strings.translation_glossary_type_term)
        TranslationMemoryEntryType.NAME -> stringResource(ATMR.strings.translation_glossary_type_name)
        TranslationMemoryEntryType.TITLE -> stringResource(ATMR.strings.translation_glossary_type_title)
        TranslationMemoryEntryType.TECHNIQUE -> stringResource(ATMR.strings.translation_glossary_type_technique)
        TranslationMemoryEntryType.MANUAL_CORRECTION -> stringResource(
            ATMR.strings.translation_glossary_type_manual_correction,
        )
    }
    return if (isProtected) stringResource(ATMR.strings.translation_glossary_protected_suffix, label) else label
}
