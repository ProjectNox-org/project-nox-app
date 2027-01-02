package eu.kanade.tachiyomi.ui.browse.extension.details

import android.content.Context
import android.os.Bundle
import android.util.TypedValue
import android.view.View
import androidx.appcompat.view.ContextThemeWrapper
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.viewinterop.AndroidView
import androidx.fragment.app.FragmentActivity
import androidx.fragment.app.FragmentContainerView
import androidx.fragment.app.FragmentManager
import androidx.fragment.app.FragmentTransaction
import androidx.fragment.app.commit
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.launch
import androidx.preference.DialogPreference
import androidx.preference.EditTextPreference
import androidx.preference.PreferenceFragmentCompat
import androidx.preference.PreferenceScreen
import androidx.preference.SwitchPreferenceCompat
import androidx.preference.forEach
import androidx.preference.getOnBindEditTextListener
import cafe.adriel.voyager.navigator.LocalNavigator
import cafe.adriel.voyager.navigator.currentOrThrow
import eu.kanade.core.util.ifSourceReady
import eu.kanade.domain.nox.NoxSiteAccountManager
import eu.kanade.domain.nox.ProjectNoxConstants
import eu.kanade.domain.source.service.SourcePreferences
import eu.kanade.domain.ui.UiPreferences
import eu.kanade.domain.ui.model.AppBackgroundStyle
import eu.kanade.presentation.components.AppBar
import eu.kanade.presentation.theme.background.LocalNoxBackgroundActive
import eu.kanade.presentation.theme.background.NoxAppBackground
import eu.kanade.presentation.util.Screen
import eu.kanade.tachiyomi.R
import eu.kanade.tachiyomi.data.preference.SharedPreferencesDataStore
import eu.kanade.tachiyomi.source.ConfigurableSource
import eu.kanade.tachiyomi.source.sourcePreferences
import eu.kanade.tachiyomi.util.system.toast
import tachiyomi.core.common.i18n.stringResource
import tachiyomi.i18n.MR
import eu.kanade.tachiyomi.widget.TachiyomiTextInputEditText.Companion.setIncognito
import tachiyomi.domain.source.service.SourceManager
import tachiyomi.presentation.core.components.material.Scaffold
import tachiyomi.presentation.core.screens.LoadingScreen
import tachiyomi.presentation.core.util.collectAsState
import uy.kohesive.injekt.Injekt
import uy.kohesive.injekt.api.get
import tachiyomi.i18n.nox_adult_blocked_minor
import tachiyomi.i18n.nox_adult_sign_in_enable

class SourcePreferencesScreen(val sourceId: Long) : Screen() {

    @Composable
    override fun Content() {
        if (!ifSourceReady(sourceId)) {
            LoadingScreen()
            return
        }

        val context = LocalContext.current
        val navigator = LocalNavigator.currentOrThrow
        var showUnifiedNoxLogin by androidx.compose.runtime.remember { mutableStateOf(false) }

        val uiPreferences = remember { Injekt.get<UiPreferences>() }
        val backgroundStyle by uiPreferences.appBackgroundStyle.collectAsState()
        val isBackgroundActive = backgroundStyle != AppBackgroundStyle.NONE
        CompositionLocalProvider(LocalNoxBackgroundActive provides isBackgroundActive) {
            NoxAppBackground(
                modifier = Modifier.fillMaxSize(),
                animationsOverride = if (navigator.lastItem != this) false else null,
            ) {
                Scaffold(
                    containerColor = if (isBackgroundActive) Color.Transparent else MaterialTheme.colorScheme.background,
                    topBar = {
                        AppBar(
                            title = Injekt.get<SourceManager>().getOrStub(sourceId).toString(),
                            navigateUp = navigator::pop,
                            scrollBehavior = it,
                        )
                    },
                ) { contentPadding ->
                    FragmentContainer(
                        fragmentManager = (context as FragmentActivity).supportFragmentManager,
                        modifier = Modifier
                            .fillMaxSize()
                            .padding(contentPadding),
                    ) {
                        replace(
                            it,
                            SourcePreferencesFragment.getInstance(sourceId).apply {
                                if (sourceId == ProjectNoxConstants.OFFICIAL_SOURCE_ID) {
                                    onRequestUnifiedLogin = { showUnifiedNoxLogin = true }
                                }
                            },
                            "source_prefs_$sourceId",
                        )
                    }
                }
            }
        }

        if (sourceId == ProjectNoxConstants.OFFICIAL_SOURCE_ID && showUnifiedNoxLogin) {
            val noxManager = Injekt.get<NoxSiteAccountManager>()
            eu.kanade.presentation.browse.components.NoxDeviceAuthDialog(
                onDirectLogin = noxManager::loginWithCredentials,
                onRecoverPassword = noxManager::requestPasswordRecovery,
                onLoginSuccess = { showUnifiedNoxLogin = false },
                onDismiss = { showUnifiedNoxLogin = false },
            )
        }
    }

    /**
     * From https://stackoverflow.com/questions/60520145/fragment-container-in-jetpack-compose/70817794#70817794
     */
    @Composable
    private fun FragmentContainer(
        fragmentManager: FragmentManager,
        modifier: Modifier = Modifier,
        commit: FragmentTransaction.(containerId: Int) -> Unit,
    ) {
        val containerId by rememberSaveable {
            mutableIntStateOf(View.generateViewId())
        }
        var initialized by rememberSaveable { mutableStateOf(false) }
        AndroidView(
            modifier = modifier,
            factory = { context ->
                FragmentContainerView(context)
                    .apply { id = containerId }
            },
            update = { view ->
                if (!initialized) {
                    fragmentManager.commit { commit(view.id) }
                    initialized = true
                } else {
                    fragmentManager.onContainerAvailable(view)
                }
            },
        )
    }

    /** Access to package-private method in FragmentManager through reflection */
    private fun FragmentManager.onContainerAvailable(view: FragmentContainerView) {
        val method = FragmentManager::class.java.getDeclaredMethod(
            "onContainerAvailable",
            FragmentContainerView::class.java,
        )
        method.isAccessible = true
        method.invoke(this, view)
    }
}

class SourcePreferencesFragment : PreferenceFragmentCompat() {

    var onRequestUnifiedLogin: (() -> Unit)? = null

    override fun getContext(): Context? {
        val superCtx = super.getContext() ?: return null
        val tv = TypedValue()
        superCtx.theme.resolveAttribute(R.attr.preferenceTheme, tv, true)
        return ContextThemeWrapper(superCtx, tv.resourceId)
    }

    override fun onCreatePreferences(savedInstanceState: Bundle?, rootKey: String?) {
        preferenceScreen = populateScreen()
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)
        // Avoid SwitchPreferenceCompat ghosting/overlap while scrolling inside Material3 Scaffold.
        listView?.itemAnimator = null
    }

    private fun populateScreen(): PreferenceScreen {
        val sourceId = requireArguments().getLong(SOURCE_ID)
        val source = Injekt.get<SourceManager>().getOrStub(sourceId)
        val sourceScreen = preferenceManager.createPreferenceScreen(requireContext())

        val sourcePref = when (source) {
            is ConfigurableSource -> source.sourcePreferences()
            is eu.kanade.tachiyomi.animesource.ConfigurableAnimeSource -> source.getSourcePreferences()
            else -> null
        }
        if (sourcePref != null) {
            val dataStore = SharedPreferencesDataStore(sourcePref)
            preferenceManager.preferenceDataStore = dataStore

            when (source) {
                is ConfigurableSource -> source.setupPreferenceScreen(sourceScreen)
                is eu.kanade.tachiyomi.animesource.ConfigurableAnimeSource -> source.setupPreferenceScreen(sourceScreen)
            }
            configurePreferenceTree(sourceScreen)
        }

        val solverrPreferences = Injekt.get<SourcePreferences>()
        if (sourceId == ProjectNoxConstants.OFFICIAL_SOURCE_ID) {
            bindOfficialNoxAdultPreferences(sourceScreen)
        }
        val solverrSwitch = SwitchPreferenceCompat(requireContext()).apply {
            key = "solverr_bypass_$sourceId"
            title = "Bypass Cloudflare (Solverr)"
            summary = "Usar o Solverr configurado quando esta fonte for bloqueada"
            isIconSpaceReserved = false
            isSingleLineTitle = false
            isChecked = sourceId.toString() !in solverrPreferences.solverrDisabledSources.get()
            setOnPreferenceChangeListener { _, newValue ->
                val disabled = solverrPreferences.solverrDisabledSources.get().toMutableSet()
                if (newValue == true) disabled.remove(sourceId.toString()) else disabled.add(sourceId.toString())
                solverrPreferences.solverrDisabledSources.set(disabled)
                true
            }
        }
        sourceScreen.addPreference(solverrSwitch)

        if (sourcePref != null) {
            val resetPref = androidx.preference.Preference(requireContext()).apply {
                key = "nox_reset_source_prefs_$sourceId"
                title = "Redefinir preferências da fonte"
                summary = "Restaura todas as opções desta fonte para os valores padrão"
                isIconSpaceReserved = false
                isSingleLineTitle = false
                isPersistent = false
                setOnPreferenceClickListener {
                    androidx.appcompat.app.AlertDialog.Builder(requireContext())
                        .setTitle("Redefinir preferências?")
                        .setMessage("Todas as preferências individuais desta fonte serão restauradas para o padrão.")
                        .setPositiveButton("Redefinir") { _, _ ->
                            sourcePref.edit().clear().apply()
                            preferenceScreen = populateScreen()
                            requireContext().toast("Preferências da fonte redefinidas.")
                        }
                        .setNegativeButton("Cancelar", null)
                        .show()
                    true
                }
            }
            sourceScreen.addPreference(resetPref)
        }

        return sourceScreen
    }

    private fun configurePreferenceTree(group: androidx.preference.PreferenceGroup) {
        group.forEach { pref ->
            pref.isIconSpaceReserved = false
            pref.isSingleLineTitle = false
            if (pref is DialogPreference && pref.dialogTitle.isNullOrEmpty()) {
                pref.dialogTitle = pref.title
            }
            if (pref is EditTextPreference) {
                val setListener = pref.getOnBindEditTextListener()
                pref.setOnBindEditTextListener {
                    setListener?.onBindEditText(it)
                    it.setIncognito(lifecycleScope)
                }
            }
            if (pref is androidx.preference.PreferenceGroup) {
                configurePreferenceTree(pref)
            }
        }
    }

    private fun bindOfficialNoxAdultPreferences(sourceScreen: PreferenceScreen) {
        val noxManager = Injekt.get<NoxSiteAccountManager>()
        val primaryAccountPref = sourceScreen.findPreference<androidx.preference.Preference>("pref_ui_account_primary")
        val secondaryAccountPref = sourceScreen.findPreference<androidx.preference.Preference>("pref_ui_account_secondary")
        val xpPref = sourceScreen.findPreference<androidx.preference.Preference>("pref_ui_xp")
        val adultSwitch = sourceScreen.findPreference<SwitchPreferenceCompat>(NoxSiteAccountManager.PREF_ADULT_ENABLED)
        val numberFormat = java.text.NumberFormat.getIntegerInstance(java.util.Locale.forLanguageTag("pt-BR"))

        adultSwitch?.isChecked = noxManager.adultCatalogEnabled.value

        // Keep account/XP/logout actions unified with the host app session (protocol v2).
        val existingPrimaryClick = primaryAccountPref?.onPreferenceClickListener
        primaryAccountPref?.setOnPreferenceClickListener { pref ->
            if (noxManager.session.value == null && onRequestUnifiedLogin != null) {
                onRequestUnifiedLogin?.invoke()
                true
            } else {
                existingPrimaryClick?.onPreferenceClick(pref) ?: false
            }
        }

        val existingSecondaryClick = secondaryAccountPref?.onPreferenceClickListener
        secondaryAccountPref?.setOnPreferenceClickListener { pref ->
            if (noxManager.session.value != null) {
                androidx.appcompat.app.AlertDialog.Builder(requireContext())
                    .setTitle("Sair da conta")
                    .setMessage("Deseja sair da sua conta Project Schicksal neste dispositivo? O catálogo e o conteúdo +18 serão bloqueados até entrar novamente.")
                    .setPositiveButton("Sair da conta") { _, _ ->
                        lifecycleScope.launch {
                            noxManager.logout()
                            requireContext().toast("Conta Project Schicksal desconectada.")
                        }
                    }
                    .setNegativeButton("Cancelar", null)
                    .show()
                true
            } else {
                existingSecondaryClick?.onPreferenceClick(pref) ?: false
            }
        }

        var syncingWidgets = false

        fun applySessionAndAdultState(
            session: eu.kanade.domain.nox.NoxVaultSession?,
            enabled: Boolean,
        ) {
            if (session != null) {
                val xpVal = numberFormat.format(session.seasonXp.coerceAtLeast(session.xp))
                val rankTxt = if (session.rankPosition > 0) " · #${session.rankPosition}" else ""
                primaryAccountPref?.title = session.displayName.ifBlank { session.username }
                primaryAccountPref?.summary = "Nível ${session.level} · $xpVal XP$rankTxt · Toque para ver perfil"
                secondaryAccountPref?.title = "Sair da conta"
                secondaryAccountPref?.summary = if (session.username.isNotBlank()) {
                    "@${session.username} · Toque para desconectar imediatamente"
                } else {
                    "Toque para desconectar imediatamente"
                }
                xpPref?.summary = if (session.xpEligible) {
                    "Ativo (validado por antifraude no servidor) · Toque para detalhes"
                } else {
                    "Indisponível no Mihon padrão (requer leitor oficial Project Schicksal) · Toque para detalhes"
                }
            } else {
                primaryAccountPref?.title = "Entrar na minha conta Project Schicksal"
                primaryAccountPref?.summary = "Login obrigatório · Toque para entrar com e-mail ou @usuário e senha"
                secondaryAccountPref?.title = "Esqueci minha senha"
                secondaryAccountPref?.summary = "Recupere o acesso à sua conta Project Schicksal por e-mail"
                xpPref?.summary = "Entre na sua conta para verificar elegibilidade de XP · Toque para detalhes"
            }

            syncingWidgets = true
            try {
                if (adultSwitch != null && adultSwitch.isChecked != enabled) {
                    adultSwitch.isChecked = enabled
                }
            } finally {
                syncingWidgets = false
            }
        }

        lifecycleScope.launch {
            kotlinx.coroutines.flow.combine(
                noxManager.session,
                noxManager.adultCatalogEnabled,
            ) { s, e -> s to e }
                .collect { (s, e) -> applySessionAndAdultState(s, e) }
        }
        adultSwitch?.setOnPreferenceChangeListener { _, newValue ->
            if (syncingWidgets) return@setOnPreferenceChangeListener true
            val enable = newValue == true
            if (enable && noxManager.session.value == null) {
                requireContext().toast(requireContext().stringResource(MR.strings.nox_adult_sign_in_enable))
                return@setOnPreferenceChangeListener false
            }
            if (enable && !noxManager.isAdultAccountEligible()) {
                requireContext().toast(requireContext().stringResource(MR.strings.nox_adult_blocked_minor))
                return@setOnPreferenceChangeListener false
            }
            noxManager.setAdultCatalogConfig(enabled = enable)
            true
        }
    }

    companion object {
        private const val SOURCE_ID = "source_id"

        fun getInstance(sourceId: Long): SourcePreferencesFragment {
            return SourcePreferencesFragment().apply {
                arguments = Bundle().apply {
                    putLong(SOURCE_ID, sourceId)
                }
            }
        }
    }
}
