package eu.kanade.tachiyomi.ui.browse.extension.details

import android.content.Context
import android.os.Bundle
import android.util.TypedValue
import android.view.View
import androidx.appcompat.view.ContextThemeWrapper
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.viewinterop.AndroidView
import androidx.fragment.app.FragmentActivity
import androidx.fragment.app.FragmentContainerView
import androidx.fragment.app.FragmentManager
import androidx.fragment.app.FragmentTransaction
import androidx.fragment.app.commit
import androidx.lifecycle.lifecycleScope
import androidx.preference.DialogPreference
import androidx.preference.EditTextPreference
import androidx.preference.ListPreference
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
import eu.kanade.presentation.components.AppBar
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
import uy.kohesive.injekt.Injekt
import uy.kohesive.injekt.api.get

class SourcePreferencesScreen(val sourceId: Long) : Screen() {

    @Composable
    override fun Content() {
        if (!ifSourceReady(sourceId)) {
            LoadingScreen()
            return
        }

        val context = LocalContext.current
        val navigator = LocalNavigator.currentOrThrow

        Scaffold(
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
                replace(it, SourcePreferencesFragment.getInstance(sourceId), "source_prefs_$sourceId")
            }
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
            sourceScreen.forEach { pref ->
                pref.isIconSpaceReserved = false
                pref.isSingleLineTitle = false
                if (pref is DialogPreference && pref.dialogTitle.isNullOrEmpty()) {
                    pref.dialogTitle = pref.title
                }

                // Apply incognito IME for EditTextPreference
                if (pref is EditTextPreference) {
                    val setListener = pref.getOnBindEditTextListener()
                    pref.setOnBindEditTextListener {
                        setListener?.onBindEditText(it)
                        it.setIncognito(lifecycleScope)
                    }
                }
            }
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

        return sourceScreen
    }

    private fun bindOfficialNoxAdultPreferences(sourceScreen: PreferenceScreen) {
        val noxManager = Injekt.get<NoxSiteAccountManager>()
        val adultSwitch = sourceScreen.findPreference<SwitchPreferenceCompat>(NoxSiteAccountManager.PREF_ADULT_ENABLED)
        val catalogModePref = sourceScreen.findPreference<ListPreference>(NoxSiteAccountManager.PREF_CATALOG_MODE)

        val currentEnabled = noxManager.adultCatalogEnabled.value
        val currentMode = noxManager.adultCatalogMode.value
        adultSwitch?.isChecked = currentEnabled
        catalogModePref?.value = currentMode

        var syncingWidgets = false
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
            val targetMode = if (!enable) {
                "normal"
            } else {
                val curr = catalogModePref?.value ?: currentMode
                if (curr == "adult" || curr == "all") curr else "all"
            }
            syncingWidgets = true
            try {
                if (catalogModePref != null && catalogModePref.value != targetMode) {
                    catalogModePref.value = targetMode
                }
            } finally {
                syncingWidgets = false
            }
            noxManager.setAdultCatalogConfig(enabled = enable, mode = targetMode)
            true
        }

        catalogModePref?.setOnPreferenceChangeListener { _, newValue ->
            if (syncingWidgets) return@setOnPreferenceChangeListener true
            val mode = newValue?.toString()?.lowercase() ?: "normal"
            val wantsAdult = mode == "adult" || mode == "all"
            if (wantsAdult && noxManager.session.value == null) {
                requireContext().toast(requireContext().stringResource(MR.strings.nox_adult_sign_in_enable))
                return@setOnPreferenceChangeListener false
            }
            if (wantsAdult && !noxManager.isAdultAccountEligible()) {
                requireContext().toast(requireContext().stringResource(MR.strings.nox_adult_blocked_minor))
                return@setOnPreferenceChangeListener false
            }
            syncingWidgets = true
            try {
                if (adultSwitch != null && adultSwitch.isChecked != wantsAdult) {
                    adultSwitch.isChecked = wantsAdult
                }
            } finally {
                syncingWidgets = false
            }
            noxManager.setAdultCatalogConfig(enabled = wantsAdult, mode = if (wantsAdult) mode else "normal")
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
