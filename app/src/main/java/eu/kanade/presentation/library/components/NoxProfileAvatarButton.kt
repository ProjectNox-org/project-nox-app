package eu.kanade.presentation.library.components

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Person
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import cafe.adriel.voyager.navigator.LocalNavigator
import cafe.adriel.voyager.navigator.currentOrThrow
import coil3.compose.AsyncImage
import coil3.request.ImageRequest
import coil3.request.crossfade
import eu.kanade.domain.gamification.NoxGamificationManager
import eu.kanade.tachiyomi.ui.profile.NoxShowcaseScreen
import tachiyomi.i18n.MR
import tachiyomi.i18n.label_showcase
import tachiyomi.presentation.core.i18n.stringResource
import uy.kohesive.injekt.Injekt
import uy.kohesive.injekt.api.get
import java.io.File

/**
 * Showcase profile avatar shortcut displayed in the Library top bar across layouts.
 * Shows the user's custom Showcase avatar thumbnail when available, or a themed monogram/badge,
 * and opens [NoxShowcaseScreen] directly on tap.
 */
@Composable
fun NoxProfileAvatarButton(
    modifier: Modifier = Modifier,
) {
    val navigator = LocalNavigator.currentOrThrow
    val gamificationManager = remember {
        runCatching { Injekt.get<NoxGamificationManager>() }.getOrNull()
    }
    val profileState = gamificationManager?.profile?.collectAsState()
    val profile = profileState?.value
    val context = LocalContext.current
    val avatarFile = remember(profile?.avatarPath, profile?.showAvatar) {
        val path = profile?.avatarPath.orEmpty()
        if (profile?.showAvatar == true && path.isNotBlank()) {
            File(path).takeIf { it.exists() && it.length() > 0L }
        } else {
            null
        }
    }
    val avatarStamp = avatarFile?.lastModified() ?: 0L
    val avatarRequest = remember(avatarFile?.absolutePath, avatarStamp, context) {
        avatarFile?.let { file ->
            val key = "lib_avatar_${file.absolutePath}_$avatarStamp"
            ImageRequest.Builder(context)
                .data(file)
                .memoryCacheKey(key)
                .diskCacheKey(key)
                .crossfade(false)
                .build()
        }
    }
    val initial = remember(profile?.displayName) {
        profile?.displayName?.trim()?.firstOrNull()?.uppercaseChar()?.toString().orEmpty()
    }

    IconButton(
        onClick = { navigator.push(NoxShowcaseScreen()) },
        modifier = modifier,
    ) {
        Box(
            modifier = Modifier
                .size(28.dp)
                .clip(CircleShape)
                .background(MaterialTheme.colorScheme.primaryContainer)
                .border(
                    width = 1.5.dp,
                    color = MaterialTheme.colorScheme.primary.copy(alpha = 0.75f),
                    shape = CircleShape,
                ),
            contentAlignment = Alignment.Center,
        ) {
            when {
                avatarRequest != null -> {
                    AsyncImage(
                        model = avatarRequest,
                        contentDescription = stringResource(MR.strings.label_showcase),
                        contentScale = ContentScale.Crop,
                        modifier = Modifier.fillMaxSize(),
                    )
                }
                initial.isNotBlank() -> {
                    Text(
                        text = initial,
                        style = MaterialTheme.typography.labelMedium,
                        fontWeight = FontWeight.Bold,
                        fontSize = 12.sp,
                        color = MaterialTheme.colorScheme.onPrimaryContainer,
                    )
                }
                else -> {
                    Icon(
                        imageVector = Icons.Outlined.Person,
                        contentDescription = stringResource(MR.strings.label_showcase),
                        tint = MaterialTheme.colorScheme.onPrimaryContainer,
                        modifier = Modifier.size(18.dp),
                    )
                }
            }
        }
    }
}
