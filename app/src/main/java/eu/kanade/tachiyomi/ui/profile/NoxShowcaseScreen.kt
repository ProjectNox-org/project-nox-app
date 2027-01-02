package eu.kanade.tachiyomi.ui.profile

import android.content.Intent
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.EmojiEvents
import androidx.compose.material.icons.filled.LocalFireDepartment
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.PhotoCamera
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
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
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.ColorMatrix
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import cafe.adriel.voyager.navigator.LocalNavigator
import cafe.adriel.voyager.navigator.currentOrThrow
import coil3.compose.AsyncImage
import coil3.request.ImageRequest
import coil3.request.crossfade
import eu.kanade.domain.gamification.AchievementCategory
import eu.kanade.domain.gamification.AchievementDef
import eu.kanade.domain.gamification.NoxGamificationManager
import eu.kanade.domain.ui.UiPreferences
import eu.kanade.domain.ui.model.AppBackgroundStyle
import eu.kanade.presentation.theme.background.LocalNoxBackgroundActive
import eu.kanade.presentation.theme.background.NoxAppBackground
import eu.kanade.presentation.more.profile.LocalProfileClock
import eu.kanade.presentation.more.profile.aura
import eu.kanade.presentation.more.profile.avatarRing
import eu.kanade.presentation.more.profile.countedValue
import eu.kanade.presentation.more.profile.profileClock
import eu.kanade.presentation.more.profile.profileEvents
import eu.kanade.presentation.more.profile.profileInk
import eu.kanade.presentation.more.profile.sheen
import eu.kanade.presentation.util.Screen
import eu.kanade.tachiyomi.util.system.toast
import kotlinx.coroutines.launch
import tachiyomi.i18n.MR
import tachiyomi.i18n.ach_cat_all
import tachiyomi.i18n.ach_cat_anime
import tachiyomi.i18n.ach_cat_manga
import tachiyomi.i18n.ach_cat_novel
import tachiyomi.i18n.ach_cat_secret
import tachiyomi.i18n.ach_secret_hidden_desc
import tachiyomi.i18n.ach_secret_hidden_title
import tachiyomi.i18n.action_cancel
import tachiyomi.i18n.action_close
import tachiyomi.i18n.action_ok
import tachiyomi.i18n.action_save
import tachiyomi.i18n.gamification_disabled_notice
import tachiyomi.i18n.gamification_enable
import tachiyomi.i18n.gamification_level
import tachiyomi.i18n.gamification_xp_progress
import tachiyomi.i18n.label_showcase
import tachiyomi.i18n.showcase_bio
import tachiyomi.i18n.showcase_default_bio
import tachiyomi.i18n.showcase_default_name
import tachiyomi.i18n.showcase_display_name
import tachiyomi.i18n.showcase_edit_profile
import tachiyomi.i18n.showcase_export_error
import tachiyomi.i18n.showcase_export_png
import tachiyomi.i18n.showcase_export_success
import tachiyomi.i18n.showcase_invalid_image
import tachiyomi.i18n.showcase_pick_avatar
import tachiyomi.i18n.showcase_pick_banner
import tachiyomi.i18n.showcase_privacy_achievements
import tachiyomi.i18n.showcase_privacy_avatar
import tachiyomi.i18n.showcase_privacy_bio
import tachiyomi.i18n.showcase_privacy_level
import tachiyomi.i18n.showcase_privacy_name
import tachiyomi.i18n.showcase_privacy_settings
import tachiyomi.i18n.showcase_privacy_stats
import tachiyomi.i18n.showcase_remove_avatar
import tachiyomi.i18n.showcase_remove_banner
import tachiyomi.i18n.showcase_reset_profile
import tachiyomi.i18n.showcase_share
import tachiyomi.i18n.showcase_stat_achievements
import tachiyomi.i18n.showcase_stat_chapters
import tachiyomi.i18n.showcase_stat_completed
import tachiyomi.i18n.showcase_stat_episodes
import tachiyomi.i18n.showcase_stat_library
import tachiyomi.i18n.showcase_stat_novels
import tachiyomi.i18n.showcase_stats_title
import tachiyomi.i18n.streak_best
import tachiyomi.i18n.streak_days
import tachiyomi.i18n.streak_title
import tachiyomi.presentation.core.i18n.pluralStringResource
import tachiyomi.presentation.core.i18n.stringResource
import tachiyomi.presentation.core.util.collectAsState
import uy.kohesive.injekt.Injekt
import uy.kohesive.injekt.api.get
import java.io.File
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import tachiyomi.i18n.streak_days_count

class NoxShowcaseScreen : Screen() {

    @Composable
    override fun Content() {
        val navigator = LocalNavigator.currentOrThrow
        val context = LocalContext.current
        val scope = rememberCoroutineScope()
        val manager = remember { Injekt.get<NoxGamificationManager>() }

        val state by manager.state.collectAsState()
        val profile by manager.profile.collectAsState()
        val gamificationEnabled by manager.enabledPref.collectAsState()

        androidx.compose.runtime.LaunchedEffect(Unit) {
            val incognito = runCatching {
                Injekt.get<eu.kanade.domain.base.BasePreferences>().incognitoMode.get()
            }.getOrDefault(false)
            Injekt.get<eu.kanade.tachiyomi.data.discord.DiscordRichPresenceManager>()
                .updateAppNavigationPresence(
                    eu.kanade.tachiyomi.data.discord.DiscordAppScreen.PROFILE_SHOWCASE,
                    isIncognito = incognito,
                )
        }

        var selectedCategory by remember { mutableStateOf<AchievementCategory?>(null) }
        var detailAchievement by remember { mutableStateOf<AchievementDef?>(null) }
        var showMenu by remember { mutableStateOf(false) }
        var showEditDialog by androidx.compose.runtime.saveable.rememberSaveable { mutableStateOf(false) }
        var showPrivacyDialog by androidx.compose.runtime.saveable.rememberSaveable { mutableStateOf(false) }

        var draftName by androidx.compose.runtime.saveable.rememberSaveable { mutableStateOf(profile.displayName) }
        var draftBio by androidx.compose.runtime.saveable.rememberSaveable { mutableStateOf(profile.bio) }
        var draftAvatarPath by androidx.compose.runtime.saveable.rememberSaveable { mutableStateOf(profile.avatarPath) }
        var draftBannerPath by androidx.compose.runtime.saveable.rememberSaveable { mutableStateOf(profile.bannerPath) }
        val invalidImageMsg = stringResource(MR.strings.showcase_invalid_image)

        val avatarPicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
            if (uri != null) {
                scope.launch {
                    val draft = manager.saveProfileImageDraft(uri, isBanner = false)
                    if (draft != null) {
                        val oldDraft = draftAvatarPath
                        draftAvatarPath = draft
                        if (oldDraft != profile.avatarPath) {
                            manager.discardDraftFile(oldDraft)
                        }
                    } else {
                        context.toast(invalidImageMsg)
                    }
                }
            }
        }
        val bannerPicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
            if (uri != null) {
                scope.launch {
                    val draft = manager.saveProfileImageDraft(uri, isBanner = true)
                    if (draft != null) {
                        val oldDraft = draftBannerPath
                        draftBannerPath = draft
                        if (oldDraft != profile.bannerPath) {
                            manager.discardDraftFile(oldDraft)
                        }
                    } else {
                        context.toast(invalidImageMsg)
                    }
                }
            }
        }

        val openEditDialog = {
            draftName = profile.displayName
            draftBio = profile.bio
            draftAvatarPath = profile.avatarPath
            draftBannerPath = profile.bannerPath
            showEditDialog = true
        }

        LaunchedEffect(Unit) {
            manager.syncLibraryStats()
        }

        val exportSuccessMsg = stringResource(MR.strings.showcase_export_success)
        val exportErrorMsg = stringResource(MR.strings.showcase_export_error)
        val shareTitle = stringResource(MR.strings.showcase_share)
        val uiPreferences = remember { Injekt.get<UiPreferences>() }
        val showcaseBgStyle by with(uiPreferences.appBackgroundStyle) {
            changes().collectAsState(initial = get())
        }
        val showcaseBgActive = LocalNoxBackgroundActive.current || showcaseBgStyle != AppBackgroundStyle.NONE

        CompositionLocalProvider(LocalNoxBackgroundActive provides showcaseBgActive) {
            NoxAppBackground(modifier = Modifier.fillMaxSize()) {
        Scaffold(
            containerColor = if (showcaseBgActive) Color.Transparent else MaterialTheme.colorScheme.background,
            topBar = {
                TopAppBar(
                    colors = androidx.compose.material3.TopAppBarDefaults.topAppBarColors(
                        containerColor = if (showcaseBgActive) Color.Transparent else MaterialTheme.colorScheme.surface,
                    ),
                    title = { Text(stringResource(MR.strings.label_showcase)) },
                    navigationIcon = {
                        IconButton(onClick = { navigator.pop() }) {
                            Icon(Icons.AutoMirrored.Outlined.ArrowBack, contentDescription = null)
                        }
                    },
                    actions = {
                        Box {
                            IconButton(onClick = { showMenu = true }) {
                                Icon(Icons.Default.MoreVert, contentDescription = null)
                            }
                            DropdownMenu(expanded = showMenu, onDismissRequest = { showMenu = false }) {
                                DropdownMenuItem(
                                    text = { Text(stringResource(MR.strings.showcase_edit_profile)) },
                                    onClick = {
                                        showMenu = false
                                        openEditDialog()
                                    },
                                )
                                DropdownMenuItem(
                                    text = { Text(stringResource(MR.strings.showcase_privacy_settings)) },
                                    onClick = {
                                        showMenu = false
                                        showPrivacyDialog = true
                                    },
                                )
                                DropdownMenuItem(
                                    text = { Text(stringResource(MR.strings.showcase_export_png)) },
                                    onClick = {
                                        showMenu = false
                                        scope.launch {
                                            val bmp = NoxShowcasePngExporter.renderBitmap(
                                                context = context,
                                                profile = profile,
                                                state = state,
                                                gamificationEnabled = gamificationEnabled,
                                            )
                                            val saved = NoxShowcasePngExporter.saveToGallery(context, bmp)
                                            bmp.recycle()
                                            context.toast(if (saved != null) exportSuccessMsg else exportErrorMsg)
                                        }
                                    },
                                )
                                DropdownMenuItem(
                                    text = { Text(shareTitle) },
                                    onClick = {
                                        showMenu = false
                                        scope.launch {
                                            runCatching {
                                                val bmp = NoxShowcasePngExporter.renderBitmap(
                                                    context = context,
                                                    profile = profile,
                                                    state = state,
                                                    gamificationEnabled = gamificationEnabled,
                                                )
                                                val uri = NoxShowcasePngExporter.prepareShareUri(context, bmp)
                                                bmp.recycle()
                                                val intent = Intent(Intent.ACTION_SEND).apply {
                                                    type = "image/png"
                                                    putExtra(Intent.EXTRA_STREAM, uri)
                                                    addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                                                }
                                                context.startActivity(Intent.createChooser(intent, shareTitle))
                                            }.onFailure {
                                                context.toast(exportErrorMsg)
                                            }
                                        }
                                    },
                                )
                            }
                        }
                    },
                )
            },
        ) { contentPadding ->
            val filteredAchievements = remember(selectedCategory, state.unlockedAt) {
                when (selectedCategory) {
                    null -> NoxGamificationManager.ACHIEVEMENTS.filter {
                        (it.category != AchievementCategory.SECRET && !it.isSecret) || state.unlockedAt.containsKey(it.id)
                    }
                    AchievementCategory.SECRET -> NoxGamificationManager.ACHIEVEMENTS.filter {
                        it.category == AchievementCategory.SECRET || it.isSecret
                    }
                    else -> NoxGamificationManager.ACHIEVEMENTS.filter { it.category == selectedCategory }
                }
            }

            // Adapted selectively from Yōmotsu v0.24.0 (Apache-2.0): profile effects and rarity glass cards.
            val profileFxClock = profileClock()
            val profileFxEvents = profileEvents(state.level, state.unlockedAt.keys)
            val listState = rememberLazyListState()
            val glassEnabled = tachiyomi.presentation.core.components.material.LocalGlassEnabled.current

            CompositionLocalProvider(LocalProfileClock provides profileFxClock) {
            LazyColumn(
                state = listState,
                modifier = Modifier
                    .fillMaxSize()
                    .padding(contentPadding),
                contentPadding = PaddingValues(bottom = 32.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                item(key = "header") {
                    Box(modifier = Modifier.fillMaxWidth()) {
                        val bannerFile = remember(profile.bannerPath) {
                            profile.bannerPath.takeIf { it.isNotBlank() }?.let(::File)?.takeIf { it.exists() }
                        }
                        val bannerStamp = bannerFile?.lastModified() ?: 0L
                        Box(
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(160.dp)
                                .clip(RoundedCornerShape(0.dp))
                                .graphicsLayer {
                                    if (profileFxClock != null && listState.firstVisibleItemIndex == 0) {
                                        translationY = listState.firstVisibleItemScrollOffset * 0.28f
                                    }
                                }
                                .clickable { openEditDialog() },
                        ) {
                            key(profile.bannerPath, bannerStamp) {
                                Box(
                                    modifier = Modifier
                                        .fillMaxSize()
                                        .background(
                                            Brush.horizontalGradient(
                                                listOf(
                                                    Color(0xFF2E1065),
                                                    Color(0xFF4C1D95),
                                                    Color(0xFF1E1038),
                                                ),
                                            ),
                                        ),
                                )
                                if (bannerFile != null) {
                                    val bannerReq = remember(bannerFile, bannerStamp, context) {
                                        val cacheKey = "showcase_banner_${bannerFile.name}_$bannerStamp"
                                        ImageRequest.Builder(context)
                                            .data(bannerFile)
                                            .crossfade(false)
                                            .memoryCacheKey(cacheKey)
                                            .diskCacheKey(cacheKey)
                                            .build()
                                    }
                                    AsyncImage(
                                        model = bannerReq,
                                        contentDescription = stringResource(MR.strings.showcase_pick_banner),
                                        contentScale = ContentScale.Crop,
                                        modifier = Modifier.fillMaxSize(),
                                    )
                                }
                            }
                            Surface(
                                modifier = Modifier
                                    .align(Alignment.TopEnd)
                                    .padding(10.dp),
                                shape = RoundedCornerShape(999.dp),
                                color = Color.Black.copy(alpha = 0.55f),
                            ) {
                                Row(
                                    modifier = Modifier.padding(horizontal = 10.dp, vertical = 5.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(4.dp),
                                ) {
                                    Icon(
                                        imageVector = Icons.Default.PhotoCamera,
                                        contentDescription = null,
                                        tint = Color.White,
                                        modifier = Modifier.size(14.dp),
                                    )
                                    Text(
                                        text = stringResource(MR.strings.showcase_pick_banner),
                                        style = MaterialTheme.typography.labelSmall,
                                        color = Color.White,
                                    )
                                }
                            }
                        }

                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(top = 108.dp, start = 16.dp, end = 16.dp),
                            horizontalAlignment = Alignment.CenterHorizontally,
                        ) {
                            if (profile.showAvatar) {
                                val avatarFile = remember(profile.avatarPath) {
                                    profile.avatarPath.takeIf { it.isNotBlank() }?.let(::File)?.takeIf { it.exists() }
                                }
                                val avatarStamp = avatarFile?.lastModified() ?: 0L
                                val effectiveFrameColor = MaterialTheme.colorScheme.tertiary
                                val ringBrush = Brush.sweepGradient(
                                    listOf(
                                        MaterialTheme.colorScheme.primary,
                                        effectiveFrameColor,
                                        MaterialTheme.colorScheme.primary,
                                    ),
                                )
                                Box(
                                    modifier = Modifier
                                        .size(96.dp)
                                        .aura(profileFxClock, effectiveFrameColor, profileFxEvents.levelUp)
                                        .clickable { openEditDialog() },
                                ) {
                                    Box(
                                        modifier = Modifier
                                            .fillMaxSize()
                                            .clip(CircleShape)
                                            .background(MaterialTheme.colorScheme.surfaceContainerHigh)
                                            .avatarRing(profileFxClock, ringBrush, visible = true),
                                        contentAlignment = Alignment.Center,
                                    ) {
                                        key(profile.avatarPath, avatarStamp) {
                                            if (avatarFile != null) {
                                                val avatarReq = remember(avatarFile, avatarStamp, context) {
                                                    val cacheKey = "showcase_avatar_${avatarFile.name}_$avatarStamp"
                                                    ImageRequest.Builder(context)
                                                        .data(avatarFile)
                                                        .crossfade(false)
                                                        .memoryCacheKey(cacheKey)
                                                        .diskCacheKey(cacheKey)
                                                        .build()
                                                }
                                                AsyncImage(
                                                    model = avatarReq,
                                                    contentDescription = stringResource(
                                                        MR.strings.showcase_pick_avatar,
                                                    ),
                                                    contentScale = ContentScale.Crop,
                                                    modifier = Modifier.fillMaxSize(),
                                                )
                                            } else {
                                                val initial = firstGraphemeInitial(profile.displayName)
                                                Text(
                                                    text = initial,
                                                    style = MaterialTheme.typography.headlineLarge,
                                                    fontWeight = FontWeight.Bold,
                                                    color = MaterialTheme.colorScheme.primary,
                                                )
                                            }
                                        }
                                    }
                                    Surface(
                                        modifier = Modifier
                                            .align(Alignment.BottomEnd)
                                            .size(28.dp),
                                        shape = CircleShape,
                                        color = MaterialTheme.colorScheme.primary,
                                        border = BorderStroke(2.dp, MaterialTheme.colorScheme.surface),
                                    ) {
                                        Box(contentAlignment = Alignment.Center) {
                                            Icon(
                                                imageVector = Icons.Default.Edit,
                                                contentDescription = stringResource(MR.strings.showcase_pick_avatar),
                                                tint = MaterialTheme.colorScheme.onPrimary,
                                                modifier = Modifier.size(14.dp),
                                            )
                                        }
                                    }
                                }
                            }
                            if (profile.showName) {
                                Spacer(Modifier.height(8.dp))
                                val heroName = profile.displayName.ifBlank {
                                    stringResource(MR.strings.showcase_default_name)
                                }
                                val titleInk = profileInk(
                                    MaterialTheme.colorScheme.primary,
                                    MaterialTheme.colorScheme.tertiary,
                                )
                                Text(
                                    text = heroName,
                                    style = MaterialTheme.typography.headlineSmall.copy(brush = titleInk),
                                    fontWeight = FontWeight.Bold,
                                )
                            }
                            if (profile.showBio) {
                                val heroBio = profile.bio.ifBlank { stringResource(MR.strings.showcase_default_bio) }
                                Text(
                                    text = heroBio,
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    modifier = Modifier.padding(top = 4.dp),
                                )
                            }
                        }
                    }
                }

                if (!gamificationEnabled) {
                    item(key = "gamification_paused") {
                        Surface(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 16.dp),
                            shape = RoundedCornerShape(14.dp),
                            color = MaterialTheme.colorScheme.surfaceContainerHigh,
                        ) {
                            Text(
                                text = stringResource(MR.strings.gamification_disabled_notice),
                                style = MaterialTheme.typography.bodyMedium,
                                modifier = Modifier.padding(16.dp),
                            )
                        }
                    }
                } else if (profile.showLevelXp) {
                    item(key = "xp_card") {
                        Surface(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 16.dp)
                                .clickable { manager.onPersistentClick() },
                            shape = RoundedCornerShape(16.dp),
                            color = MaterialTheme.colorScheme.surfaceContainerHigh,
                            border = BorderStroke(1.dp, MaterialTheme.colorScheme.primary.copy(alpha = 0.35f)),
                        ) {
                            Column(modifier = Modifier.padding(16.dp)) {
                                val isMaxLevel = state.level >= 200 || state.xpToNextLevel <= 0
                                val safeTargetXp = state.xpToNextLevel.coerceAtLeast(1)
                                val safeCurrentXp = if (isMaxLevel) safeTargetXp else state.currentLevelXp.coerceIn(0, safeTargetXp)
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                    verticalAlignment = Alignment.CenterVertically,
                                ) {
                                    Text(
                                        text = "${stringResource(
                                            MR.strings.gamification_level,
                                            state.level,
                                        )} • ${stringResource(state.levelNameRes)}",
                                        style = MaterialTheme.typography.titleMedium,
                                        fontWeight = FontWeight.SemiBold,
                                        color = MaterialTheme.colorScheme.tertiary,
                                    )
                                    Text(
                                        text = if (isMaxLevel) {
                                            "MAX"
                                        } else {
                                            stringResource(
                                                MR.strings.gamification_xp_progress,
                                                safeCurrentXp,
                                                safeTargetXp,
                                            )
                                        },
                                        style = MaterialTheme.typography.labelLarge,
                                    )
                                }
                                Spacer(Modifier.height(8.dp))
                                val progress = if (isMaxLevel) {
                                    1f
                                } else {
                                    (safeCurrentXp.toFloat() / safeTargetXp.toFloat()).coerceIn(0f, 1f)
                                }
                                val isDark = MaterialTheme.colorScheme.surface.luminance() < 0.5f
                                LinearProgressIndicator(
                                    progress = { progress },
                                    color = if (isDark) MaterialTheme.colorScheme.tertiary else MaterialTheme.colorScheme.primary,
                                    trackColor = MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.55f),
                                    drawStopIndicator = {},
                                    gapSize = 0.dp,
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .height(8.dp)
                                        .clip(CircleShape)
                                        .sheen(profileFxClock, strength = 0.30f),
                                )
                            }
                        }
                    }

                    item(key = "streak_card") {
                        val today = remember { LocalDate.now() }
                        val activeSet = remember(state.activeDates) { state.activeDates.toHashSet() }
                        val days = remember(today) { (-4L..0L).map { today.plusDays(it) } }
                        Surface(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 16.dp),
                            shape = RoundedCornerShape(16.dp),
                            color = MaterialTheme.colorScheme.surfaceContainerHigh,
                            border = BorderStroke(1.dp, Color(0xFFF97316).copy(alpha = 0.35f)),
                        ) {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(14.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.SpaceBetween,
                            ) {
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                                ) {
                                    Box(
                                        modifier = Modifier
                                            .size(40.dp)
                                            .clip(CircleShape)
                                            .background(Color(0xFFF97316).copy(alpha = 0.16f)),
                                        contentAlignment = Alignment.Center,
                                    ) {
                                        Icon(
                                            imageVector = Icons.Default.LocalFireDepartment,
                                            contentDescription = null,
                                            tint = Color(0xFFF97316),
                                        )
                                    }
                                    Column {
                                        Text(
                                            text = "${stringResource(
                                                MR.strings.streak_title,
                                            )}: ${pluralStringResource(MR.plurals.streak_days_count, state.currentStreak, state.currentStreak)}",
                                            style = MaterialTheme.typography.titleSmall,
                                            fontWeight = FontWeight.SemiBold,
                                        )
                                        Text(
                                            text = stringResource(MR.strings.streak_best, state.longestStreak),
                                            style = MaterialTheme.typography.labelSmall,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        )
                                    }
                                }
                                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                    days.forEach { d ->
                                        val isDone = d.format(DateTimeFormatter.ISO_LOCAL_DATE) in activeSet
                                        Box(
                                            modifier = Modifier
                                                .size(22.dp)
                                                .clip(CircleShape)
                                                .background(
                                                    if (isDone) {
                                                        Color(
                                                            0xFFF97316,
                                                        )
                                                    } else {
                                                        MaterialTheme.colorScheme.surfaceContainerHighest
                                                    },
                                                ),
                                            contentAlignment = Alignment.Center,
                                        ) {
                                            if (isDone) {
                                                Icon(
                                                    imageVector = Icons.Default.Check,
                                                    contentDescription = null,
                                                    tint = Color.White,
                                                    modifier = Modifier.size(13.dp),
                                                )
                                            }
                                        }
                                    }
                                }
                            }
                        }
                    }
                }

                if (profile.showStats) {
                    item(key = "stats") {
                        Column(modifier = Modifier.padding(horizontal = 16.dp)) {
                            Text(
                                text = stringResource(MR.strings.showcase_stats_title),
                                style = MaterialTheme.typography.titleMedium,
                                fontWeight = FontWeight.SemiBold,
                                modifier = Modifier.padding(bottom = 8.dp),
                            )
                            val statItems = listOf(
                                stringResource(MR.strings.showcase_stat_library) to state.libraryCount.toString(),
                                stringResource(MR.strings.showcase_stat_completed) to
                                    (state.mangaCompleted + state.animeCompleted + state.novelCompleted).toString(),
                                stringResource(MR.strings.showcase_stat_chapters) to state.chaptersRead.toString(),
                                stringResource(MR.strings.showcase_stat_episodes) to state.episodesWatched.toString(),
                                stringResource(MR.strings.showcase_stat_novels) to state.novelChaptersRead.toString(),
                                stringResource(MR.strings.showcase_stat_achievements) to
                                    "${state.unlockedAt.size}/${NoxGamificationManager.ACHIEVEMENTS.size}",
                            )
                            statItems.chunked(2).forEach { pair ->
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(bottom = 8.dp),
                                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                                ) {
                                    pair.forEach { (label, value) ->
                                        Surface(
                                            modifier = Modifier.weight(1f),
                                            shape = RoundedCornerShape(12.dp),
                                            color = MaterialTheme.colorScheme.surfaceContainer,
                                        ) {
                                            Column(
                                                modifier = Modifier
                                                    .fillMaxWidth()
                                                    .padding(12.dp),
                                                horizontalAlignment = Alignment.CenterHorizontally,
                                            ) {
                                                Text(
                                                    countedValue(value),
                                                    style = MaterialTheme.typography.titleLarge,
                                                    fontWeight = FontWeight.Bold,
                                                    textAlign = TextAlign.Center,
                                                )
                                                Text(
                                                    label,
                                                    style = MaterialTheme.typography.labelMedium,
                                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                                    maxLines = 1,
                                                    overflow = TextOverflow.Ellipsis,
                                                    textAlign = TextAlign.Center,
                                                )
                                            }
                                        }
                                    }
                                }
                            }
                        }
                    }
                }

                if (gamificationEnabled && profile.showAchievements) {
                    item(key = "ach_filter") {
                        // Exact 5 Tadami tabs: Todas | Mangá | Anime | Novels | Secretas (no Geral tab)
                        val visibleTabs = remember {
                            listOf(
                                null to MR.strings.ach_cat_all,
                                AchievementCategory.MANGA to MR.strings.ach_cat_manga,
                                AchievementCategory.ANIME to MR.strings.ach_cat_anime,
                                AchievementCategory.NOVEL to MR.strings.ach_cat_novel,
                                AchievementCategory.SECRET to MR.strings.ach_cat_secret,
                            )
                        }
                        LazyRow(
                            contentPadding = PaddingValues(horizontal = 16.dp),
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            items(visibleTabs, key = { it.second.toString() }) { (cat, labelRes) ->
                                FilterChip(
                                    selected = selectedCategory == cat,
                                    onClick = {
                                        selectedCategory = cat
                                        if (cat == AchievementCategory.SECRET) {
                                            manager.onSecretTabOpened()
                                        }
                                    },
                                    label = { Text(stringResource(labelRes)) },
                                )
                            }
                        }
                    }

                    val grayscaleFilter = ColorFilter.colorMatrix(ColorMatrix().apply { setToSaturation(0f) })

                    items(filteredAchievements, key = { it.id }) { def ->
                        val unlocked = state.unlockedAt.containsKey(def.id)
                        val hideSecret = def.isHidden && !unlocked
                        val prog = manager.progressFor(def, state).coerceIn(0, def.threshold.coerceAtLeast(1))
                        val frac = (prog.toFloat() / def.threshold.coerceAtLeast(1)).coerceIn(0f, 1f)
                        val rarityColor = Color(def.rarity.colorArgb)
                        val badgeRes = remember(def.badgeIcon, unlocked) {
                            NoxGamificationManager.resolveBadgeDrawableRes(context, def.badgeIcon)
                        }

                        Surface(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 16.dp)
                                .clip(RoundedCornerShape(14.dp))
                                .then(
                                    if (unlocked) {
                                        Modifier.sheen(
                                            profileFxClock,
                                            strength = if (def.id in profileFxEvents.trophies) 0.45f else 0.14f,
                                        )
                                    } else {
                                        Modifier
                                    },
                                )
                                .clickable { detailAchievement = def },
                            shape = RoundedCornerShape(14.dp),
                            border = if (unlocked) {
                                BorderStroke(1.dp, rarityColor.copy(alpha = 0.55f))
                            } else if (glassEnabled) {
                                BorderStroke(1.dp, MaterialTheme.colorScheme.onSurface.copy(alpha = 0.10f))
                            } else {
                                null
                            },
                            color = if (unlocked) {
                                rarityColor.copy(alpha = if (glassEnabled) 0.14f else 0.10f)
                            } else {
                                MaterialTheme.colorScheme.surfaceContainer.copy(alpha = if (glassEnabled) 0.72f else 1f)
                            },
                        ) {
                            Row(
                                modifier = Modifier.padding(12.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Box(
                                    modifier = Modifier.size(44.dp),
                                    contentAlignment = Alignment.Center,
                                ) {
                                    Image(
                                        painter = painterResource(badgeRes),
                                        contentDescription = null,
                                        colorFilter = if (unlocked) null else grayscaleFilter,
                                        modifier = Modifier
                                            .fillMaxSize()
                                            .clip(RoundedCornerShape(10.dp))
                                            .alpha(if (unlocked) 1f else 0.45f),
                                    )
                                    if (!unlocked) {
                                        Icon(
                                            imageVector = Icons.Default.Lock,
                                            contentDescription = null,
                                            tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                            modifier = Modifier.size(16.dp),
                                        )
                                    }
                                }
                                Spacer(Modifier.width(12.dp))
                                Column(modifier = Modifier.weight(1f)) {
                                    Row(
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                                    ) {
                                        Text(
                                            text = if (hideSecret) {
                                                stringResource(
                                                    MR.strings.ach_secret_hidden_title,
                                                )
                                            } else {
                                                stringResource(def.titleRes)
                                            },
                                            style = MaterialTheme.typography.titleSmall,
                                            fontWeight = FontWeight.SemiBold,
                                            modifier = Modifier.weight(1f, fill = false),
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis,
                                        )
                                        Surface(
                                            shape = RoundedCornerShape(999.dp),
                                            color = rarityColor.copy(alpha = 0.16f),
                                        ) {
                                            Text(
                                                text = stringResource(def.rarity.titleRes),
                                                style = MaterialTheme.typography.labelSmall,
                                                color = rarityColor,
                                                modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp),
                                            )
                                        }
                                    }
                                    Text(
                                        text = if (hideSecret) {
                                            stringResource(
                                                MR.strings.ach_secret_hidden_desc,
                                            )
                                        } else {
                                            stringResource(def.descRes)
                                        },
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    )
                                    val isDark = MaterialTheme.colorScheme.surface.luminance() < 0.5f
                                    LinearProgressIndicator(
                                        progress = { frac },
                                        color = if (isDark) MaterialTheme.colorScheme.tertiary else MaterialTheme.colorScheme.primary,
                                        trackColor = MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.55f),
                                        drawStopIndicator = {},
                                        gapSize = 0.dp,
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .padding(top = 6.dp)
                                            .height(5.dp)
                                            .clip(CircleShape),
                                    )
                                }
                                Spacer(Modifier.width(8.dp))
                                Column(horizontalAlignment = Alignment.End) {
                                    if (def.xpReward > 0) {
                                        Text(
                                            text = "+${def.xpReward} XP",
                                            style = MaterialTheme.typography.labelMedium,
                                            color = rarityColor,
                                            fontWeight = FontWeight.SemiBold,
                                        )
                                    }
                                    Text(
                                        text = "$prog/${def.threshold}",
                                        style = MaterialTheme.typography.labelSmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    )
                                }
                            }
                        }
                    }
                }
            }
            }
        }

        if (showEditDialog) {
            var showResetConfirm by remember { mutableStateOf(false) }
            val dismissEditDialog: () -> Unit = {
                val pendingAvatar = draftAvatarPath
                val pendingBanner = draftBannerPath
                showEditDialog = false
                scope.launch {
                    if (pendingAvatar != profile.avatarPath) manager.discardDraftFile(pendingAvatar)
                    if (pendingBanner != profile.bannerPath) manager.discardDraftFile(pendingBanner)
                }
            }
            AlertDialog(
                onDismissRequest = dismissEditDialog,
                title = { Text(stringResource(MR.strings.showcase_edit_profile)) },
                text = {
                    Column(
                        modifier = Modifier.verticalScroll(rememberScrollState()),
                        verticalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        OutlinedTextField(
                            value = draftName,
                            onValueChange = { draftName = takeCodePoints(it, 40) },
                            label = { Text(stringResource(MR.strings.showcase_display_name)) },
                            singleLine = true,
                            modifier = Modifier.fillMaxWidth(),
                        )
                        OutlinedTextField(
                            value = draftBio,
                            onValueChange = { draftBio = takeCodePoints(it, 120) },
                            label = { Text(stringResource(MR.strings.showcase_bio)) },
                            maxLines = 3,
                            modifier = Modifier.fillMaxWidth(),
                        )

                        // Avatar preview + explicit Alterar / Remover controls
                        val draftAvatarFile = draftAvatarPath.takeIf {
                            it.isNotBlank()
                        }?.let(::File)?.takeIf { it.exists() }
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(10.dp),
                        ) {
                            Box(
                                modifier = Modifier
                                    .size(56.dp)
                                    .clip(CircleShape)
                                    .background(MaterialTheme.colorScheme.surfaceContainerHigh)
                                    .border(2.dp, MaterialTheme.colorScheme.tertiary, CircleShape),
                                contentAlignment = Alignment.Center,
                            ) {
                                key(draftAvatarPath) {
                                    if (draftAvatarFile != null) {
                                        AsyncImage(
                                            model = ImageRequest.Builder(context)
                                                .data(draftAvatarFile)
                                                .crossfade(false)
                                                .memoryCacheKey("draft_avatar_${draftAvatarFile.name}")
                                                .build(),
                                            contentDescription = null,
                                            contentScale = ContentScale.Crop,
                                            modifier = Modifier.fillMaxSize(),
                                        )
                                    } else {
                                        Text(
                                            text = firstGraphemeInitial(draftName),
                                            style = MaterialTheme.typography.titleLarge,
                                            fontWeight = FontWeight.Bold,
                                            color = MaterialTheme.colorScheme.primary,
                                        )
                                    }
                                }
                            }
                            Column(
                                modifier = Modifier.weight(1f),
                                verticalArrangement = Arrangement.spacedBy(4.dp),
                            ) {
                                OutlinedButton(
                                    onClick = { avatarPicker.launch(arrayOf("image/*")) },
                                    modifier = Modifier.fillMaxWidth(),
                                ) {
                                    Text(stringResource(MR.strings.showcase_pick_avatar))
                                }
                                if (draftAvatarFile != null) {
                                    TextButton(
                                        onClick = {
                                            val oldDraft = draftAvatarPath
                                            draftAvatarPath = ""
                                            if (oldDraft != profile.avatarPath) {
                                                scope.launch { manager.discardDraftFile(oldDraft) }
                                            }
                                        },
                                        modifier = Modifier.fillMaxWidth(),
                                    ) {
                                        Text(stringResource(MR.strings.showcase_remove_avatar))
                                    }
                                }
                            }
                        }

                        // Banner preview + explicit Alterar / Remover controls
                        val draftBannerFile = draftBannerPath.takeIf {
                            it.isNotBlank()
                        }?.let(::File)?.takeIf { it.exists() }
                        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                            Box(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .height(78.dp)
                                    .clip(RoundedCornerShape(10.dp)),
                            ) {
                                key(draftBannerPath) {
                                    if (draftBannerFile != null) {
                                        AsyncImage(
                                            model = ImageRequest.Builder(context)
                                                .data(draftBannerFile)
                                                .crossfade(false)
                                                .memoryCacheKey("draft_banner_${draftBannerFile.name}")
                                                .build(),
                                            contentDescription = null,
                                            contentScale = ContentScale.Crop,
                                            modifier = Modifier.fillMaxSize(),
                                        )
                                    } else {
                                        Box(
                                            modifier = Modifier
                                                .fillMaxSize()
                                                .background(
                                                    Brush.horizontalGradient(
                                                        listOf(
                                                            Color(0xFF2E1065),
                                                            Color(0xFF4C1D95),
                                                            Color(0xFF1E1038),
                                                        ),
                                                    ),
                                                ),
                                        )
                                    }
                                }
                            }
                            OutlinedButton(
                                onClick = { bannerPicker.launch(arrayOf("image/*")) },
                                modifier = Modifier.fillMaxWidth(),
                            ) {
                                Text(stringResource(MR.strings.showcase_pick_banner))
                            }
                            if (draftBannerFile != null) {
                                TextButton(
                                    onClick = {
                                        val oldDraft = draftBannerPath
                                        draftBannerPath = ""
                                        if (oldDraft != profile.bannerPath) {
                                            scope.launch { manager.discardDraftFile(oldDraft) }
                                        }
                                    },
                                    modifier = Modifier.fillMaxWidth(),
                                ) {
                                    Text(stringResource(MR.strings.showcase_remove_banner))
                                }
                            }
                        }

                        TextButton(
                            onClick = { showResetConfirm = true },
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            Text(stringResource(MR.strings.showcase_reset_profile))
                        }
                    }
                },
                confirmButton = {
                    Button(
                        onClick = {
                            val name = draftName.trim()
                            val bio = draftBio.trim()
                            val av = draftAvatarPath
                            val bn = draftBannerPath
                            showEditDialog = false
                            scope.launch {
                                manager.commitProfileChanges(
                                    displayName = name,
                                    bio = bio,
                                    newAvatarPath = av,
                                    newBannerPath = bn,
                                )
                            }
                        },
                    ) {
                        Text(stringResource(MR.strings.action_save))
                    }
                },
                dismissButton = {
                    TextButton(onClick = dismissEditDialog) {
                        Text(stringResource(MR.strings.action_cancel))
                    }
                },
            )
            if (showResetConfirm) {
                AlertDialog(
                    onDismissRequest = { showResetConfirm = false },
                    title = { Text(stringResource(MR.strings.showcase_reset_profile)) },
                    text = { Text(stringResource(MR.strings.showcase_default_bio)) },
                    confirmButton = {
                        Button(
                            onClick = {
                                val pendingAvatar = draftAvatarPath
                                val pendingBanner = draftBannerPath
                                showResetConfirm = false
                                showEditDialog = false
                                scope.launch {
                                    if (pendingAvatar != profile.avatarPath) manager.discardDraftFile(pendingAvatar)
                                    if (pendingBanner != profile.bannerPath) manager.discardDraftFile(pendingBanner)
                                    manager.resetProfile()
                                }
                            },
                        ) {
                            Text(stringResource(MR.strings.action_ok))
                        }
                    },
                    dismissButton = {
                        TextButton(onClick = { showResetConfirm = false }) {
                            Text(stringResource(MR.strings.action_cancel))
                        }
                    },
                )
            }
        }

        val selectedDetail = detailAchievement
        if (selectedDetail != null) {
            val unlocked = state.unlockedAt.containsKey(selectedDetail.id)
            val hideSecret = selectedDetail.isHidden && !unlocked
            val prog = manager.progressFor(selectedDetail, state).coerceIn(0, selectedDetail.threshold.coerceAtLeast(1))
            val rarityColor = Color(selectedDetail.rarity.colorArgb)
            val badgeRes = remember(selectedDetail.badgeIcon) {
                NoxGamificationManager.resolveBadgeDrawableRes(context, selectedDetail.badgeIcon)
            }
            AlertDialog(
                onDismissRequest = { detailAchievement = null },
                title = {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        Image(
                            painter = painterResource(badgeRes),
                            contentDescription = null,
                            modifier = Modifier
                                .size(38.dp)
                                .clip(RoundedCornerShape(8.dp))
                                .alpha(if (unlocked) 1f else 0.5f),
                        )
                        Column {
                            Text(
                                text = if (hideSecret) {
                                    stringResource(
                                        MR.strings.ach_secret_hidden_title,
                                    )
                                } else {
                                    stringResource(selectedDetail.titleRes)
                                },
                                style = MaterialTheme.typography.titleMedium,
                                fontWeight = FontWeight.Bold,
                            )
                            Text(
                                text = "${stringResource(
                                    selectedDetail.rarity.titleRes,
                                )} • +${selectedDetail.xpReward} XP",
                                style = MaterialTheme.typography.labelMedium,
                                color = rarityColor,
                            )
                        }
                    }
                },
                text = {
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text(
                            text = if (hideSecret) {
                                stringResource(
                                    MR.strings.ach_secret_hidden_desc,
                                )
                            } else {
                                stringResource(selectedDetail.descRes)
                            },
                            style = MaterialTheme.typography.bodyMedium,
                        )
                        Text(
                            text = "$prog / ${selectedDetail.threshold}",
                            style = MaterialTheme.typography.labelLarge,
                            color = MaterialTheme.colorScheme.primary,
                        )
                    }
                },
                confirmButton = {
                    TextButton(onClick = { detailAchievement = null }) {
                        Text(stringResource(MR.strings.action_close))
                    }
                },
            )
        }

        if (showPrivacyDialog) {
            AlertDialog(
                onDismissRequest = { showPrivacyDialog = false },
                title = { Text(stringResource(MR.strings.showcase_privacy_settings)) },
                text = {
                    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        PrivacyToggleRow(
                            label = stringResource(MR.strings.gamification_enable),
                            checked = gamificationEnabled,
                            onCheckedChange = { manager.enabledPref.set(it) },
                        )
                        PrivacyToggleRow(
                            label = stringResource(MR.strings.showcase_privacy_name),
                            checked = profile.showName,
                            onCheckedChange = { v -> scope.launch { manager.updateProfile { it.copy(showName = v) } } },
                        )
                        PrivacyToggleRow(
                            label = stringResource(MR.strings.showcase_privacy_bio),
                            checked = profile.showBio,
                            onCheckedChange = { v -> scope.launch { manager.updateProfile { it.copy(showBio = v) } } },
                        )
                        PrivacyToggleRow(
                            label = stringResource(MR.strings.showcase_privacy_avatar),
                            checked = profile.showAvatar,
                            onCheckedChange = { v ->
                                scope.launch { manager.updateProfile { it.copy(showAvatar = v) } }
                            },
                        )
                        PrivacyToggleRow(
                            label = stringResource(MR.strings.showcase_privacy_level),
                            checked = profile.showLevelXp,
                            onCheckedChange = { v ->
                                scope.launch { manager.updateProfile { it.copy(showLevelXp = v) } }
                            },
                        )
                        PrivacyToggleRow(
                            label = stringResource(MR.strings.showcase_privacy_stats),
                            checked = profile.showStats,
                            onCheckedChange = { v ->
                                scope.launch { manager.updateProfile { it.copy(showStats = v) } }
                            },
                        )
                        PrivacyToggleRow(
                            label = stringResource(MR.strings.showcase_privacy_achievements),
                            checked = profile.showAchievements,
                            onCheckedChange = { v ->
                                scope.launch { manager.updateProfile { it.copy(showAchievements = v) } }
                            },
                        )
                    }
                },
                confirmButton = {
                    TextButton(onClick = { showPrivacyDialog = false }) {
                        Text(stringResource(MR.strings.action_ok))
                    }
                },
            )
        }
            }
        }
    }
}

@Composable
private fun PrivacyToggleRow(
    label: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(label, style = MaterialTheme.typography.bodyMedium, modifier = Modifier.weight(1f))
        Switch(checked = checked, onCheckedChange = onCheckedChange)
    }
}

private fun firstGraphemeInitial(raw: String): String {
    val trimmed = raw.trim()
    if (trimmed.isEmpty()) return "N"
    val end = trimmed.offsetByCodePoints(0, 1)
    return trimmed.substring(0, end).uppercase()
}

private fun takeCodePoints(raw: String, maxCodePoints: Int): String {
    if (maxCodePoints <= 0) return ""
    val count = raw.codePointCount(0, raw.length)
    if (count <= maxCodePoints) return raw
    return raw.substring(0, raw.offsetByCodePoints(0, maxCodePoints))
}
