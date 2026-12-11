package com.mogs.scanner

import android.content.Context
import android.os.Bundle
import android.util.Log
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.viewModels
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.Surface
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.lifecycle.lifecycleScope
import com.mogs.scanner.core.model.PageAutosave
import com.mogs.scanner.core.model.PageId
import com.mogs.scanner.core.model.PageRepository
import com.mogs.scanner.feature.camera.CameraViewModel
import com.mogs.scanner.feature.camera.ui.CameraScreen
import com.mogs.scanner.feature.editor.EditorViewModel
import com.mogs.scanner.feature.editor.proxy.PageProxy
import com.mogs.scanner.feature.editor.ui.EditorScreen
import com.mogs.scanner.feature.pages.PagesScreen
import com.mogs.scanner.feature.pages.PagesViewModel
import com.mogs.scanner.feature.pages.imports.PageImporter
import com.mogs.scanner.ui.theme.MogsTheme
import dagger.hilt.android.AndroidEntryPoint
import dagger.hilt.android.EntryPointAccessors
import dagger.hilt.android.qualifiers.ApplicationContext
import java.io.File
import javax.inject.Inject
import kotlinx.coroutines.launch

/**
 * Single-activity shell. The launch destination is the camera; a "Pages" action switches to the
 * T-06 grid. The switch is a two-state `rememberSaveable` value, not a navigation graph: this
 * slice adds one reachable screen, and the template's Navigation dependency was never added.
 */
@AndroidEntryPoint
class MainActivity : ComponentActivity() {

    @Inject
    @ApplicationContext
    lateinit var appContext: Context

    private val repository: PageRepository by lazy {
        EntryPointAccessors.fromApplication(appContext, StorageEntryPoint::class.java).pageRepository()
    }

    private val pageAutosave: PageAutosave by lazy {
        EntryPointAccessors.fromApplication(appContext, StorageEntryPoint::class.java).pageAutosave()
    }

    private val pageProxy: PageProxy by lazy {
        PageProxy(
            EntryPointAccessors.fromApplication(appContext, StorageEntryPoint::class.java)
                .derivedArtifactCache(),
        )
    }

    private val editorViewModel: EditorViewModel by viewModels {
        EditorViewModel.factory(repository, pageAutosave, pageProxy)
    }

    private val cameraViewModel: CameraViewModel by viewModels {
        CameraViewModel.factory(application, repository)
    }

    private val pagesViewModel: PagesViewModel by viewModels {
        PagesViewModel.factory(
            repository = repository,
            importer = PageImporter(
                context = application,
                repository = repository,
                pagesRoot = File(application.filesDir, "pages"),
                importTempRoot = File(application.cacheDir, "import-tmp"),
            ),
        )
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        Log.d(TAG, "started; package=${appContext.packageName}")
        enableEdgeToEdge()
        setContent {
            MogsTheme {
                Surface(modifier = Modifier.fillMaxSize()) {
                    var screen by rememberSaveable { mutableStateOf(AppScreen.CAMERA.name) }
                    var editorPageId by rememberSaveable { mutableStateOf<String?>(null) }
                    LaunchedEffect(screen, editorPageId) {
                        if (screen == AppScreen.EDITOR.name) {
                            editorPageId?.let { editorViewModel.openPage(PageId(it)) }
                        }
                    }
                    when (screen) {
                        AppScreen.PAGES.name -> PagesScreen(
                            viewModel = pagesViewModel,
                            onBack = { screen = AppScreen.CAMERA.name },
                            onOpenPage = { pageId ->
                                editorPageId = pageId.value
                                editorViewModel.openPage(pageId)
                                screen = AppScreen.EDITOR.name
                            },
                        )

                        AppScreen.EDITOR.name -> EditorScreen(
                            viewModel = editorViewModel,
                            onBack = {
                                lifecycleScope.launch { pageAutosave.flush() }
                                screen = AppScreen.PAGES.name
                            },
                        )

                        else -> CameraScreen(
                            viewModel = cameraViewModel,
                            onOpenPages = { screen = AppScreen.PAGES.name },
                        )
                    }
                }
            }
        }
    }

    override fun onStop() {
        super.onStop()
        // T-06 autosave contract: a debounced edit that the timer already accepted must be written
        // before the app can be backgrounded and killed. With no editor yet the pending set is
        // empty, so this is a cheap no-op; T-07's edits land in the same singleton.
        lifecycleScope.launch { pageAutosave.flush() }
    }

    private enum class AppScreen { CAMERA, PAGES, EDITOR }

    private companion object {
        const val TAG = "Mogs"
    }
}
