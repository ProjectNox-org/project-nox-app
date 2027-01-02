package eu.kanade.tachiyomi.ui.category

import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.util.fastMap
import androidx.lifecycle.viewmodel.compose.viewModel
import cafe.adriel.voyager.navigator.LocalNavigator
import cafe.adriel.voyager.navigator.currentOrThrow
import eu.kanade.domain.ui.UiPreferences
import eu.kanade.domain.ui.model.AppBackgroundStyle
import eu.kanade.presentation.category.CategoryScreen
import eu.kanade.presentation.category.components.CategoryCreateDialog
import eu.kanade.presentation.category.components.CategoryDeleteDialog
import eu.kanade.presentation.category.components.CategoryRenameDialog
import eu.kanade.presentation.theme.background.LocalNoxBackgroundActive
import eu.kanade.presentation.theme.background.NoxAppBackground
import eu.kanade.presentation.util.Screen
import eu.kanade.tachiyomi.util.system.toast
import kotlinx.coroutines.flow.collectLatest
import tachiyomi.presentation.core.screens.LoadingScreen
import tachiyomi.presentation.core.util.collectAsState as collectPrefAsState
import uy.kohesive.injekt.Injekt
import uy.kohesive.injekt.api.get

class CategoryScreen : Screen() {

    @Composable
    override fun Content() {
        val context = LocalContext.current
        val navigator = LocalNavigator.currentOrThrow
        val viewModel = viewModel<CategoryViewModel>()

        val state by viewModel.state.collectAsState()
        val uiPreferences = remember { Injekt.get<UiPreferences>() }
        val backgroundStyle by uiPreferences.appBackgroundStyle.collectPrefAsState()
        val isBackgroundActive = backgroundStyle != AppBackgroundStyle.NONE

        CompositionLocalProvider(LocalNoxBackgroundActive provides isBackgroundActive) {
            NoxAppBackground(
                modifier = Modifier.fillMaxSize(),
                animationsOverride = if (navigator.lastItem != this) false else null,
            ) {
                if (state is CategoryScreenState.Loading) {
                    LoadingScreen()
                    return@NoxAppBackground
                }

                val successState = state as CategoryScreenState.Success

                CategoryScreen(
                    state = successState,
                    onClickCreate = { viewModel.showDialog(CategoryDialog.Create) },
                    onClickRename = { viewModel.showDialog(CategoryDialog.Rename(it)) },
                    onClickDelete = { viewModel.showDialog(CategoryDialog.Delete(it)) },
                    onChangeOrder = viewModel::changeOrder,
                    navigateUp = navigator::pop,
                )

                when (val dialog = successState.dialog) {
                    null -> {}
                    CategoryDialog.Create -> {
                        CategoryCreateDialog(
                            onDismissRequest = viewModel::dismissDialog,
                            onCreate = viewModel::createCategory,
                            categories = successState.categories.fastMap { it.name },
                        )
                    }
                    is CategoryDialog.Rename -> {
                        CategoryRenameDialog(
                            onDismissRequest = viewModel::dismissDialog,
                            onRename = { viewModel.renameCategory(dialog.category, it) },
                            categories = successState.categories.fastMap { it.name },
                            category = dialog.category.name,
                        )
                    }
                    is CategoryDialog.Delete -> {
                        CategoryDeleteDialog(
                            onDismissRequest = viewModel::dismissDialog,
                            onDelete = { viewModel.deleteCategory(dialog.category.id) },
                            category = dialog.category.name,
                        )
                    }
                }
            }
        }

        LaunchedEffect(Unit) {
            viewModel.events.collectLatest { event ->
                if (event is CategoryEvent.LocalizedMessage) {
                    context.toast(event.stringRes)
                }
            }
        }
    }
}
