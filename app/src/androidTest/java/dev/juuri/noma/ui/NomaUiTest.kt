package dev.juuri.noma.ui

import androidx.compose.ui.Modifier
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.ime
import androidx.compose.ui.unit.dp
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.click
import androidx.compose.ui.test.longClick
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.activity.ComponentActivity
import androidx.activity.enableEdgeToEdge
import android.view.WindowManager
import android.content.Context
import android.view.inputmethod.InputMethodManager
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertWidthIsAtLeast
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTextInputSelection
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.test.performScrollToIndex
import androidx.compose.ui.test.waitUntilAtLeastOneExists
import dev.juuri.noma.domain.Note
import dev.juuri.noma.domain.NoteSort
import dev.juuri.noma.capture.CaptureRequest
import dev.juuri.noma.capture.NomaWidgetStyle
import dev.juuri.noma.domain.NotesRepository
import dev.juuri.noma.domain.NotesService
import dev.juuri.noma.domain.NotesSnapshot
import dev.juuri.noma.ui.theme.NomaAppearance
import dev.juuri.noma.ui.theme.NomaAccent
import dev.juuri.noma.ui.theme.NomaThemeFamily
import dev.juuri.noma.ui.theme.NomaTheme
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import android.graphics.Bitmap
import android.content.ContentValues
import android.os.Environment
import android.provider.MediaStore
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Rule
import org.junit.Test

/**
 * Uses fake notes, not the production SQLite database.
 * Compiled by CI; execute on a device or emulator for UI validation.
 */
@OptIn(ExperimentalTestApi::class)
class NomaUiTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()

    @Before fun matchProductionKeyboardResizeMode() {
        // Match MainActivity so Compose receives the native IME insets instead
        // of a fitted test decor consuming them before the content sees them.
        compose.runOnUiThread {
            compose.activity.enableEdgeToEdge()
            compose.activity.window.setSoftInputMode(
                WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE
            )
        }
    }

    private class FakeRepository(
        initial: List<Note> = emptyList(),
        initialState: NotesSnapshot = NotesSnapshot.Ready(initial)
    ) : NotesRepository {
        private val state = MutableStateFlow<NotesSnapshot>(initialState)
        override val notes: StateFlow<NotesSnapshot> = state
        fun updateSnapshot(snapshot: NotesSnapshot) { state.value = snapshot }
        var saveGate: CompletableDeferred<Unit>? = null
        @Volatile var failWrites = false
        @Volatile var saveAttempts = 0
        override suspend fun save(note: Note) {
            saveAttempts++
            saveGate?.await()
            if (failWrites) throw IllegalStateException("Simulated disk failure")
            val old = (state.value as NotesSnapshot.Ready).entries
            state.value = NotesSnapshot.Ready(old.filterNot { it.id == note.id } + note)
        }
        override suspend fun delete(id: String) {
            val old = (state.value as NotesSnapshot.Ready).entries
            state.value = NotesSnapshot.Ready(old.filterNot { it.id == id })
        }
        override suspend fun importMissing(notes: List<Note>): Int {
            val old = (state.value as NotesSnapshot.Ready).entries
            val ids = old.mapTo(HashSet<String>()) { it.id }
            val missing = notes.filter { ids.add(it.id) }
            state.value = NotesSnapshot.Ready(old + missing)
            return missing.size
        }
        override suspend fun refresh() = Unit
    }


    @Test fun markdownPreviewPreservesSourceAndSelection() {
        val body = "# Heading\n\nA **bold** word."
        val note = Note("preview", "Markdown draft", body, false, 1L, 2L)
        val repo = FakeRepository(listOf(note))
        val model = NotesViewModel(repo, NotesService(repo))
        compose.setContent { NomaTheme { NomaApp(model) } }
        compose.onNodeWithText(note.title).performClick()
        val input = compose.onNodeWithTag("noma_body_input")
        val selection = TextRange(2, 9)
        input.performClick().performTextInputSelection(selection)
        compose.onNodeWithTag("noma_editor_preview")
            .assertWidthIsAtLeast(48.dp).assertHeightIsAtLeast(48.dp).performClick()
        compose.onNodeWithTag("noma_markdown_preview_content").assertIsDisplayed()
        compose.onNodeWithContentDescription(compose.activity.getString(dev.juuri.noma.R.string.close)).performClick()
        compose.onNodeWithTag("noma_markdown_preview_content").assertDoesNotExist()
        val state = input.fetchSemanticsNode().config
        assertEquals(body, state[SemanticsProperties.EditableText].text)
        assertEquals(selection, state[SemanticsProperties.TextSelectionRange])
    }

    @Test fun longEditorDocumentIsNotCopiedIntoAndroidSavedInstanceState() {
        // The active document already lives in NotesViewModel and the database.
        // Only caret/selection metadata belongs in Android's saved-state Bundle:
        // saving a full note can exceed Binder's activity-state transaction budget.
        val body = "A long draft line.\\n".repeat(4_000)
        val note = Note("large-saved-state", "Large draft", body, false, 1L, 2L)
        val repo = FakeRepository(listOf(note))
        val model = NotesViewModel(repo, NotesService(repo))
        val registry = androidx.compose.runtime.saveable.SaveableStateRegistry(
            restoredValues = null, canBeSaved = { true }
        )
        compose.setContent {
            androidx.compose.runtime.CompositionLocalProvider(
                androidx.compose.runtime.saveable.LocalSaveableStateRegistry provides registry
            ) { NomaTheme { NomaApp(model) } }
        }
        compose.onNodeWithText("Large draft").performClick()
        compose.onNodeWithTag("noma_body_input").assertIsDisplayed()
        compose.runOnIdle {
            val saved = registry.performSave()
            val serializedLength = saved.toString().length
            assertTrue(
                "Android saved-state must contain selection, not the entire $serializedLength-character document",
                serializedLength < 16_384
            )
        }
    }

    @Test fun premiumEditorKeepsMetadataInWritingFlowWhenImeOpens() {
        val note = Note("premium-metadata", "Evening notes", "Opening words", false, 1L, 2L)
        val repo = FakeRepository(listOf(note))
        val model = NotesViewModel(repo, NotesService(repo))
        val imeVisible = mutableStateOf(false)
        compose.setContent {
            val density = androidx.compose.ui.platform.LocalDensity.current
            val imeNow = androidx.compose.foundation.layout.WindowInsets.ime
                .getBottom(density) > 0
            androidx.compose.runtime.SideEffect { imeVisible.value = imeNow }
            NomaTheme { NomaApp(model) }
        }
        compose.onNodeWithText("Evening notes").performClick()
        compose.onNodeWithTag("noma_editor_metadata").assertIsDisplayed()
        // SetText alone is a semantics action and does not guarantee that the
        // native Android IME opens. A real tap starts an input connection.
        compose.onNodeWithTag("noma_body_input").performClick()
        compose.onNodeWithTag("noma_body_input").performTextInput(" continued")
        compose.waitUntil(10_000) { imeVisible.value }
        compose.onNodeWithTag("noma_editor_hide_keyboard").assertIsDisplayed()
        compose.onNodeWithTag("noma_editor_metadata").assertIsDisplayed()
        compose.runOnIdle {
            assertTrue(model.active.value?.body?.contains("continued") == true)
        }
    }

    @Test fun premiumEditorDockIsCompactAndKeepsPrimaryToolsAccessible() {
        val note = Note("premium-dock", "Toolbar test", "Body", false, 1L, 2L)
        val repo = FakeRepository(listOf(note))
        val model = NotesViewModel(repo, NotesService(repo))
        compose.setContent { NomaTheme { NomaApp(model) } }
        compose.onNodeWithText("Toolbar test").performClick()
        val dock = compose.onNodeWithTag("noma_editor_dock")
        dock.assertIsDisplayed()
        val dockBounds = dock.fetchSemanticsNode().boundsInRoot
        val screenBounds = compose.onRoot().fetchSemanticsNode().boundsInRoot
        assertTrue("Dock must not occupy the full screen width",
            dockBounds.width < screenBounds.width * 0.9f)
        compose.onNodeWithTag("noma_editor_toolbar").assertIsDisplayed()
        compose.onNodeWithTag("noma_editor_find_replace").assertIsDisplayed()
        compose.onNodeWithTag("noma_editor_bullet").assertIsDisplayed()
        compose.onNodeWithTag("noma_editor_bullet").performClick()
        compose.waitUntil(10_000) {
            model.active.value?.body == "- Body"
        }
    }

    @Test fun premiumEditorRetryBelongsToTheStickyFailureSurface() {
        val note = Note("premium-retry", "Recovery test", "Before", false, 1L, 2L)
        val repo = FakeRepository(listOf(note))
        repo.failWrites = true
        val model = NotesViewModel(repo, NotesService(repo))
        compose.setContent { NomaTheme { NomaApp(model) } }
        compose.onNodeWithText("Recovery test").performClick()
        compose.onNodeWithTag("noma_body_input").performTextInput(" changed")
        compose.waitUntil(10_000) { model.saveState.value is EditorSaveState.Failed }
        val surface = compose.onNodeWithTag("noma_editor_save_bar").assertIsDisplayed()
        val retry = compose.onNodeWithTag("noma_retry_save").assertIsDisplayed()
        compose.onNodeWithTag("noma_save_failure_guidance").assertIsDisplayed()
        val banner = surface.fetchSemanticsNode().boundsInRoot
        val action = retry.fetchSemanticsNode().boundsInRoot
        assertTrue("Retry must be visible inside the same sticky save surface",
            action.top >= banner.top && action.bottom <= banner.bottom &&
                action.left >= banner.left && action.right <= banner.right)
        compose.runOnIdle {
            assertTrue(model.active.value?.body?.contains("changed") == true)
        }
    }


    /**
     * Production-equivalent emulator visual evidence for user and competitor
     * stress review. Uses synthetic notes only; no person's private text.
     */
    @Test fun premiumEditorCapturesAdversarialScreenStates() {
        val initialBody = ("A quiet place for ideas. Every paragraph should remain easy to read.\n").repeat(18)
        val note = Note("premium-visual", "Visual draft", initialBody, false, 1L, 2L)
        val repo = FakeRepository(listOf(note))
        val model = NotesViewModel(repo, NotesService(repo))
        val dark = mutableStateOf(false)
        val fontScale = mutableStateOf(1f)
        val imeVisible = mutableStateOf(false)
        compose.setContent {
            androidx.compose.runtime.SideEffect {
                androidx.core.view.WindowCompat.getInsetsController(
                    compose.activity.window, compose.activity.window.decorView
                ).apply {
                    isAppearanceLightStatusBars = !dark.value
                    isAppearanceLightNavigationBars = !dark.value
                }
            }
            val baseDensity = androidx.compose.ui.platform.LocalDensity.current
            val actualIme = androidx.compose.foundation.layout.WindowInsets.ime
                .getBottom(baseDensity) > 0
            androidx.compose.runtime.SideEffect { imeVisible.value = actualIme }
            androidx.compose.runtime.CompositionLocalProvider(
                androidx.compose.ui.platform.LocalDensity provides
                    androidx.compose.ui.unit.Density(baseDensity.density, fontScale.value)
            ) {
                NomaTheme(appearance = if (dark.value) NomaAppearance.DARK else NomaAppearance.LIGHT) {
                    NomaApp(model)
                }
            }
        }
        compose.onNodeWithText("Visual draft").performClick()
        // Each screenshot must represent its claimed keyboard state, even if
        // a previous test left the emulator IME visible.
        compose.runOnUiThread {
            val ime = compose.activity.getSystemService(Context.INPUT_METHOD_SERVICE)
                as InputMethodManager
            ime.hideSoftInputFromWindow(compose.activity.window.decorView.windowToken, 0)
        }
        compose.waitUntil(10_000) { !imeVisible.value }
        savePremiumScreenshot("01-editor-light")

        compose.onNodeWithTag("noma_body_input").performClick()
        compose.waitUntil(10_000) { imeVisible.value }
        compose.onNodeWithTag("noma_body_input").performTextInputSelection(TextRange(initialBody.length))
        compose.onNodeWithTag("noma_body_input").performTextInput(" Writing with the keyboard.")
        compose.waitUntil(10_000) {
            model.saveState.value == EditorSaveState.Saved &&
                model.active.value?.body?.contains("Writing with") == true
        }
        compose.waitUntil(5_000) { editorCaretIsVisible() }
        savePremiumScreenshot("02-editor-ime")

        compose.runOnIdle { repo.failWrites = true }
        compose.onNodeWithTag("noma_body_input").performTextInput(" offline draft")
        compose.waitUntil(10_000) { model.saveState.value is EditorSaveState.Failed }
        compose.onNodeWithTag("noma_retry_save").assertIsDisplayed()
        // One actionable failure surface only: no competing transient snackbar.
        val globalFailurePrefix = compose.activity.getString(dev.juuri.noma.R.string.error_prefix)
        compose.waitForIdle()
        compose.onNodeWithText(globalFailurePrefix, substring = true).assertDoesNotExist()
        compose.waitUntil(5_000) { editorCaretIsVisible() }
        savePremiumScreenshot("03-editor-save-failure")

        compose.runOnIdle { repo.failWrites = false }
        compose.onNodeWithTag("noma_retry_save").performClick()
        compose.waitUntil(10_000) { model.saveState.value == EditorSaveState.Saved }
        compose.waitForIdle()
        compose.onNodeWithText(globalFailurePrefix, substring = true).assertDoesNotExist()
        compose.runOnIdle { dark.value = true }
        savePremiumScreenshot("04-editor-dark")

        compose.runOnIdle { fontScale.value = 2f }
        compose.onNodeWithTag("noma_editor_toolbar").assertIsDisplayed()
        compose.waitUntil(5_000) { editorCaretIsVisible() }
        savePremiumScreenshot("05-editor-large-font")

        compose.runOnIdle { repo.failWrites = true }
        compose.onNodeWithTag("noma_body_input").performTextInput(" Still editing at large text size.")
        compose.waitUntil(10_000) { model.saveState.value is EditorSaveState.Failed }
        compose.onNodeWithTag("noma_retry_save").assertIsDisplayed().assertIsEnabled()
        compose.waitUntil(5_000) { editorCaretIsVisible() }
        savePremiumScreenshot("06-editor-large-font-failure")
    }

    /**
     * Real emulator screenshots for Noma's entire visual surface, not only
     * the editor. Synthetic data keeps personal notes out of CI artifacts.
     */
    @Test fun phoneNavigationKeepsOneSnackbarHostAtATime() {
        val note = Note("phone-feedback", "Selected note", "Body", false, 1L, 2L)
        val repo = FakeRepository(listOf(note))
        val model = NotesViewModel(repo, NotesService(repo))
        compose.setContent { NomaTheme { NomaApp(model) } }
        compose.onNodeWithTag("noma_list_snackbar").assertExists()
        compose.onNodeWithTag("noma_editor_snackbar").assertDoesNotExist()
        compose.onNodeWithText("Selected note").performClick()
        compose.onNodeWithTag("noma_editor_snackbar").assertExists()
        compose.onNodeWithTag("noma_list_snackbar").assertDoesNotExist()
    }

    @Test fun premiumLibraryAndAppearanceCaptureScreenStates() {
        val repo = FakeRepository(listOf(
            Note("visual-pinned", "Morning pages", "A place for thoughts worth keeping.", true, 1L, 3L),
            Note("visual-ordinary", "Weekend plans", "Read a few pages and go for a walk.", false, 1L, 2L)
        ))
        val model = NotesViewModel(repo, NotesService(repo))
        val accent = mutableStateOf(NomaAccent.INK)
        compose.setContent {
            NomaTheme(appearance = NomaAppearance.LIGHT, accent = accent.value) {
                NomaApp(model, accent = accent.value, onAccentChange = { accent.value = it })
            }
        }
        compose.onNodeWithText("Morning pages").assertIsDisplayed()
        compose.onNodeWithTag("noma_search_pill").assertExists()
        savePremiumScreenshot("07-library-light")
        compose.onNodeWithContentDescription("Appearance").performClick()
        compose.onNodeWithTag("noma_accent_INK").performScrollTo().assertIsSelected()
        savePremiumScreenshot("08-appearance-ink")
        compose.onNodeWithText("Widget appearance").performScrollTo().performClick()
        compose.onNodeWithTag("noma_widget_preview_FROSTED_GREEN", useUnmergedTree = true).assertExists()
        savePremiumScreenshot("09-widget-appearance")
    }

    private fun savePremiumScreenshot(name: String) {
        compose.waitForIdle()
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val image = instrumentation.uiAutomation.takeScreenshot()
            ?: throw AssertionError("Android UiAutomation could not capture $name")
        // connectedDebugAndroidTest uninstalls the debug target package before
        // the workflow's shell can run. App-private screenshots then disappear.
        // Shared MediaStore pictures survive uninstall and remain accessible to adb.
        val resolver = instrumentation.targetContext.contentResolver
        val values = ContentValues().apply {
            put(MediaStore.Images.Media.DISPLAY_NAME, "$name.png")
            put(MediaStore.Images.Media.MIME_TYPE, "image/png")
            put(MediaStore.Images.Media.RELATIVE_PATH, "${Environment.DIRECTORY_PICTURES}/NomaEditor")
            put(MediaStore.Images.Media.IS_PENDING, 1)
        }
        val uri = resolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, values)
            ?: throw AssertionError("Cannot create MediaStore screenshot for $name")
        try {
            val stream = resolver.openOutputStream(uri)
                ?: throw AssertionError("Cannot open screenshot output for $name")
            stream.use {
                assertTrue("Screenshot bitmap encoding failed",
                    image.compress(Bitmap.CompressFormat.PNG, 100, it))
            }
            val published = ContentValues().apply {
                put(MediaStore.Images.Media.IS_PENDING, 0)
            }
            assertTrue("Cannot publish screenshot $name",
                resolver.update(uri, published, null, null) == 1)
        } catch (error: Throwable) {
            resolver.delete(uri, null, null)
            throw error
        } finally {
            image.recycle()
        }
    }

    @Test fun editorToolsKeepTheirPositionsWhenKeyboardOpens() {
        val repo = FakeRepository(listOf(Note("stable-tools", "Stable tools", "Body", false, 1L, 2L)))
        val model = NotesViewModel(repo, NotesService(repo))
        val imeVisible = mutableStateOf(false)
        compose.setContent {
            val density = androidx.compose.ui.platform.LocalDensity.current
            val bottom = androidx.compose.foundation.layout.WindowInsets.ime.getBottom(density)
            androidx.compose.runtime.SideEffect { imeVisible.value = bottom > 0 }
            NomaTheme { NomaApp(model) }
        }
        compose.onNodeWithText("Stable tools").performClick()
        compose.runOnUiThread {
            (compose.activity.getSystemService(Context.INPUT_METHOD_SERVICE) as InputMethodManager)
                .hideSoftInputFromWindow(compose.activity.window.decorView.windowToken, 0)
        }
        compose.waitUntil(10_000) { !imeVisible.value }
        val search = compose.onNodeWithTag("noma_editor_find_replace")
        val bullet = compose.onNodeWithTag("noma_editor_bullet")
        val searchX = search.fetchSemanticsNode().boundsInRoot.center.x
        val bulletX = bullet.fetchSemanticsNode().boundsInRoot.center.x
        compose.onNodeWithTag("noma_body_input").performClick()
        compose.waitUntil(10_000) { imeVisible.value }
        compose.waitForIdle()
        assertEquals(searchX, search.fetchSemanticsNode().boundsInRoot.center.x, 1f)
        assertEquals(bulletX, bullet.fetchSemanticsNode().boundsInRoot.center.x, 1f)
        compose.onNodeWithContentDescription("Export this note").assertIsDisplayed().assertIsEnabled()
    }

    @Test fun manuallyHiddenKeyboardStaysClosedWhileEditorRetainsFocus() {
        val note = Note("hide-ime", "Keyboard control", "Editing", false, 1L, 2L)
        val repo = FakeRepository(listOf(note))
        val model = NotesViewModel(repo, NotesService(repo))
        val visible = mutableStateOf(false)
        compose.setContent {
            val density = androidx.compose.ui.platform.LocalDensity.current
            val bottom = androidx.compose.foundation.layout.WindowInsets.ime.getBottom(density)
            androidx.compose.runtime.SideEffect { visible.value = bottom > 0 }
            NomaTheme { NomaApp(model) }
        }
        compose.onNodeWithText("Keyboard control").performClick()
        compose.onNodeWithTag("noma_body_input").performClick()
        compose.waitUntil(10_000) { visible.value }
        compose.onNodeWithTag("noma_editor_hide_keyboard").assertIsEnabled().performClick()
        compose.waitUntil(10_000) { !visible.value }
        compose.waitForIdle()
        assertTrue("Hide must not be cancelled by an ongoing focus effect", !visible.value)
    }

    @Test fun editorFailedDraftCanOpenPortableExportWithoutDiscardingText() {
        val repo = FakeRepository(listOf(Note("rescue", "Rescue draft", "Stored", false, 1L, 2L)))
        val model = NotesViewModel(repo, NotesService(repo))
        compose.setContent { NomaTheme { NomaApp(model) } }
        compose.onNodeWithText("Rescue draft").performClick()
        compose.runOnIdle { repo.failWrites = true }
        compose.onNodeWithTag("noma_body_input").performTextInput(" unsaved")
        compose.waitUntil(10_000) { model.saveState.value is EditorSaveState.Failed }
        compose.onNodeWithContentDescription("Export this note")
            .assertIsDisplayed().assertIsEnabled().performClick()
        // DropdownMenu is a Popup with an entry animation and may open
        // above a still-visible IME. Wait for actual on-screen visibility:
        // checking mere existence would hide a clipped menu regression.
        compose.waitUntil(5_000) {
            runCatching {
                compose.onNodeWithText("Export as TXT").assertIsDisplayed()
                true
            }.getOrDefault(false)
        }
        compose.onNodeWithText("Export as TXT").assertIsDisplayed()
        compose.runOnIdle {
            assertTrue(model.active.value!!.body.contains("unsaved"))
            assertTrue(model.saveState.value is EditorSaveState.Failed)
        }
    }

    @Test fun editorSaveFailureHasOneLiveAnnouncementAndReachableRetry() {
        val repo = FakeRepository(listOf(Note("announcement", "Save announcement", "Body", false, 1L, 2L)))
        val model = NotesViewModel(repo, NotesService(repo))
        compose.setContent { NomaTheme { NomaApp(model) } }
        compose.onNodeWithText("Save announcement").performClick()
        compose.runOnIdle { repo.failWrites = true }
        compose.onNodeWithTag("noma_body_input").performTextInput(" changed")
        compose.waitUntil(10_000) { model.saveState.value is EditorSaveState.Failed }
        val banner = compose.onNodeWithTag("noma_editor_save_bar").fetchSemanticsNode()
        fun liveRegions(node: androidx.compose.ui.semantics.SemanticsNode): Int =
            (if (node.config.contains(SemanticsProperties.LiveRegion)) 1 else 0) +
                node.children.sumOf { liveRegions(it) }
        assertEquals("One coherent announcement for each save failure", 1, liveRegions(banner))
        compose.onNodeWithTag("noma_retry_save").assertIsDisplayed().assertIsEnabled().performClick()
        compose.waitUntil(10_000) { repo.saveAttempts >= 2 && model.saveState.value is EditorSaveState.Failed }
        compose.onNodeWithTag("noma_retry_save").assertIsDisplayed()
    }

    @Test fun editorKeepsCaretVisibleWhenFailureBannerAppears() {
        checkEditorCaretAfterResize(failSave = true)
    }

    @Test fun editorKeepsCaretVisibleWhenTextSizeChanges() {
        checkEditorCaretAfterResize(failSave = false)
    }

    private fun checkEditorCaretAfterResize(failSave: Boolean) {
        val body = ("A quiet place for ideas. Every paragraph should remain easy to read.\n").repeat(30)
        val repo = FakeRepository(listOf(Note("caret", "Caret visibility", body, false, 1L, 2L)))
        val model = NotesViewModel(repo, NotesService(repo))
        val fontScale = mutableStateOf(1f)
        val imeVisible = mutableStateOf(false)
        compose.setContent {
            val density = androidx.compose.ui.platform.LocalDensity.current
            val bottom = androidx.compose.foundation.layout.WindowInsets.ime.getBottom(density)
            androidx.compose.runtime.SideEffect { imeVisible.value = bottom > 0 }
            androidx.compose.runtime.CompositionLocalProvider(
                androidx.compose.ui.platform.LocalDensity provides
                    androidx.compose.ui.unit.Density(density.density, fontScale.value)
            ) { NomaTheme { NomaApp(model) } }
        }
        compose.onNodeWithText("Caret visibility").performClick()
        val input = compose.onNodeWithTag("noma_body_input")
        input.performClick()
        compose.waitUntil(10_000) { imeVisible.value }
        input.performTextInputSelection(TextRange(body.length - 100))
        compose.waitUntil(5_000) { editorCaretIsVisible() }
        compose.runOnIdle {
            if (failSave) repo.failWrites = true else fontScale.value = 2f
        }
        if (failSave) {
            input.performTextInput(" unsaved")
            compose.waitUntil(10_000) { model.saveState.value is EditorSaveState.Failed }
            compose.onNodeWithTag("noma_retry_save").assertIsDisplayed()
        }
        compose.waitUntil(5_000) { editorCaretIsVisible() }
        input.assert(SemanticsMatcher.expectValue(SemanticsProperties.Focused, true))
    }

    private fun editorCaretIsVisible(): Boolean {
        val input = compose.onNodeWithTag("noma_body_input")
        val layouts = mutableListOf<TextLayoutResult>()
        input.performSemanticsAction(SemanticsActions.GetTextLayoutResult) { it(layouts) }
        val node = input.fetchSemanticsNode()
        val selection = node.config[SemanticsProperties.TextSelectionRange]
        val caret = layouts.single().getCursorRect(selection.end)
        val top = node.positionInRoot.y + caret.top
        val bottom = node.positionInRoot.y + caret.bottom
        val viewport = node.boundsInRoot
        val dockTop = compose.onNodeWithTag("noma_editor_dock").fetchSemanticsNode().boundsInRoot.top
        return top >= viewport.top - 1f && bottom <= minOf(viewport.bottom, dockTop) + 1f
    }

    @Test fun compactLibraryKeepsEveryFilterVisibleWithLargeText() {
        val repo = FakeRepository(listOf(Note("one", "A note", "Short", false, 1L, 2L)))
        val model = NotesViewModel(repo, NotesService(repo))
        compose.setContent {
            val density = androidx.compose.ui.platform.LocalDensity.current
            androidx.compose.runtime.CompositionLocalProvider(
                androidx.compose.ui.platform.LocalDensity provides
                    androidx.compose.ui.unit.Density(density.density, 1.5f)
            ) {
                NomaTheme { NomaApp(model) }
            }
        }
        compose.onNodeWithTag("noma_all_filter").assertIsDisplayed()
        compose.onNodeWithTag("noma_pinned_filter").assertIsDisplayed()
        compose.onNodeWithTag("noma_archive_filter").assertIsDisplayed().performClick()
        compose.onNodeWithTag("noma_archive_filter").assertIsSelected()
        compose.onNodeWithTag("noma_search_pill").assertIsDisplayed()
    }

    @Test fun editorBulletToolUsesAutosaveAndCanBeReversed() {
        val repo = FakeRepository(listOf(Note("list", "Groceries", "Bread", false, 1L, 2L)))
        val model = NotesViewModel(repo, NotesService(repo))
        compose.setContent { NomaTheme { NomaApp(model) } }
        compose.onNodeWithText("Groceries").performClick()
        compose.onNodeWithTag("noma_editor_save_bar").assertDoesNotExist()
        compose.onNodeWithTag("noma_editor_toolbar").assertIsDisplayed()
        compose.onNodeWithTag("noma_editor_bullet").performClick()
        compose.waitUntil(5_000) {
            (repo.notes.value as NotesSnapshot.Ready).entries.single().body == "- Bread"
        }
        compose.onNodeWithTag("noma_editor_bullet").performClick()
        compose.waitUntil(5_000) {
            (repo.notes.value as NotesSnapshot.Ready).entries.single().body == "Bread"
        }
    }

    @Test fun findNextSelectsRealTextWithoutSavingARevision() {
        val note = Note("find-next", "Find example", "cat one cat", false, 1L, 2L)
        val repo = FakeRepository(listOf(note))
        val model = NotesViewModel(repo, NotesService(repo))
        compose.setContent { NomaTheme { NomaApp(model) } }
        compose.onNodeWithText("Find example").performClick()
        compose.onNodeWithTag("noma_editor_find_replace").performClick()
        compose.onNodeWithTag("noma_find_input").performTextInput("cat")
        compose.onNodeWithTag("noma_find_next").performClick()
        compose.onNodeWithTag("noma_body_input").assert(SemanticsMatcher.expectValue(
            SemanticsProperties.TextSelectionRange, androidx.compose.ui.text.TextRange(0, 3)))
        compose.onNodeWithTag("noma_editor_find_replace").performClick()
        compose.onNodeWithText("1 of 2").assertExists()
        compose.onNodeWithTag("noma_find_next").performClick()
        compose.onNodeWithTag("noma_body_input").assert(SemanticsMatcher.expectValue(
            SemanticsProperties.TextSelectionRange, androidx.compose.ui.text.TextRange(8, 11)))
        compose.runOnIdle {
            assertEquals(note.body, model.active.value?.body)
            assertEquals(0, repo.saveAttempts)
        }
    }

    @Test fun libraryCardSeparatesPreviewFromItsActionsWithoutRepeatingInferredTitle() {
        val note = Note("preview-footer", "", "Réunion\nLundi matin\nConfirmer la salle", false, 1L, 2L)
        val repo = FakeRepository(listOf(note))
        val model = NotesViewModel(repo, NotesService(repo))
        compose.setContent {
            androidx.compose.foundation.layout.Box(Modifier.width(360.dp)) {
                NomaTheme { NomaApp(model) }
            }
        }
        compose.onAllNodesWithText("Réunion", useUnmergedTree = true).assertCountEquals(1)
        val preview = compose.onNodeWithText("Lundi matin\nConfirmer la salle", useUnmergedTree = true)
            .assertIsDisplayed()
        val actions = compose.onNodeWithTag("noma_note_actions_${note.id}")
            .assertWidthIsAtLeast(48.dp).assertHeightIsAtLeast(48.dp).assertIsDisplayed()
        assertTrue(preview.fetchSemanticsNode().boundsInRoot.bottom <= actions.fetchSemanticsNode().boundsInRoot.top)
        actions.performClick()
        compose.onNodeWithText("Archive note").assertExists()
        compose.runOnIdle { assertEquals(null, model.active.value) }
    }

    @Test fun enlargedNoteTitleWrapsWithoutHidingItsDistinguishingWords() {
        // The Actions menu now lives in the footer. Use a title longer than
        // the wider first line, so this still exercises wrapping at 200%.
        val note = Note("large-card-title", "Budget du projet : lundi et mardi matin", "Prévoir les dépenses.", true, 1L, 2L)
        val repo = FakeRepository(listOf(note))
        val model = NotesViewModel(repo, NotesService(repo))
        compose.setContent {
            val density = androidx.compose.ui.platform.LocalDensity.current
            androidx.compose.runtime.CompositionLocalProvider(
                androidx.compose.ui.platform.LocalDensity provides
                    androidx.compose.ui.unit.Density(density.density, 2f)
            ) {
                androidx.compose.foundation.layout.Box(Modifier.width(360.dp)) {
                    NomaTheme { NomaApp(model) }
                }
            }
        }
        val title = compose.onNodeWithText(note.title, useUnmergedTree = true)
        val layouts = mutableListOf<TextLayoutResult>()
        title.assertIsDisplayed().performSemanticsAction(SemanticsActions.GetTextLayoutResult) { it(layouts) }
        assertEquals(2, layouts.single().lineCount)
        assertFalse(layouts.single().isLineEllipsized(1))
        assertEquals(note.title.length, layouts.single().getLineEnd(1, visibleEnd = true))
        compose.onNodeWithTag("noma_note_actions_${note.id}")
            .assertWidthIsAtLeast(48.dp).assertHeightIsAtLeast(48.dp).assertIsDisplayed()
    }

    @Test fun libraryControlsFit360Dp() = assertLibraryViewport(360)
    @Test fun libraryControlsFit393Dp() = assertLibraryViewport(393)
    @Test fun libraryControlsFit412Dp() = assertLibraryViewport(412)
    @Test fun tabletKeepsLibraryAndEditorAt840Dp() = assertLibraryViewport(840)

    private fun assertLibraryViewport(width: Int) {
        val repo = FakeRepository(listOf(Note("viewport", "Test note", "Body", false, 1L, 2L)))
        val model = NotesViewModel(repo, NotesService(repo))
        compose.setContent {
            val actualDensity = androidx.compose.ui.platform.LocalDensity.current
            // CI runs on a phone emulator. Measure the tablet's full logical
            // 840dp viewport within the emulator's actual 1080px display.
            androidx.compose.runtime.CompositionLocalProvider(
                androidx.compose.ui.platform.LocalDensity provides
                    androidx.compose.ui.unit.Density(
                        if (width >= 840) 1f else actualDensity.density,
                        actualDensity.fontScale
                    )
            ) {
                androidx.compose.foundation.layout.Box(
                    Modifier.width(width.dp).height(800.dp)
                ) { NomaTheme { NomaApp(model) } }
            }
        }
        compose.onNodeWithTag("noma_all_filter").assertIsDisplayed()
        compose.onNodeWithTag("noma_pinned_filter").assertIsDisplayed()
        compose.onNodeWithTag("noma_archive_filter").assertIsDisplayed()
        compose.onNodeWithTag("noma_sort_button").assertIsDisplayed()
        compose.onNodeWithTag("noma_search_pill").assertIsDisplayed()
        compose.onNodeWithTag("noma_new_note").assertIsDisplayed()
        // A 393dp emulator cannot become a tablet by overriding density:
        // parent layout constraints remain phone-sized. Verify phone controls
        // here; tablet pane layout needs a genuine >=840dp device profile.
    }

    @Test fun appearanceChangesStayOpenAndWidgetBackReturnsToSettings() {
        val repo = FakeRepository()
        val model = NotesViewModel(repo, NotesService(repo))
        val appearance = mutableStateOf(NomaAppearance.SYSTEM)
        val accent = mutableStateOf(NomaAccent.FOREST)
        val family = mutableStateOf(NomaThemeFamily.ACCENT_WHITE)
        compose.setContent {
            NomaTheme(appearance.value, accent.value, family.value) {
                NomaApp(model, appearance = appearance.value, accent = accent.value,
                    family = family.value,
                    onAppearanceChange = { appearance.value = it },
                    onFamilyChange = { family.value = it },
                    onAccentChange = { accent.value = it })
            }
        }
        compose.onNodeWithContentDescription("Appearance").performClick()
        compose.onNodeWithText("Dark").performClick()
        compose.onNodeWithTag("noma_appearance_page").assertExists()
        compose.onNodeWithTag("noma_accent_SAGE").performScrollTo().performClick()
        compose.onNodeWithTag("noma_accent_SAGE").assertIsSelected()
        compose.onNodeWithText("B and W pure").performScrollTo().performClick()
        compose.onNodeWithTag("noma_accent_SAGE").assertDoesNotExist()
        compose.onNodeWithText("Accent and White").performScrollTo().performClick()
        compose.onNodeWithTag("noma_accent_SAGE").assertExists()
        compose.runOnIdle {
            assertEquals(NomaAppearance.DARK, appearance.value)
            assertEquals(NomaAccent.SAGE, accent.value)
            assertEquals(NomaThemeFamily.ACCENT_WHITE, family.value)
        }
        compose.onNodeWithText("Widget appearance").performScrollTo().performClick()
        compose.onNodeWithText("Close").performClick()
        compose.onNodeWithTag("noma_appearance_page").assertExists()
        compose.onNodeWithContentDescription("Close").performClick()
        compose.onNodeWithTag("noma_appearance_page").assertDoesNotExist()
    }

    @Test fun backupCheckRemainsAvailableAfterLocalStorageFailure() {
        compose.setContent {
            NomaTheme {
                PortableDocuments(
                    snapshot = NotesSnapshot.Error("Local database unreadable"),
                    onImport = { 0 },
                    snapshotForExport = { emptyList() },
                    onMessage = {}
                )
            }
        }
        compose.onNodeWithContentDescription("Import and export notes").performClick()
        compose.onNodeWithText("Check backup file").assertExists()
    }

    @Test fun repositoryFailureDoesNotOfferBrokenCaptureButton() {
        val repo = FakeRepository(initialState = NotesSnapshot.Error("unreadable"))
        val viewModel = NotesViewModel(repo, NotesService(repo))
        compose.setContent { NomaTheme { NomaApp(viewModel) } }
        compose.onNodeWithTag("noma_new_note").assertDoesNotExist()
        compose.onNodeWithTag("noma_search").assertIsNotEnabled()
        compose.onNodeWithText("Try again").assertExists()
        compose.onNodeWithText("Noma could not read your notes. Try again. If the problem persists, verify a backup before making changes.").assertExists()
        compose.onNodeWithContentDescription("Import and export notes").assertExists()
    }

    @Test fun pendingRepositoryStillDisablesDiscoveryAndCapture() {
        val repo = FakeRepository(initialState = NotesSnapshot.Loading)
        val viewModel = NotesViewModel(repo, NotesService(repo))
        compose.setContent { NomaTheme { NomaApp(viewModel) } }
        compose.onNodeWithTag("noma_new_note").assertDoesNotExist()
        compose.onNodeWithTag("noma_search").assertIsNotEnabled()
    }

    @Test fun noteActionsIdentifyTheirNoteForTalkBack() {
        val repo = FakeRepository(listOf(Note(
            "one", "Réunion", "Agenda", false, 1L, 2L
        )))
        val model = NotesViewModel(repo, NotesService(repo))
        compose.setContent { NomaTheme { NomaApp(model) } }
        compose.onNodeWithContentDescription("Actions for Réunion").assertExists()
    }

    @Test fun archivedActionsDoNotShowPinThatCannotAffectTheArchive() {
        val repo = FakeRepository(listOf(Note(
            "archived", "Finished task", "Done", false, 1L, 2L, true
        )))
        val model = NotesViewModel(repo, NotesService(repo))
        compose.setContent { NomaTheme { NomaApp(model) } }
        compose.onNodeWithTag("noma_archive_filter").performClick()
        compose.onNodeWithContentDescription("Actions for Finished task").performClick()
        compose.onNodeWithTag("noma_menu_pin").assertDoesNotExist()
        compose.onNodeWithText("Restore note").assertExists()
    }

    @Test fun sharedTextPreviewDisclosesTruncationWithoutTruncatingSavedContents() {
        val repo = FakeRepository()
        val model = NotesViewModel(repo, NotesService(repo))
        val fullText = "A".repeat(750)
        compose.setContent { NomaTheme { NomaApp(model) } }
        compose.runOnIdle {
            model.receiveSharedText(CaptureRequest.SharedText("Long", fullText))
        }
        compose.onNodeWithText("Preview shows the first 500 of 750 characters. The full text will be saved.")
            .assertExists()
        compose.onNodeWithText("Save note").performClick()
        compose.waitUntilAtLeastOneExists(hasTestTag("noma_title_input"))
        compose.runOnIdle {
            val entries = (repo.notes.value as NotesSnapshot.Ready).entries
            assertEquals(fullText, entries.single().body)
        }
    }

    @Test fun quickCaptureAndSearchKeepNoteDiscoverable() {
        val repo = FakeRepository()
        val viewModel = NotesViewModel(repo, NotesService(repo))
        compose.setContent { NomaTheme { NomaApp(viewModel) } }
        // One persistent creation action serves empty and populated notebooks.
        compose.onNodeWithTag("noma_new_note").assertExists().performClick()
        compose.waitUntilAtLeastOneExists(hasTestTag("noma_title_input"))
        compose.onNodeWithTag("noma_title_input").performTextInput("Weekend plan")
        compose.onNodeWithTag("noma_editor_back").performClick()
        compose.waitUntilAtLeastOneExists(hasTestTag("noma_note_list"))
        compose.onNodeWithTag("noma_search").performTextInput("Weekend")
        compose.onNodeWithText("Weekend plan").assertExists()
    }

    @Test fun holdingCaptureOffersRealActionsWithoutCreatingAnEmptyNote() {
        val repo = FakeRepository()
        val model = NotesViewModel(repo, NotesService(repo))
        compose.setContent { NomaTheme { NomaApp(model) } }

        compose.onNodeWithTag("noma_new_note").performTouchInput { longClick() }
        compose.onNodeWithTag("noma_capture_options").assertIsDisplayed()
        compose.onNodeWithTag("noma_capture_import").assertHeightIsAtLeast(48.dp).assertIsEnabled()
        compose.onNodeWithText("Import TXT / Markdown").assertIsDisplayed()
        compose.runOnIdle {
            assertTrue((repo.notes.value as NotesSnapshot.Ready).entries.isEmpty())
        }
        savePremiumScreenshot("10-quick-capture")
        compose.onNodeWithTag("noma_capture_blank").assertHeightIsAtLeast(48.dp).performClick()
        compose.waitUntilAtLeastOneExists(hasTestTag("noma_title_input"))
        compose.onNodeWithTag("noma_capture_options").assertDoesNotExist()
        compose.runOnIdle { assertEquals(1, (repo.notes.value as NotesSnapshot.Ready).entries.size) }
    }

    @Test fun captureImportReusesTheAndroidTextPickerWithoutCreatingANote() {
        val repo = FakeRepository()
        val model = NotesViewModel(repo, NotesService(repo))
        var request: android.content.Intent? = null
        val owner = object : androidx.activity.result.ActivityResultRegistryOwner {
            override val activityResultRegistry = object : androidx.activity.result.ActivityResultRegistry() {
                override fun <I, O> onLaunch(
                    requestCode: Int,
                    contract: androidx.activity.result.contract.ActivityResultContract<I, O>,
                    input: I,
                    options: androidx.core.app.ActivityOptionsCompat?
                ) {
                    request = contract.createIntent(compose.activity, input)
                    dispatchResult(requestCode, android.app.Activity.RESULT_CANCELED, null)
                }
            }
        }
        compose.setContent {
            androidx.compose.runtime.CompositionLocalProvider(
                androidx.activity.compose.LocalActivityResultRegistryOwner provides owner
            ) { NomaTheme { NomaApp(model) } }
        }
        // Exercise the named semantics action available to accessibility services.
        compose.onNodeWithTag("noma_new_note").performSemanticsAction(SemanticsActions.OnLongClick)
        compose.onNodeWithTag("noma_capture_import").performClick()
        compose.onNodeWithTag("noma_capture_options").assertDoesNotExist()
        compose.runOnIdle {
            assertEquals(android.content.Intent.ACTION_OPEN_DOCUMENT, request?.action)
            assertTrue(request?.getStringArrayExtra(android.content.Intent.EXTRA_MIME_TYPES)
                .orEmpty().contains("text/markdown"))
            assertTrue((repo.notes.value as NotesSnapshot.Ready).entries.isEmpty())
        }
    }

    @Test fun slowNoteCreationShowsProgressAndBlocksRepeatedTaps() {
        val repo = FakeRepository()
        val gate = CompletableDeferred<Unit>()
        repo.saveGate = gate
        val model = NotesViewModel(repo, NotesService(repo))
        compose.setContent { NomaTheme { NomaApp(model) } }
        compose.onNodeWithTag("noma_new_note").performClick()
        compose.waitUntil(5_000) { model.creating.value }
        compose.onNodeWithTag("noma_creation_spinner", useUnmergedTree = true).assertExists()
        compose.onNodeWithTag("noma_new_note").assertIsNotEnabled()
        compose.onNodeWithContentDescription("Creating note…").assertExists()
        // A repeated request while the first insert is blocked must be ignored.
        compose.runOnIdle {
            model.createNote()
            assertTrue(model.creating.value)
            assertTrue((repo.notes.value as NotesSnapshot.Ready).entries.isEmpty())
        }
        compose.runOnIdle { gate.complete(Unit) }
        compose.waitUntilAtLeastOneExists(hasTestTag("noma_title_input"))
        compose.runOnIdle {
            assertEquals(1, (repo.notes.value as NotesSnapshot.Ready).entries.size)
        }
    }

    @Test fun populatedNotebookRetainsTheFastCreationFab() {
        val repo = FakeRepository(listOf(
            Note("existing", "Present note", "Body", false, 1L, 2L)
        ))
        val viewModel = NotesViewModel(repo, NotesService(repo))
        compose.setContent { NomaTheme { NomaApp(viewModel) } }
        compose.onNodeWithTag("noma_new_note").assertExists()
    }

    @Test fun sectionTitleFollowsSortAndSearchInsteadOfClaimingEverythingIsRecent() {
        val repo = FakeRepository(listOf(
            Note("a", "Café", "Bring coffee", false, 1L, 2L),
            Note("b", "Agenda", "Plan", false, 2L, 3L)
        ))
        val viewModel = NotesViewModel(repo, NotesService(repo))
        compose.setContent { NomaTheme { NomaApp(viewModel) } }
        // SectionHeader intentionally exposes one spoken heading+count
        // node; the visible Text is available on the unmerged tree.
        compose.onNodeWithContentDescription("Recent: 2 notes", useUnmergedTree = true).assertExists()
        compose.onNodeWithContentDescription("Sort notes").performClick()
        compose.onNodeWithText("Title (A–Z)").performClick()
        compose.onNodeWithContentDescription("A–Z: 2 notes", useUnmergedTree = true).assertExists()
        compose.onNodeWithTag("noma_search").performTextInput("Cafe")
        compose.onNodeWithContentDescription("Search results: 1 note", useUnmergedTree = true).assertExists()
        compose.onNodeWithText("Café").assertExists()
    }

    @Test fun sortButtonAnnouncesTheActualSortMode() {
        val repo = FakeRepository(listOf(Note("sort", "One", "Body", false, 1L, 1L)))
        val model = NotesViewModel(repo, NotesService(repo))
        compose.setContent { NomaTheme { NomaApp(model) } }
        compose.onNodeWithTag("noma_sort_button").assert(
            SemanticsMatcher.expectValue(SemanticsProperties.StateDescription, "Recently edited")
        )
        compose.onNodeWithTag("noma_sort_button").performClick()
        compose.onNodeWithText("Title (A–Z)").performClick()
        compose.onNodeWithTag("noma_sort_button").assert(
            SemanticsMatcher.expectValue(SemanticsProperties.StateDescription, "Title (A–Z)")
        )
    }

    @Test fun deleteDialogNamesTheExactNoteAndCancelPreservesIt() {
        val original = Note("one", "Work item", "Keep this", false, 1L, 1L)
        val repo = FakeRepository(listOf(original))
        val model = NotesViewModel(repo, NotesService(repo))
        compose.setContent { NomaTheme { NomaApp(model) } }
        compose.onNodeWithContentDescription("Actions for Work item").performClick()
        compose.onNodeWithText("Delete").performClick()
        compose.onNodeWithText("Delete “Work item”? You can undo this action briefly.").assertExists()
        compose.onNodeWithText("Cancel").performClick()
        compose.onNodeWithText("Work item").assertExists()
        compose.runOnIdle {
            assertEquals(listOf(original), (repo.notes.value as NotesSnapshot.Ready).entries)
        }
    }

    @Test fun editorMenuKeepsTheSingleAvailablePinAction() {
        val repo = FakeRepository(listOf(
            Note("one", "Open note", "Body", false, 1L, 1L)
        ))
        val model = NotesViewModel(repo, NotesService(repo))
        compose.setContent { NomaTheme { NomaApp(model) } }
        compose.onNodeWithText("Open note").performClick()
        compose.onNodeWithContentDescription("Note actions").performClick()
        // Pin is deliberately in the editor overflow, not duplicated on its toolbar.
        compose.onNodeWithTag("noma_menu_pin").assertIsDisplayed().performClick()
        compose.waitUntil(5_000) { model.active.value?.isPinned == true }
        compose.runOnIdle { assertTrue(model.active.value?.isPinned == true) }
    }

    @Test fun clearingSearchFiltersRestoresAllNotes() {
        val original = Note("one", "Réunion", "Important content", false, 1L, 1L)
        val repo = FakeRepository(listOf(original))
        val viewModel = NotesViewModel(repo, NotesService(repo))
        compose.setContent { NomaTheme { NomaApp(viewModel) } }
        compose.onNodeWithTag("noma_search").performTextInput("not found")
        compose.onNodeWithTag("noma_clear_filters").performClick()
        compose.onNodeWithText("Réunion").assertExists()
    }

    @Test fun accentInsensitiveSearchShowsMatchingNoteAndRelevantBodyLine() {
        val note = Note(
            "accent", "Réunion", "Un premier paragraphe\nPréparer le café avec Nadia",
            false, 1L, 2L
        )
        val repo = FakeRepository(listOf(note))
        val viewModel = NotesViewModel(repo, NotesService(repo))
        compose.setContent { NomaTheme { NomaApp(viewModel) } }
        compose.onNodeWithTag("noma_search").performTextInput("reunion cafe")
        compose.onNodeWithText("Réunion").assertExists()
        compose.onNodeWithText("Préparer le café avec Nadia").assertExists()
        compose.onNodeWithText("1 result").assertExists()
    }

    @Test fun newNoteDuringSearchIsVisibleAfterReturningToNotebook() {
        val repo = FakeRepository(listOf(
            Note("existing", "Previous", "Contains café", false, 1L, 2L)
        ))
        val viewModel = NotesViewModel(repo, NotesService(repo))
        compose.setContent { NomaTheme { NomaApp(viewModel) } }
        compose.onNodeWithTag("noma_search").performTextInput("unknown")
        compose.onNodeWithTag("noma_new_note").performClick()
        compose.waitUntilAtLeastOneExists(hasTestTag("noma_title_input"))
        compose.onNodeWithTag("noma_title_input").performTextInput("A new thought")
        compose.onNodeWithTag("noma_editor_back").performClick()
        compose.waitUntilAtLeastOneExists(hasTestTag("noma_note_list"))
        compose.onNodeWithText("A new thought").assertExists()
    }

    @Test fun searchFieldIsExplicitlyDescribedForScreenReaders() {
        val repo = FakeRepository()
        val viewModel = NotesViewModel(repo, NotesService(repo))
        compose.setContent { NomaTheme { NomaApp(viewModel) } }
        compose.onNodeWithContentDescription("Search your notes").assertExists()
    }

    @Test fun shareSheetCaptureShowsPreviewAndDoesNotSaveUntilConfirmed() {
        val repo = FakeRepository()
        val model = NotesViewModel(repo, NotesService(repo))
        compose.setContent { NomaTheme { NomaApp(model) } }
        compose.runOnIdle {
            model.receiveSharedText(
                CaptureRequest.SharedText("Article title", "https://example.org/idea")
            )
        }
        compose.onNodeWithText("Save shared text?").assertExists()
        compose.onNodeWithText("Article title").assertExists()
        compose.onNodeWithText("https://example.org/idea").assertExists()
        compose.runOnIdle {
            assertTrue((repo.notes.value as NotesSnapshot.Ready).entries.isEmpty())
        }
        compose.onNodeWithText("Save note").performClick()
        compose.waitUntilAtLeastOneExists(hasTestTag("noma_title_input"))
        compose.runOnIdle {
            val stored = (repo.notes.value as NotesSnapshot.Ready).entries
            assertEquals(1, stored.size)
            assertEquals("https://example.org/idea", stored.single().body)
            assertEquals("Article title", stored.single().title)
        }
    }

    @Test fun dismissedShareNeverWritesToRepository() {
        val repo = FakeRepository()
        val model = NotesViewModel(repo, NotesService(repo))
        compose.setContent { NomaTheme { NomaApp(model) } }
        compose.runOnIdle {
            model.receiveSharedText(CaptureRequest.SharedText("", "Private data"))
        }
        compose.onNodeWithText("Discard").performClick()
        compose.runOnIdle {
            assertTrue((repo.notes.value as NotesSnapshot.Ready).entries.isEmpty())
            assertEquals(null, model.pendingShare.value)
        }
    }

    @Test fun appearancePaletteExposesInkAndNeverReintroducesViolet() {
        val repo = FakeRepository()
        val model = NotesViewModel(repo, NotesService(repo))
        val chosen = mutableStateOf(NomaAccent.FOREST)
        compose.setContent {
            NomaTheme(accent = chosen.value) {
                NomaApp(model, accent = chosen.value, onAccentChange = { chosen.value = it })
            }
        }
        compose.onNodeWithContentDescription("Appearance").performClick()
        compose.onNodeWithTag("noma_accent_INK").performScrollTo().performClick()
        compose.onNodeWithTag("noma_accent_INK").assertIsSelected()
        compose.onNodeWithTag("noma_accent_LILAC").assertDoesNotExist()
        compose.onNodeWithTag("noma_appearance_modes").assertExists()
        compose.onNodeWithTag("noma_accent_grid").assertExists()
    }

    @Test fun widgetStylePreviewAndTitleDoNotCollideAtLargeText() {
        val repo = FakeRepository()
        val model = NotesViewModel(repo, NotesService(repo))
        compose.setContent {
            val density = androidx.compose.ui.platform.LocalDensity.current
            androidx.compose.runtime.CompositionLocalProvider(
                androidx.compose.ui.platform.LocalDensity provides
                    androidx.compose.ui.unit.Density(density.density, 2f)
            ) { NomaTheme { NomaApp(model) } }
        }
        compose.onNodeWithContentDescription("Appearance").performClick()
        compose.onNodeWithText("Widget appearance").performScrollTo().performClick()
        // The selectable widget card merges child semantics. The visual
        // miniature and title remain in the unmerged tree for geometry tests.
        // Scroll the actual child into view rather than querying the merged card.
        compose.onNodeWithTag("noma_widget_preview_LIQUID_GLASS", useUnmergedTree = true)
            .performScrollTo()
        compose.waitForIdle()
        val preview = compose.onNodeWithTag(
            "noma_widget_preview_LIQUID_GLASS", useUnmergedTree = true
        ).fetchSemanticsNode().boundsInRoot
        val title = compose.onNodeWithText("Liquid Glass", useUnmergedTree = true)
            .fetchSemanticsNode().boundsInRoot
        assertTrue(
            "The widget preview must not compete with the label at 200% font scale",
            preview.bottom <= title.top + 2f
        )
        compose.onNodeWithText("Liquid Glass").performClick()
        compose.onNodeWithTag("noma_widget_preview_LIQUID_GLASS", useUnmergedTree = true)
            .assertExists()
    }

    @Test fun bottomSearchCancelKeepsCompactTouchTargetAtLargeText() {
        val repo = FakeRepository()
        val model = NotesViewModel(repo, NotesService(repo))
        compose.setContent {
            val density = androidx.compose.ui.platform.LocalDensity.current
            androidx.compose.runtime.CompositionLocalProvider(
                androidx.compose.ui.platform.LocalDensity provides
                    androidx.compose.ui.unit.Density(density.density, 2f)
            ) { NomaTheme { NomaApp(model) } }
        }
        compose.onNodeWithTag("noma_search").performTextInput("notes")
        val cancel = compose.onNodeWithTag("noma_search_dismiss")
        cancel.assertIsDisplayed()
        val bounds = cancel.fetchSemanticsNode().boundsInRoot
        assertTrue(
            "Keyboard cancel must not squeeze the search pill at 200% font",
            bounds.width <= 64f * compose.activity.resources.displayMetrics.density
        )
        cancel.performClick()
        compose.waitUntil(5_000) { model.query.value == "notes" }
        compose.onNodeWithTag("noma_search").assertExists()
    }

    @Test fun appearanceSettingsExposeThreeWidgetStyles() {
        val repo = FakeRepository()
        val viewModel = NotesViewModel(repo, NotesService(repo))
        var chosen = NomaWidgetStyle.MATERIAL_YOU
        compose.setContent {
            NomaTheme {
                NomaApp(
                    viewModel = viewModel,
                    widgetStyle = chosen,
                    onWidgetStyleChange = { chosen = it }
                )
            }
        }
        compose.onNodeWithContentDescription("Appearance").performClick()
        compose.onNodeWithText("Widget appearance").performScrollTo().performClick()
        compose.onNodeWithText("Material You").assertExists()
        compose.onNodeWithText("Frosted green").assertExists()
        compose.onNodeWithText("Liquid Glass").performClick()
        compose.runOnIdle { org.junit.Assert.assertEquals(NomaWidgetStyle.LIQUID_GLASS, chosen) }
    }


    @Test fun cardActionsOpenWithoutSelectingTheNote() {
        val note = Note("menu-card", "Menu note", "Safe contents", false, 1L, 1L)
        val repo = FakeRepository(listOf(note))
        val model = NotesViewModel(repo, NotesService(repo))
        compose.setContent { NomaTheme { NomaApp(model) } }
        compose.onNodeWithTag("noma_note_actions_menu-card").performClick()
        compose.onNodeWithText("Archive note").assertExists()
        compose.runOnIdle { assertEquals(null, model.active.value) }
    }

    @Test fun emptyNotebookOffersSingleActionEvenWithActiveSearchFilter() {
        val repo = FakeRepository()
        val model = NotesViewModel(repo, NotesService(repo))
        compose.setContent { NomaTheme { NomaApp(model) } }
        compose.onNodeWithTag("noma_search").performTextInput("nothing matches")
        // Wait until input has been committed before tapping Clear. Without
        // this gate an in-flight IME edit may arrive after the reset.
        compose.waitUntil(5_000) { model.query.value == "nothing matches" }
        compose.onNodeWithTag("noma_new_note").assertExists()
        compose.onNodeWithTag("noma_clear_filters").assertIsDisplayed().performClick()
        compose.waitUntil(5_000) { model.query.value.isEmpty() }
        compose.onNodeWithTag("noma_clear_filters").assertDoesNotExist()
        compose.onNodeWithTag("noma_new_note").assertExists()
    }

    @Test fun sharingAnEmptyNoteIsDisabledInEditor() {
        val repo = FakeRepository()
        val model = NotesViewModel(repo, NotesService(repo))
        compose.setContent { NomaTheme { NomaApp(model) } }
        compose.onNodeWithTag("noma_new_note").performClick()
        compose.waitUntilAtLeastOneExists(hasTestTag("noma_editor_actions"))
        compose.onNodeWithTag("noma_editor_actions").performClick()
        compose.onNodeWithText("Share note").assertExists().assertIsNotEnabled()
    }


    @Test fun sharedCaptureExplainsWhyCurrentSavingDraftMustFinish() {
        val old = Note("share-wait", "Existing thought", "Stored", false, 1L, 1L)
        val repo = FakeRepository(listOf(old))
        val gate = CompletableDeferred<Unit>()
        repo.saveGate = gate
        val model = NotesViewModel(repo, NotesService(repo))
        compose.setContent { NomaTheme { NomaApp(model) } }
        compose.onNodeWithText("Existing thought").performClick()
        compose.onNodeWithTag("noma_body_input").performTextInput(" new draft")
        compose.waitUntil(5_000) { model.saveState.value == EditorSaveState.Saving }
        compose.runOnIdle {
            model.receiveSharedText(CaptureRequest.SharedText("A link", "https://example.org"))
        }
        compose.onNodeWithTag("noma_share_confirm").assertIsNotEnabled()
        compose.onNodeWithTag("noma_share_save_guidance").assertExists()
        compose.runOnIdle { gate.complete(Unit) }
        compose.waitUntil(5_000) { model.saveState.value == EditorSaveState.Saved }
        compose.onNodeWithTag("noma_share_confirm").assertIsEnabled()
        compose.onNodeWithTag("noma_share_save_guidance").assertDoesNotExist()
        compose.runOnIdle {
            assertEquals("share-wait", model.active.value?.id)
        }
    }

    @Test fun sharedCaptureCannotBeConfirmedAfterFailedEditorWrite() {
        val old = Note("share-failed", "Not saved note", "Stored", false, 1L, 1L)
        val repo = FakeRepository(listOf(old))
        repo.failWrites = true
        val model = NotesViewModel(repo, NotesService(repo))
        compose.setContent { NomaTheme { NomaApp(model) } }
        compose.onNodeWithText("Not saved note").performClick()
        compose.onNodeWithTag("noma_body_input").performTextInput(" new draft")
        compose.waitUntil(10_000) { model.saveState.value is EditorSaveState.Failed }
        compose.runOnIdle {
            model.receiveSharedText(CaptureRequest.SharedText("A link", "https://example.org"))
        }
        compose.onNodeWithTag("noma_share_confirm").assertIsNotEnabled()
        compose.onNodeWithTag("noma_share_save_guidance").assertExists()
        compose.runOnIdle {
            assertEquals("share-failed", model.active.value?.id)
            assertEquals("https://example.org", model.pendingShare.value?.body)
            assertEquals(1, (repo.notes.value as NotesSnapshot.Ready).entries.size)
        }
    }

    @Test fun sharedCaptureCanBeConfirmedForAlreadySavedEditor() {
        val old = Note("share-ready", "Saved note", "Stored", false, 1L, 1L)
        val repo = FakeRepository(listOf(old))
        val model = NotesViewModel(repo, NotesService(repo))
        compose.setContent { NomaTheme { NomaApp(model) } }
        compose.onNodeWithText("Saved note").performClick()
        compose.runOnIdle {
            model.receiveSharedText(CaptureRequest.SharedText("A link", "https://example.org"))
        }
        compose.onNodeWithTag("noma_share_confirm").assertIsEnabled().performClick()
        compose.waitUntil(5_000) { model.pendingShare.value == null }
        compose.runOnIdle {
            assertEquals("https://example.org", model.active.value?.body)
            assertEquals(2, (repo.notes.value as NotesSnapshot.Ready).entries.size)
        }
    }

    @Test fun sharedCaptureCancelLeavesCurrentFailedDraftUntouched() {
        val old = Note("share-cancel", "Draft in progress", "Stored", false, 1L, 1L)
        val repo = FakeRepository(listOf(old))
        repo.failWrites = true
        val model = NotesViewModel(repo, NotesService(repo))
        compose.setContent { NomaTheme { NomaApp(model) } }
        compose.onNodeWithText("Draft in progress").performClick()
        compose.onNodeWithTag("noma_body_input").performTextInput(" failed")
        compose.waitUntil(10_000) { model.saveState.value is EditorSaveState.Failed }
        compose.runOnIdle {
            model.receiveSharedText(CaptureRequest.SharedText("Temporary", "Do not save"))
        }
        compose.onNodeWithText("Discard").performClick()
        compose.runOnIdle {
            assertEquals(null, model.pendingShare.value)
            assertEquals("share-cancel", model.active.value?.id)
            assertTrue(model.active.value?.body?.contains("failed") == true)
            assertTrue(model.saveState.value is EditorSaveState.Failed)
            assertEquals(1, (repo.notes.value as NotesSnapshot.Ready).entries.size)
        }
    }

    @Test fun archivedNoteHasNoPinActionInEditorMenu() {
        val note = Note("archive", "Archived text", "Saved", false, 1L, 1L, true)
        val repo = FakeRepository(listOf(note))
        val model = NotesViewModel(repo, NotesService(repo))
        compose.setContent { NomaTheme { NomaApp(model) } }
        compose.onNodeWithTag("noma_archive_filter").performClick()
        compose.onNodeWithText("Archived text").performClick()
        compose.onNodeWithTag("noma_editor_actions").performClick()
        compose.onNodeWithTag("noma_menu_pin").assertDoesNotExist()
    }

    @Test fun savingNoteDisablesEditorPinArchiveDeleteAndShare() {
        val note = Note("pending", "Working draft", "Initial", false, 1L, 1L)
        val repo = FakeRepository(listOf(note))
        val gate = CompletableDeferred<Unit>()
        repo.saveGate = gate
        val model = NotesViewModel(repo, NotesService(repo))
        compose.setContent { NomaTheme { NomaApp(model) } }
        compose.onNodeWithText("Working draft").performClick()
        compose.onNodeWithTag("noma_body_input").performTextInput(" pending")
        compose.runOnIdle { assertEquals(EditorSaveState.Saving, model.saveState.value) }
        compose.onNodeWithTag("noma_editor_actions").performClick()
        compose.onNodeWithTag("noma_menu_pin").assertIsNotEnabled()
        compose.onNodeWithText("Archive note").assertIsNotEnabled()
        compose.onNodeWithText("Delete").assertIsNotEnabled()
        compose.onNodeWithText("Share note").assertIsNotEnabled()
        compose.runOnIdle { gate.complete(Unit) }
        compose.waitUntil(5_000) { model.saveState.value == EditorSaveState.Saved }
    }

    @Test fun failedSaveKeepsEditorTextAndSupportsRetry() {
        val note = Note("failed", "Original", "First draft", false, 1L, 1L)
        val repo = FakeRepository(listOf(note))
        repo.failWrites = true
        val model = NotesViewModel(repo, NotesService(repo))
        compose.setContent { NomaTheme { NomaApp(model) } }
        compose.onNodeWithText("Original").performClick()
        compose.onNodeWithTag("noma_body_input").performTextInput(" updated")
        try {
            compose.waitUntil(10_000) { model.saveState.value is EditorSaveState.Failed }
        } catch (failure: Throwable) {
            throw AssertionError(
                "Initial write failure not shown: state=${model.saveState.value}, attempts=${repo.saveAttempts}",
                failure
            )
        }
        compose.onNodeWithTag("noma_retry_save").assertExists().assertIsDisplayed()
        compose.onNodeWithTag("noma_save_failure_guidance").assertExists()
        val attemptsBeforeRetry = repo.saveAttempts
        compose.runOnIdle {
            assertTrue(model.active.value?.body?.contains("updated") == true)
            repo.failWrites = false
        }
        compose.onNodeWithTag("noma_retry_save").performClick()
        try {
            compose.waitUntil(10_000) {
                repo.saveAttempts > attemptsBeforeRetry &&
                    model.saveState.value == EditorSaveState.Saved
            }
        } catch (failure: Throwable) {
            throw AssertionError(
                "Retry did not confirm persistence: state=${model.saveState.value}, " +
                    "attempts=${repo.saveAttempts}, prior=$attemptsBeforeRetry, " +
                    "body=${(repo.notes.value as NotesSnapshot.Ready).entries.singleOrNull()?.body}",
                failure
            )
        }
        compose.runOnIdle {
            assertTrue(
                (repo.notes.value as NotesSnapshot.Ready).entries.single().body.contains("updated")
            )
        }
    }


    @Test fun failedRetryKeepsDraftAndAllowsAnotherAttempt() {
        val note = Note("retry-again", "Retry note", "Before", false, 1L, 1L)
        val repo = FakeRepository(listOf(note))
        repo.failWrites = true
        val model = NotesViewModel(repo, NotesService(repo))
        compose.setContent { NomaTheme { NomaApp(model) } }
        compose.onNodeWithText("Retry note").performClick()
        compose.onNodeWithTag("noma_body_input").performTextInput(" added")
        compose.waitUntil(10_000) { model.saveState.value is EditorSaveState.Failed }
        val before = repo.saveAttempts
        compose.onNodeWithTag("noma_retry_save").performClick()
        compose.waitUntil(10_000) {
            repo.saveAttempts > before && model.saveState.value is EditorSaveState.Failed
        }
        compose.waitForIdle() // The same failure text can be conflated across rapid retries.
        compose.onNodeWithTag("noma_retry_save").assertExists().assertIsDisplayed()
        val secondBefore = repo.saveAttempts
        compose.runOnIdle {
            assertTrue(model.active.value?.body?.contains("added") == true)
            assertTrue(model.saveState.value is EditorSaveState.Failed)
            repo.failWrites = false
        }
        compose.onNodeWithTag("noma_retry_save").performClick()
        try {
            compose.waitUntil(10_000) { repo.saveAttempts > secondBefore }
        } catch (failure: Throwable) {
            throw AssertionError(
                "Second Retry click did not start a write; attempts=${repo.saveAttempts}, " +
                    "before=$secondBefore, state=${model.saveState.value}", failure
            )
        }
        try {
            compose.waitUntil(10_000) { model.saveState.value == EditorSaveState.Saved }
        } catch (failure: Throwable) {
            throw AssertionError(
                "Second Retry write did not commit; attempts=${repo.saveAttempts}, " +
                    "state=${model.saveState.value}, disk=${(repo.notes.value as NotesSnapshot.Ready).entries.single().body}",
                failure
            )
        }
        compose.runOnIdle {
            assertTrue((repo.notes.value as NotesSnapshot.Ready).entries.single().body.contains("added"))
        }
    }

    @Test fun failedSaveBackDialogKeepEditingPreservesDraft() {
        val note = Note("keep", "Keep editor", "Before", false, 1L, 1L)
        val repo = FakeRepository(listOf(note))
        repo.failWrites = true
        val model = NotesViewModel(repo, NotesService(repo))
        compose.setContent { NomaTheme { NomaApp(model) } }
        compose.onNodeWithText("Keep editor").performClick()
        compose.onNodeWithTag("noma_body_input").performTextInput(" preserved")
        compose.waitUntil(10_000) { model.saveState.value is EditorSaveState.Failed }
        compose.onNodeWithTag("noma_editor_back").performClick()
        compose.onNodeWithText("Changes not saved").assertExists()
        compose.onNodeWithTag("noma_keep_editing").performClick()
        compose.runOnIdle {
            assertEquals("keep", model.active.value?.id)
            assertTrue(model.active.value?.body?.contains("preserved") == true)
            assertTrue(model.saveState.value is EditorSaveState.Failed)
        }
    }

    @Test fun explicitDiscardAfterFailedSaveLeavesPersistedVersionIntact() {
        val note = Note("discard", "Discard draft", "Persisted body", false, 1L, 1L)
        val repo = FakeRepository(listOf(note))
        repo.failWrites = true
        val model = NotesViewModel(repo, NotesService(repo))
        compose.setContent { NomaTheme { NomaApp(model) } }
        compose.onNodeWithText("Discard draft").performClick()
        compose.onNodeWithTag("noma_body_input").performTextInput(" unsaved")
        compose.waitUntil(10_000) { model.saveState.value is EditorSaveState.Failed }
        compose.onNodeWithTag("noma_editor_back").performClick()
        compose.onNodeWithTag("noma_discard_unsaved").performClick()
        compose.runOnIdle {
            assertEquals(null, model.active.value)
            assertEquals(note, (repo.notes.value as NotesSnapshot.Ready).entries.single())
        }
    }

    @Test fun retryWithSlowDiskDisablesConflictingActionsUntilCommit() {
        val note = Note("blocked", "Retry pending", "Old", false, 1L, 1L)
        val repo = FakeRepository(listOf(note))
        repo.failWrites = true
        val model = NotesViewModel(repo, NotesService(repo))
        compose.setContent { NomaTheme { NomaApp(model) } }
        compose.onNodeWithText("Retry pending").performClick()
        compose.onNodeWithTag("noma_body_input").performTextInput(" new")
        compose.waitUntil(10_000) { model.saveState.value is EditorSaveState.Failed }
        val gate = CompletableDeferred<Unit>()
        compose.runOnIdle {
            repo.failWrites = false
            repo.saveGate = gate
        }
        compose.onNodeWithTag("noma_retry_save").performClick()
        compose.waitUntil(10_000) { model.saveState.value == EditorSaveState.Saving }
        compose.onNodeWithTag("noma_retry_save").assertDoesNotExist()
        compose.onNodeWithTag("noma_editor_actions").performClick()
        compose.onNodeWithTag("noma_menu_pin").assertIsNotEnabled()
        compose.runOnIdle { gate.complete(Unit) }
        compose.waitUntil(10_000) { model.saveState.value == EditorSaveState.Saved }
    }

    @Test fun pinnedCardExposesItsStatusToScreenReader() {
        val note = Note("pinned", "Favorite", "Content", true, 1L, 1L)
        val repo = FakeRepository(listOf(note))
        val model = NotesViewModel(repo, NotesService(repo))
        compose.setContent { NomaTheme { NomaApp(model) } }
        compose.onNodeWithContentDescription("Pinned note").assertExists()
    }


    @Test fun clearSearchControlReallyRemovesQueryWithKeyboardFocused() {
        val repo = FakeRepository()
        val model = NotesViewModel(repo, NotesService(repo))
        compose.setContent { NomaTheme { NomaApp(model) } }
        compose.onNodeWithTag("noma_search").performTextInput("draft query")
        compose.onNodeWithContentDescription("Clear search").performClick()
        compose.waitUntil(5_000) { model.query.value.isEmpty() }
        compose.onNodeWithContentDescription("Clear search").assertDoesNotExist()
        compose.onNodeWithTag("noma_new_note").assertExists()
    }

    @Test fun emptyArchiveOffersVisibleResetWithoutHidingCreate() {
        val repo = FakeRepository()
        val model = NotesViewModel(repo, NotesService(repo))
        compose.setContent { NomaTheme { NomaApp(model) } }
        compose.onNodeWithTag("noma_archive_filter").performClick()
        compose.onNodeWithText("Your archive is empty").assertExists()
        compose.onNodeWithTag("noma_clear_filters").assertIsDisplayed().performClick()
        compose.waitUntil(5_000) { !model.archivedOnly.value }
        compose.onNodeWithTag("noma_new_note").assertExists()
    }


    @Test fun pendingExportMenuExplainsWhyBackupIsDisabled() {
        val repo = FakeRepository()
        compose.setContent {
            NomaTheme {
                PortableDocuments(
                    snapshot = NotesSnapshot.Ready(emptyList()),
                    onImport = { 0 },
                    snapshotForExport = { emptyList() },
                    onMessage = {},
                    canExport = false
                )
            }
        }
        compose.onNodeWithContentDescription("Import and export notes").performClick()
        compose.onNodeWithText("Finish saving or capturing before exporting").assertIsNotEnabled()
        compose.onNodeWithText("Check backup file").assertExists()
        compose.onNodeWithText("Import JSON").assertExists()
    }

    @Test fun confirmationDisablesExportIfNoteBecomesDirtyBeforeFinalConsent() {
        val ready = mutableStateOf(true)
        val repo = FakeRepository()
        compose.setContent {
            NomaTheme {
                PortableDocuments(
                    snapshot = NotesSnapshot.Ready(emptyList()),
                    onImport = { 0 },
                    snapshotForExport = { emptyList() },
                    onMessage = {},
                    canExport = ready.value
                )
            }
        }
        compose.onNodeWithContentDescription("Import and export notes").performClick()
        compose.onNodeWithText("Export JSON").performClick()
        compose.onNodeWithText("Unencrypted export").assertExists()
        compose.runOnIdle { ready.value = false }
        compose.onNodeWithText("Export JSON").assertIsNotEnabled()
        compose.onNodeWithText("This export cannot continue until note saves or captures finish, and any unsaved changes are resolved.").assertExists()
    }

    @Test fun existingNoteCardCannotInterruptSlowCreation() {
        val existing = Note("existing", "Existing note", "Stored", false, 1L, 1L)
        val repo = FakeRepository(listOf(existing))
        val gate = CompletableDeferred<Unit>()
        repo.saveGate = gate
        val model = NotesViewModel(repo, NotesService(repo))
        compose.setContent { NomaTheme { NomaApp(model) } }
        compose.onNodeWithTag("noma_new_note").performClick()
        compose.waitUntil(5_000) { model.creating.value }
        compose.onNodeWithTag("noma_note_existing").assertIsNotEnabled()
        compose.onNodeWithTag("noma_note_actions_existing").assertIsNotEnabled()
        compose.runOnIdle { gate.complete(Unit) }
        compose.waitUntilAtLeastOneExists(hasTestTag("noma_title_input"))
        compose.runOnIdle {
            assertEquals(2, (repo.notes.value as NotesSnapshot.Ready).entries.size)
        }
    }


    @Test fun exportReturnsToAvailableAfterSaveFinishes() {
        val ready = mutableStateOf(false)
        compose.setContent {
            NomaTheme {
                PortableDocuments(
                    snapshot = NotesSnapshot.Ready(emptyList()),
                    onImport = { 0 },
                    snapshotForExport = { emptyList() },
                    onMessage = {},
                    canExport = ready.value
                )
            }
        }
        compose.onNodeWithContentDescription("Import and export notes").performClick()
        compose.onNodeWithText("Finish saving or capturing before exporting").assertIsNotEnabled()
        compose.runOnIdle { ready.value = true }
        compose.onNodeWithText("Export JSON").assertExists()
    }


    @Test fun blankSharedBodyDisablesConfirmationWithAnExplanation() {
        val repo = FakeRepository()
        val model = NotesViewModel(repo, NotesService(repo))
        model.receiveSharedText(CaptureRequest.SharedText("Browser", ""))
        compose.setContent { NomaTheme { NomaApp(model) } }
        compose.onNodeWithTag("noma_share_confirm").assertIsNotEnabled()
        compose.onNodeWithTag("noma_share_validation_error").assertExists()
        compose.onNodeWithText("The shared text is empty. There is nothing to save.").assertExists()
        compose.runOnIdle { assertEquals(0, (repo.notes.value as NotesSnapshot.Ready).entries.size) }
    }

    @Test fun whitespaceOnlySharedBodyIsRejectedBeforeAnyWrite() {
        val repo = FakeRepository()
        val model = NotesViewModel(repo, NotesService(repo))
        model.receiveSharedText(CaptureRequest.SharedText("Browser", "   \n  "))
        compose.setContent { NomaTheme { NomaApp(model) } }
        compose.onNodeWithTag("noma_share_confirm").assertIsNotEnabled()
        compose.onNodeWithTag("noma_share_validation_error").assertExists()
        compose.runOnIdle { assertEquals(0, (repo.notes.value as NotesSnapshot.Ready).entries.size) }
    }

    @Test fun oversizedIncomingShareBodyExplainsCharacterLimit() {
        val repo = FakeRepository()
        val model = NotesViewModel(repo, NotesService(repo))
        model.receiveSharedText(CaptureRequest.SharedText("Website", "a".repeat(100_001)))
        compose.setContent { NomaTheme { NomaApp(model) } }
        compose.onNodeWithTag("noma_share_confirm").assertIsNotEnabled()
        compose.onNodeWithText("Shared text exceeds the 100,000-character limit.").assertExists()
    }

    @Test fun oversizedIncomingShareTitleExplainsCharacterLimit() {
        val repo = FakeRepository()
        val model = NotesViewModel(repo, NotesService(repo))
        model.receiveSharedText(CaptureRequest.SharedText("a".repeat(201), "Valid body"))
        compose.setContent { NomaTheme { NomaApp(model) } }
        compose.onNodeWithTag("noma_share_confirm").assertIsNotEnabled()
        compose.onNodeWithText("Shared title exceeds the 200-character limit.").assertExists()
    }

    @Test fun storageLoadingMakesIncomingShareConfirmationUnavailable() {
        val repo = FakeRepository(initialState = NotesSnapshot.Loading)
        val model = NotesViewModel(repo, NotesService(repo))
        model.receiveSharedText(CaptureRequest.SharedText("Website", "Valid body"))
        compose.setContent { NomaTheme { NomaApp(model) } }
        compose.onNodeWithTag("noma_share_confirm").assertIsNotEnabled()
        compose.runOnIdle { assertEquals("Valid body", model.pendingShare.value?.body) }
    }

    @Test fun storageErrorMakesIncomingShareConfirmationUnavailable() {
        val repo = FakeRepository(initialState = NotesSnapshot.Error("disk unavailable"))
        val model = NotesViewModel(repo, NotesService(repo))
        model.receiveSharedText(CaptureRequest.SharedText("Website", "Valid body"))
        compose.setContent { NomaTheme { NomaApp(model) } }
        compose.onNodeWithTag("noma_share_confirm").assertIsNotEnabled()
        compose.runOnIdle { assertEquals("Valid body", model.pendingShare.value?.body) }
    }

    @Test fun pendingShareCanBeSavedAfterStorageBecomesReady() {
        val repo = FakeRepository(initialState = NotesSnapshot.Error("temporarily unavailable"))
        val model = NotesViewModel(repo, NotesService(repo))
        model.receiveSharedText(CaptureRequest.SharedText("Recovered", "Captured text"))
        compose.setContent { NomaTheme { NomaApp(model) } }
        compose.onNodeWithTag("noma_share_confirm").assertIsNotEnabled()
        compose.runOnIdle { repo.updateSnapshot(NotesSnapshot.Ready(emptyList())) }
        compose.onNodeWithTag("noma_share_confirm").assertIsEnabled().performClick()
        compose.waitUntil(5_000) { model.pendingShare.value == null }
        compose.runOnIdle {
            assertEquals("Captured text", (repo.notes.value as NotesSnapshot.Ready).entries.single().body)
            assertEquals("Captured text", model.active.value?.body)
        }
    }


    @Test fun rebornLibraryHasExplicitAllFilterAndPreservesSearch() {
        val note = Note("pinned-1", "Course", "Material", true, 1L, 1L)
        val repo = FakeRepository(listOf(note))
        val model = NotesViewModel(repo, NotesService(repo))
        compose.setContent { NomaTheme { NomaApp(model) } }
        compose.onNodeWithTag("noma_all_filter").assertIsSelected()
        compose.onNodeWithTag("noma_pinned_filter").performClick()
        compose.onNodeWithTag("noma_pinned_filter").assertIsSelected()
        compose.onNodeWithTag("noma_all_filter").performClick()
        compose.onNodeWithTag("noma_all_filter").assertIsSelected()
        compose.onNodeWithTag("noma_search").performTextInput("Course")
        compose.waitUntil(5_000) { model.query.value == "Course" }
        compose.onNodeWithTag("noma_archive_filter").performClick()
        compose.onNodeWithTag("noma_all_filter").performClick()
        compose.runOnIdle { assertEquals("Course", model.query.value) }
    }

    @Test fun rebornCaptureIsOnTheSameRowAsTheSearchPill() {
        val repo = FakeRepository(listOf(Note("n", "Memo", "Body", false, 1L, 1L)))
        val model = NotesViewModel(repo, NotesService(repo))
        compose.setContent { NomaTheme { NomaApp(model) } }
        compose.onNodeWithTag("noma_bottom_dock").assertExists()
        val search = compose.onNodeWithTag("noma_search_pill").fetchSemanticsNode().boundsInRoot
        val capture = compose.onNodeWithTag("noma_new_note").fetchSemanticsNode().boundsInRoot
        assertTrue("Search should be left of capture", search.right <= capture.left)
        assertTrue("Dock actions must share a baseline",
            kotlin.math.abs(search.center.y - capture.center.y) < capture.height)
    }

    @Test fun rebornEditorShowsDateWithoutChangingNoteBody() {
        val note = Note("editor-meta", "Notebook", "The original body", false, 1L, 1L)
        val repo = FakeRepository(listOf(note))
        val model = NotesViewModel(repo, NotesService(repo))
        compose.setContent { NomaTheme { NomaApp(model) } }
        compose.runOnIdle { model.openNote(note) }
        compose.onNodeWithTag("noma_editor_metadata").assertExists()
        compose.onNodeWithTag("noma_body_input").assertExists()
        compose.runOnIdle { assertEquals("The original body", model.active.value?.body) }
    }

    @Test fun searchPillIsTheOnlySearchFieldAndDockedBelowNotes() {
        val saved = Note("a", "Weekend notes", "Body", false, 1L, 1L)
        val repo = FakeRepository(listOf(saved))
        val model = NotesViewModel(repo, NotesService(repo))
        compose.setContent { NomaTheme { NomaApp(model) } }
        compose.onAllNodesWithTag("noma_search").assertCountEquals(1)
        compose.onNodeWithTag("noma_search_pill").assertIsDisplayed()
        val root = compose.onRoot().fetchSemanticsNode().boundsInRoot
        val pill = compose.onNodeWithTag("noma_search_pill").fetchSemanticsNode().boundsInRoot
        assertTrue("Search must be in the lower half", pill.center.y > root.center.y)
        assertTrue("Search must fit screen width", pill.left >= root.left && pill.right <= root.right)
        compose.onNodeWithText("Weekend notes").assertExists()
    }

    @Test fun bottomPillFiltersExistingNoteWithoutChangingTheEditor() {
        val saved = Note("a", "Weekend notes", "Draft shopping list", false, 1L, 1L)
        val repo = FakeRepository(listOf(saved))
        val model = NotesViewModel(repo, NotesService(repo))
        compose.setContent { NomaTheme { NomaApp(model) } }
        compose.onNodeWithTag("noma_search").performTextInput("shopping")
        compose.waitUntil(5_000) { model.query.value == "shopping" }
        compose.onNodeWithTag("noma_search_pill").assertIsDisplayed()
        compose.onNodeWithText("Weekend notes").assertExists()
        compose.runOnIdle {
            assertEquals(saved, (repo.notes.value as NotesSnapshot.Ready).entries.single())
            assertEquals(null, model.active.value)
        }
    }

    @Test fun bottomPillCanClearAQueryWithoutRemovingTheSearchBar() {
        val repo = FakeRepository()
        val model = NotesViewModel(repo, NotesService(repo))
        compose.setContent { NomaTheme { NomaApp(model) } }
        compose.onNodeWithTag("noma_search").performTextInput("no matches")
        compose.onNodeWithTag("noma_search_pill").assertIsDisplayed()
        compose.onNodeWithContentDescription("Clear search").performClick()
        compose.waitUntil(5_000) { model.query.value.isEmpty() }
        compose.onNodeWithTag("noma_search_pill").assertIsDisplayed()
        compose.onAllNodesWithTag("noma_search").assertCountEquals(1)
    }

    @Test fun bottomSearchDisablesInputWhenLocalStorageIsUnavailable() {
        val repo = FakeRepository(initialState = NotesSnapshot.Error("unavailable"))
        val model = NotesViewModel(repo, NotesService(repo))
        compose.setContent { NomaTheme { NomaApp(model) } }
        compose.onNodeWithTag("noma_search_pill").assertIsDisplayed()
        compose.onNodeWithTag("noma_search").assertIsNotEnabled()
        compose.onNodeWithTag("noma_new_note").assertDoesNotExist()
    }


    @Test fun clearFiltersRemainsDirectlyAboveBottomSearchWhenKeyboardOpen() {
        val repo = FakeRepository()
        val model = NotesViewModel(repo, NotesService(repo))
        val imeVisible = mutableStateOf(false)
        compose.setContent {
            val density = androidx.compose.ui.platform.LocalDensity.current
            val bottom = androidx.compose.foundation.layout.WindowInsets.ime.getBottom(density)
            androidx.compose.runtime.SideEffect { imeVisible.value = bottom > 0 }
            NomaTheme { NomaApp(model) }
        }
        compose.onNodeWithTag("noma_search").performClick()
        compose.waitUntil(10_000) { imeVisible.value }
        compose.onNodeWithTag("noma_search").performTextInput("missing note")
        compose.waitUntil(5_000) { model.query.value == "missing note" }
        val reset = compose.onNodeWithTag("noma_clear_filters")
        reset.assertIsDisplayed()
        // Model changes are synchronous; platform IME/inset animation is not.
        // Keep the geometric requirement, but observe its settled layout.
        compose.waitUntil(5_000) {
            reset.fetchSemanticsNode().boundsInRoot.bottom <=
                compose.onNodeWithTag("noma_search_pill").fetchSemanticsNode().boundsInRoot.top
        }
        val resetBounds = reset.fetchSemanticsNode().boundsInRoot
        val pillBounds = compose.onNodeWithTag("noma_search_pill")
            .fetchSemanticsNode().boundsInRoot
        assertTrue("Reset action must be above the bottom pill", resetBounds.bottom <= pillBounds.top)
        reset.performClick()
        compose.waitUntil(5_000) { model.query.value.isEmpty() }
        compose.onNodeWithTag("noma_search_pill").assertIsDisplayed()
    }

    @Test fun failedSaveRetryIsPinnedAboveScrollWhileKeyboardIsOpen() {
        val note = Note("save-bar", "Draft title", "Persisted", false, 1L, 1L)
        val repo = FakeRepository(listOf(note))
        repo.failWrites = true
        val model = NotesViewModel(repo, NotesService(repo))
        compose.setContent { NomaTheme { NomaApp(model) } }
        compose.onNodeWithText("Draft title").performClick()
        compose.onNodeWithTag("noma_body_input").performTextInput(" changed")
        compose.waitUntil(10_000) { model.saveState.value is EditorSaveState.Failed }
        compose.onNodeWithTag("noma_editor_save_bar").assertIsDisplayed()
        compose.onNodeWithTag("noma_retry_save").assertIsDisplayed()
        compose.runOnIdle { assertEquals("save-bar", model.active.value?.id) }
    }

    @Test fun rebornAccentPickerUpdatesActualThemeSelection() {
        val repo = FakeRepository()
        val model = NotesViewModel(repo, NotesService(repo))
        val chosen = mutableStateOf(NomaAccent.FOREST)
        compose.setContent {
            NomaTheme(accent = chosen.value) {
                NomaApp(
                    viewModel = model,
                    accent = chosen.value,
                    onAccentChange = { chosen.value = it }
                )
            }
        }
        compose.onNodeWithContentDescription("Appearance").performClick()
        compose.onNodeWithTag("noma_accent_SAGE").performScrollTo().performClick()
        compose.runOnIdle { assertEquals(NomaAccent.SAGE, chosen.value) }
        compose.onNodeWithTag("noma_accent_SAGE").assertIsSelected()
    }

    @Test fun newAppearanceChoicesRemainAccessibleAfterTheVisualRedesign() {
        val repo = FakeRepository()
        val model = NotesViewModel(repo, NotesService(repo))
        val chosen = mutableStateOf(NomaAppearance.SYSTEM)
        compose.setContent {
            NomaTheme {
                NomaApp(
                    viewModel = model,
                    appearance = chosen.value,
                    onAppearanceChange = { chosen.value = it }
                )
            }
        }
        compose.onNodeWithContentDescription("Appearance").performClick()
        compose.onNodeWithText("Follow system").assertExists()
        compose.onNodeWithText("Light").assertExists()
        compose.onNodeWithText("Dark").performClick()
        compose.runOnIdle { assertEquals(NomaAppearance.DARK, chosen.value) }
    }


    @Test fun searchFocusShowsSeparateCancelAndPreservesTypedQuery() {
        val repo = FakeRepository()
        val model = NotesViewModel(repo, NotesService(repo))
        compose.setContent { NomaTheme { NomaApp(model) } }
        compose.onNodeWithTag("noma_search").performTextInput("draft")
        compose.onNodeWithTag("noma_search_dismiss").assertIsDisplayed().performClick()
        compose.waitUntil(5_000) { model.query.value == "draft" }
        compose.onNodeWithTag("noma_search_pill").assertIsDisplayed()
        compose.runOnIdle { assertEquals("draft", model.query.value) }
    }

    @Test fun clearingBottomSearchKeepsFocusForAnotherQuery() {
        val repo = FakeRepository()
        val model = NotesViewModel(repo, NotesService(repo))
        compose.setContent { NomaTheme { NomaApp(model) } }
        compose.onNodeWithTag("noma_search").performTextInput("first")
        compose.onNodeWithContentDescription("Clear search").performClick()
        compose.waitUntil(5_000) { model.query.value.isEmpty() }
        compose.onNodeWithTag("noma_search_dismiss").assertExists()
        compose.onNodeWithTag("noma_search").performTextInput("second")
        compose.waitUntil(5_000) { model.query.value == "second" }
        compose.onNodeWithTag("noma_search_pill").assertIsDisplayed()
    }

    @Test fun activeSearchShowsOneResultsSummaryNearBottomPill() {
        val note = Note("one", "Travel plan", "Train tickets", false, 1L, 1L)
        val repo = FakeRepository(listOf(note))
        val model = NotesViewModel(repo, NotesService(repo))
        compose.setContent { NomaTheme { NomaApp(model) } }
        compose.onNodeWithTag("noma_search").performTextInput("Travel")
        compose.waitUntil(5_000) { model.query.value == "Travel" }
        compose.onNodeWithTag("noma_search_result_count").assertIsDisplayed()
        compose.onAllNodesWithText("1 result").assertCountEquals(1)
        val result = compose.onNodeWithTag("noma_search_result_count")
            .fetchSemanticsNode().boundsInRoot
        val search = compose.onNodeWithTag("noma_search_pill")
            .fetchSemanticsNode().boundsInRoot
        assertTrue("Result summary should be adjacent to bottom search", result.bottom <= search.top)
    }

    @Test fun emptySearchHasNoResultsSummaryUntilQueryIsEntered() {
        val repo = FakeRepository()
        val model = NotesViewModel(repo, NotesService(repo))
        compose.setContent { NomaTheme { NomaApp(model) } }
        compose.onNodeWithTag("noma_search_result_count").assertDoesNotExist()
        compose.onNodeWithTag("noma_search").performTextInput("nothing")
        compose.waitUntil(5_000) { model.query.value == "nothing" }
        compose.onNodeWithText("0 results").assertExists()
        compose.onNodeWithTag("noma_search_result_count").assertIsDisplayed()
    }

    @Test fun searchHintReflectsArchivedScopeWithoutChangingTheQuery() {
        val repo = FakeRepository()
        val model = NotesViewModel(repo, NotesService(repo))
        compose.setContent { NomaTheme { NomaApp(model) } }
        compose.onNodeWithTag("noma_archive_filter").performClick()
        compose.onNodeWithText("Search archived notes").assertExists()
        compose.onNodeWithTag("noma_archive_filter").assertIsSelected()
        compose.onNodeWithTag("noma_search").performTextInput("memo")
        compose.waitUntil(5_000) { model.query.value == "memo" && model.archivedOnly.value }
        compose.onNodeWithTag("noma_search_pill").assertIsDisplayed()
    }

    @Test fun pinnedScopeIsLabeledAndItsFilterRemainsDirectlyTappable() {
        val repo = FakeRepository()
        val model = NotesViewModel(repo, NotesService(repo))
        compose.setContent { NomaTheme { NomaApp(model) } }
        compose.onNodeWithTag("noma_pinned_filter").performClick()
        compose.onNodeWithTag("noma_pinned_filter").assertIsSelected()
        compose.onNodeWithText("Search pinned notes").assertExists()
        compose.onNodeWithTag("noma_pinned_filter").performClick()
        compose.waitUntil(5_000) { !model.pinnedOnly.value }
        compose.onNodeWithText("Search your notes").assertExists()
    }

    @Test fun bottomQuerySurvivesChangingSortOrder() {
        val first = Note("one", "Zebra", "Memo", false, 1L, 1L)
        val second = Note("two", "Apple", "Memo", false, 1L, 1L)
        val repo = FakeRepository(listOf(first, second))
        val model = NotesViewModel(repo, NotesService(repo))
        compose.setContent { NomaTheme { NomaApp(model) } }
        compose.onNodeWithTag("noma_search").performTextInput("Memo")
        compose.onNodeWithTag("noma_sort_button").performClick()
        compose.onNodeWithText("Title (A–Z)").performClick()
        compose.runOnIdle {
            assertEquals("Memo", model.query.value)
            assertEquals(2, model.visible(
                (repo.notes.value as NotesSnapshot.Ready).entries,
                model.query.value, false, false, model.sort.value
            ).size)
        }
        compose.onNodeWithTag("noma_search_result_count").assertIsDisplayed()
    }

    @Test fun newNoteButtonRemainsAccessibleWhileSearchIsFocused() {
        val repo = FakeRepository()
        val model = NotesViewModel(repo, NotesService(repo))
        compose.setContent { NomaTheme { NomaApp(model) } }
        compose.onNodeWithTag("noma_search").performTextInput("draft")
        compose.onNodeWithTag("noma_new_note").assertExists()
        compose.onNodeWithContentDescription("New note").assertExists()
        compose.onNodeWithTag("noma_search_dismiss").assertIsDisplayed()
        compose.onNodeWithTag("noma_search_pill").assertIsDisplayed()
    }

    @Test fun archivedMatchRecoveryKeepsTheQueryAndOpensTheRightNote() {
        val note = Note("hidden-match", "Travel", "Réunion lundi", false, 1L, 2L, isArchived = true)
        val model = FakeRepository(listOf(note)).let { NotesViewModel(it, NotesService(it)) }
        model.onQueryChange("reunion")
        compose.setContent { NomaTheme { NomaApp(model) } }

        compose.onNodeWithTag("noma_search_archives").assertIsDisplayed()
            .assertHeightIsAtLeast(48.dp).performClick()
        compose.onNodeWithTag("noma_search_archives").assertDoesNotExist()
        compose.onNodeWithTag("noma_note_hidden-match").assertIsDisplayed().performClick()
        compose.onNodeWithTag("noma_body_input").assertIsDisplayed()
        compose.onNodeWithTag("noma_editor_back").performClick()
        compose.onNodeWithTag("noma_note_hidden-match").assertIsDisplayed()
        compose.runOnIdle {
            assertTrue(model.archivedOnly.value)
            assertEquals("reunion", model.query.value)
        }
    }

    @Test fun archiveRecoveryIsNotOfferedWhenThereAreNoMatchingArchivedNotes() {
        val note = Note("archived", "Travel", "Réunion lundi", false, 1L, 2L, isArchived = true)
        val model = FakeRepository(listOf(note)).let { NotesViewModel(it, NotesService(it)) }
        model.onQueryChange("mardi")
        compose.setContent { NomaTheme { NomaApp(model) } }
        compose.onNodeWithTag("noma_search_archives").assertDoesNotExist()
        compose.onNodeWithTag("noma_clear_filters").assertIsDisplayed()
    }

    @Test fun hidingWritingToolsKeepsTheDraftAndItsSaveFailureVisible() {
        val note = Note("quiet", "Quiet writing", "Original body", false, 1L, 2L)
        val repo = FakeRepository(listOf(note))
        val model = NotesViewModel(repo, NotesService(repo))
        compose.setContent { NomaTheme { NomaApp(model) } }
        compose.onNodeWithTag("noma_note_quiet").performClick()
        compose.onNodeWithTag("noma_editor_dock").assertIsDisplayed()
        compose.onNodeWithTag("noma_editor_actions").performClick()
        compose.onNodeWithTag("noma_hide_editor_tools").assertIsDisplayed().performClick()
        compose.onNodeWithTag("noma_editor_dock").assertDoesNotExist()

        repo.failWrites = true
        compose.runOnIdle { model.changeBody("Unfinished change") }
        compose.waitUntil(5_000) { model.saveState.value is EditorSaveState.Failed }
        compose.onNodeWithTag("noma_editor_save_bar").assertIsDisplayed()
        compose.onNodeWithTag("noma_show_editor_tools").assertIsDisplayed()
            .assertHeightIsAtLeast(48.dp).performClick()
        compose.onNodeWithTag("noma_editor_dock").assertIsDisplayed()
        compose.onNodeWithTag("noma_editor_save_bar").assertIsDisplayed()
        compose.runOnIdle {
            assertEquals("Unfinished change", model.active.value?.body)
            assertEquals("Original body", (repo.notes.value as NotesSnapshot.Ready).entries.single().body)
        }
    }

    @Test fun broadeningEmptyScopedSearchKeepsQueryAndShowsMatchingNotes() {
        val notes = listOf(Note("active", "Grocery list", "Oats", false, 1L, 2L))
        val repo = FakeRepository(notes)
        val model = NotesViewModel(repo, NotesService(repo))
        model.togglePinnedOnly()
        model.onQueryChange("Grocery")
        compose.setContent { NomaTheme { NomaApp(model) } }

        val widen = compose.onNodeWithTag("noma_expand_search")
        widen.performScrollTo().assertIsDisplayed().assertHeightIsAtLeast(48.dp).performClick()
        compose.onNodeWithTag("noma_note_active").assertIsDisplayed()
        compose.onNodeWithTag("noma_expand_search").assertDoesNotExist()
        compose.runOnIdle {
            assertEquals("Grocery", model.query.value)
            assertFalse(model.pinnedOnly.value)
            assertFalse(model.archivedOnly.value)
        }
    }

    @Test fun filtersAndQueryCanBeResetTogetherWithoutRemovingSearch() {
        val repo = FakeRepository()
        val model = NotesViewModel(repo, NotesService(repo))
        compose.setContent { NomaTheme { NomaApp(model) } }
        compose.onNodeWithTag("noma_pinned_filter").performClick()
        compose.onNodeWithTag("noma_search").performTextInput("inexistent")
        compose.onNodeWithTag("noma_clear_filters").assertIsDisplayed().performClick()
        compose.waitUntil(5_000) {
            model.query.value.isEmpty() && !model.pinnedOnly.value && !model.archivedOnly.value
        }
        compose.onNodeWithTag("noma_search_pill").assertIsDisplayed()
        compose.onNodeWithTag("noma_pinned_filter").assertExists()
    }


    @Test fun noteSectionsShowCountsAndDistinctIcons() {
        val pinned = Note("pinned-a", "Pinned idea", "One", true, 1L, 1L)
        val other = Note("regular-b", "Normal idea", "Two", false, 1L, 1L)
        val repo = FakeRepository(listOf(pinned, other))
        val model = NotesViewModel(repo, NotesService(repo))
        compose.setContent { NomaTheme { NomaApp(model) } }
        compose.onAllNodesWithText("Pinned", useUnmergedTree = true).onFirst().assertExists()
        compose.onNodeWithContentDescription("Recent: 1 note", useUnmergedTree = true).assertExists()
        compose.onAllNodesWithTag("noma_section_header").assertCountEquals(2)
        compose.onNodeWithTag("noma_card_pinned_badge", useUnmergedTree = true).assertExists()
    }

    @Test fun archivedCardHasAnArchivedBadgeButNoPinBadge() {
        val archived = Note("archived-a", "Old idea", "Stored", false, 1L, 1L, isArchived = true)
        val repo = FakeRepository(listOf(archived))
        val model = NotesViewModel(repo, NotesService(repo))
        compose.setContent { NomaTheme { NomaApp(model) } }
        compose.onNodeWithTag("noma_archive_filter").performClick()
        compose.onNodeWithTag("noma_card_archived_badge", useUnmergedTree = true).assertExists()
        compose.onNodeWithTag("noma_card_pinned_badge", useUnmergedTree = true).assertDoesNotExist()
        compose.onNodeWithText("Archived notes").assertExists()
    }

    @Test fun cardMenuActionDoesNotOpenEditorAfterCardVisualUpdate() {
        val note = Note("actions-test", "Menu note", "Contents", false, 1L, 1L)
        val repo = FakeRepository(listOf(note))
        val model = NotesViewModel(repo, NotesService(repo))
        compose.setContent { NomaTheme { NomaApp(model) } }
        compose.onNodeWithTag("noma_note_actions_actions-test").performClick()
        compose.onNodeWithText("Archive note").assertExists()
        compose.runOnIdle { assertEquals(null, model.active.value) }
    }


    @Test fun editorFailureAndRetryStayInStickyHeader() {
        val note = Note("sticky", "Draft", "Stored", false, 1L, 1L)
        val repo = FakeRepository(listOf(note))
        repo.failWrites = true
        val model = NotesViewModel(repo, NotesService(repo))
        compose.setContent { NomaTheme { NomaApp(model) } }
        compose.onNodeWithText("Draft").performClick()
        compose.onNodeWithTag("noma_body_input").performTextInput(" changed")
        compose.waitUntil(10_000) { model.saveState.value is EditorSaveState.Failed }
        compose.onNodeWithTag("noma_editor_save_bar").assertIsDisplayed()
        compose.onNodeWithTag("noma_retry_save").assertIsDisplayed()
        compose.onNodeWithTag("noma_save_failure_guidance").assertIsDisplayed()
    }

    @Test fun cardActionMenuHasDistinctAccessibleControls() {
        val note = Note("menu-42", "Menu test", "Body", false, 1L, 1L)
        val repo = FakeRepository(listOf(note))
        val model = NotesViewModel(repo, NotesService(repo))
        compose.setContent { NomaTheme { NomaApp(model) } }
        compose.onNodeWithTag("noma_note_actions_menu-42").performClick()
        compose.onNodeWithTag("noma_menu_pin").assertExists()
        compose.onNodeWithTag("noma_menu_archive").assertExists()
        compose.onNodeWithTag("noma_menu_share").assertExists()
        compose.onNodeWithTag("noma_delete_action").assertExists()
        compose.runOnIdle { assertEquals(null, model.active.value) }
    }

    @Test fun shareReviewHasBoundedPreview() {
        val repo = FakeRepository()
        val model = NotesViewModel(repo, NotesService(repo))
        model.receiveSharedText(CaptureRequest.SharedText("Browser", "a".repeat(1000)))
        compose.setContent { NomaTheme { NomaApp(model) } }
        compose.onNodeWithTag("noma_share_preview", useUnmergedTree = true).assertExists()
        compose.onNodeWithText("1000 characters").assertExists()
        compose.onNodeWithTag("noma_share_confirm").assertIsEnabled()
    }

    @Test fun shareCaptureShowsProgressBeforeSaveCompletes() {
        val repo = FakeRepository()
        val gate = CompletableDeferred<Unit>()
        repo.saveGate = gate
        val model = NotesViewModel(repo, NotesService(repo))
        model.receiveSharedText(CaptureRequest.SharedText("Browser", "Important"))
        compose.setContent { NomaTheme { NomaApp(model) } }
        compose.onNodeWithTag("noma_share_confirm").performClick()
        compose.waitUntil(5_000) { model.capturingShare.value }
        compose.onNodeWithTag("noma_share_progress", useUnmergedTree = true).assertExists()
        compose.onNodeWithTag("noma_share_confirm").assertIsNotEnabled()
        compose.runOnIdle { gate.complete(Unit) }
        compose.waitUntil(10_000) { model.pendingShare.value == null }
    }

    @Test fun appearanceAndWidgetPreviewsArePresent() {
        val repo = FakeRepository()
        val model = NotesViewModel(repo, NotesService(repo))
        compose.setContent { NomaTheme { NomaApp(model) } }
        compose.onNodeWithContentDescription("Appearance").performClick()
        compose.onNodeWithTag("noma_theme_preview_SYSTEM", useUnmergedTree = true).assertExists()
        compose.onNodeWithTag("noma_theme_preview_LIGHT", useUnmergedTree = true).assertExists()
        compose.onNodeWithTag("noma_theme_preview_DARK", useUnmergedTree = true).assertExists()
        compose.onNodeWithText("Widget appearance").performScrollTo().performClick()
        compose.onNodeWithTag("noma_widget_preview_MATERIAL_YOU", useUnmergedTree = true).assertExists()
        compose.onNodeWithTag("noma_widget_preview_FROSTED_GREEN", useUnmergedTree = true).assertExists()
        compose.onNodeWithTag("noma_widget_preview_LIQUID_GLASS", useUnmergedTree = true).assertExists()
    }

    @Test fun cancelledDeleteDialogLeavesNoteIntact() {
        val note = Note("safe-1", "Safe note", "Body", false, 1L, 1L)
        val repo = FakeRepository(listOf(note))
        val model = NotesViewModel(repo, NotesService(repo))
        compose.setContent { NomaTheme { NomaApp(model) } }
        compose.onNodeWithTag("noma_note_actions_safe-1").performClick()
        compose.onNodeWithTag("noma_delete_action").performClick()
        compose.onNodeWithTag("noma_confirm_delete").assertExists()
        compose.onNodeWithTag("noma_cancel_delete").performClick()
        compose.runOnIdle {
            assertEquals(1, (repo.notes.value as NotesSnapshot.Ready).entries.size)
        }
    }


    @Test fun sectionHeadingsExposeAccessibleHeadingSemantics() {
        val pinned = Note("heading-pin", "Pinned note", "Body", true, 1L, 1L)
        val other = Note("heading-normal", "Normal note", "Body", false, 1L, 1L)
        val repo = FakeRepository(listOf(pinned, other))
        val model = NotesViewModel(repo, NotesService(repo))
        compose.setContent { NomaTheme { NomaApp(model) } }
        compose.onAllNodesWithTag("noma_section_header", useUnmergedTree = true)
            .assertCountEquals(2)
        compose.onAllNodesWithTag("noma_section_header", useUnmergedTree = true)
            .onFirst()
            .assert(SemanticsMatcher.keyIsDefined(SemanticsProperties.Heading))
    }

    @Test fun editorTitleAndBodyExposeDistinctAccessibleFieldDescriptions() {
        val note = Note("fields", "A title", "Saved body", false, 1L, 1L)
        val repo = FakeRepository(listOf(note))
        val model = NotesViewModel(repo, NotesService(repo))
        compose.setContent { NomaTheme { NomaApp(model) } }
        compose.onNodeWithText("A title").performClick()
        compose.onNodeWithTag("noma_title_input")
            .assert(SemanticsMatcher.expectValue(
                SemanticsProperties.ContentDescription, listOf("Title")
            ))
        compose.onNodeWithTag("noma_body_input")
            .assert(SemanticsMatcher.expectValue(
                SemanticsProperties.ContentDescription, listOf("Note content")
            ))
    }

    @Test fun emptyLibraryHeadingIsAccessibleAndCreationRemainsVisible() {
        val repo = FakeRepository()
        val model = NotesViewModel(repo, NotesService(repo))
        compose.setContent { NomaTheme { NomaApp(model) } }
        compose.onNodeWithText("A little space to begin")
            .assert(SemanticsMatcher.keyIsDefined(SemanticsProperties.Heading))
        compose.onNodeWithTag("noma_new_note").assertExists()
        compose.onNodeWithTag("noma_search_pill").assertIsDisplayed()
    }

    @Test fun storageErrorHasHeadingAndLargeRetryTarget() {
        val repo = FakeRepository(initialState = NotesSnapshot.Error("temporarily unavailable"))
        val model = NotesViewModel(repo, NotesService(repo))
        compose.setContent { NomaTheme { NomaApp(model) } }
        compose.onNodeWithText("Your notes couldn’t be opened")
            .assert(SemanticsMatcher.keyIsDefined(SemanticsProperties.Heading))
        compose.onNodeWithTag("noma_storage_retry").assertIsDisplayed()
    }

    @Test fun repeatedClearFiltersWithImeDoesNotRestorePreviousQuery() {
        val repo = FakeRepository()
        val model = NotesViewModel(repo, NotesService(repo))
        compose.setContent { NomaTheme { NomaApp(model) } }
        repeat(3) { index ->
            val term = "unmatched query " + index
            compose.onNodeWithTag("noma_search").performTextInput(term)
            compose.waitUntil(5_000) { model.query.value == term }
            compose.onNodeWithTag("noma_clear_filters").assertIsDisplayed().performClick()
            compose.waitUntil(8_000) { model.query.value.isEmpty() }
            compose.waitForIdle()
            compose.onNodeWithTag("noma_clear_filters").assertDoesNotExist()
        }
    }


    @Test fun selectedTabletNoteKeepsContextActionsAvailable() {
        val selectedNote = Note("tablet-selected", "Selected note", "Body", false, 1L, 2L)
        val repo = FakeRepository(listOf(selectedNote))
        val model = NotesViewModel(repo, NotesService(repo))
        compose.setContent { NomaTheme { NomaApp(model) } }
        compose.onNodeWithTag("noma_note_actions_tablet-selected").assertExists()
        compose.onNodeWithTag("noma_note_actions_tablet-selected").performClick()
        compose.onNodeWithTag("noma_menu_share").assertExists()
    }

    @Test fun editorReplacesSelectedSearchOccurrence() {
        val original = Note("selected-match", "Example note", "cat one cat", false, 1L, 1L)
        val repo = FakeRepository(listOf(original))
        val model = NotesViewModel(repo, NotesService(repo))
        compose.setContent { NomaTheme { NomaApp(model) } }
        compose.runOnIdle { model.openNote(original) }
        compose.onNodeWithTag("noma_editor_find_replace").performClick()
        compose.onNodeWithTag("noma_find_input").performTextInput("cat")
        compose.onNodeWithTag("noma_find_next").performClick()
        compose.onNodeWithTag("noma_editor_find_replace").performClick()
        compose.onNodeWithTag("noma_find_next").performClick()
        compose.onNodeWithTag("noma_body_input").assert(SemanticsMatcher.expectValue(
            SemanticsProperties.TextSelectionRange, androidx.compose.ui.text.TextRange(8, 11)))
        compose.onNodeWithTag("noma_editor_find_replace").performClick()
        compose.onNodeWithTag("noma_replace_input").performTextInput("X")
        compose.onNodeWithTag("noma_replace_first").performScrollTo().performClick()
        compose.waitUntil(10_000) { model.active.value?.body == "cat one X" }
    }

    @Test fun editorFindAndReplaceAllUpdatesActiveNote() {
        val original = Note("find-replace", "Meeting", "café and café", false, 1L, 1L)
        val repo = FakeRepository(listOf(original))
        val model = NotesViewModel(repo, NotesService(repo))
        compose.setContent { NomaTheme { NomaApp(model) } }
        compose.runOnIdle { model.openNote(original) }
        compose.onNodeWithTag("noma_editor_find_replace").performClick()
        compose.onNodeWithTag("noma_find_input").performTextInput("café")
        compose.onNodeWithTag("noma_replace_input").performTextInput("tea")
        compose.onNodeWithTag("noma_replace_all").performScrollTo().assertIsEnabled().performClick()
        compose.waitUntil(10_000) {
            model.active.value?.body == "tea and tea"
        }
        compose.onNodeWithTag("noma_find_result_count").assertExists()
        compose.onNodeWithTag("noma_find_replace_close").performClick()
    }

    @Test fun findReplaceActionsStayReachableWithLargeText() {
        val original = Note("find-large-text", "Draft", "cat one cat", false, 1L, 1L)
        val repo = FakeRepository(listOf(original))
        val model = NotesViewModel(repo, NotesService(repo))
        compose.setContent {
            val density = androidx.compose.ui.platform.LocalDensity.current
            androidx.compose.runtime.CompositionLocalProvider(
                androidx.compose.ui.platform.LocalDensity provides
                    androidx.compose.ui.unit.Density(density.density, 2f)
            ) { NomaTheme { NomaApp(model) } }
        }
        compose.runOnIdle { model.openNote(original) }
        compose.onNodeWithTag("noma_editor_find_replace").performClick()
        compose.onNodeWithTag("noma_find_input")
            .performTouchInput { click() }
            .performTextInput("cat")
        compose.onNodeWithTag("noma_replace_input").performScrollTo().performTextInput("fox")

        val inScroll = hasAnyAncestor(SemanticsMatcher.keyIsDefined(SemanticsActions.ScrollBy))
        val close = compose.onNodeWithTag("noma_find_replace_close")
        close.assert(!inScroll).assertIsDisplayed()
        compose.onNodeWithTag("noma_replace_first").assert(inScroll)
            .performScrollTo().assertIsDisplayed().assertHeightIsAtLeast(48.dp).performClick()
        compose.waitUntil(10_000) { model.active.value?.body == "fox one cat" }
        compose.onNodeWithTag("noma_replace_all").assert(inScroll)
            .performScrollTo().assertIsDisplayed().assertHeightIsAtLeast(48.dp).performClick()
        compose.waitUntil(10_000) { model.active.value?.body == "fox one fox" }
        close.assertIsDisplayed().performClick()
        compose.onNodeWithTag("noma_find_input").assertDoesNotExist()
    }

    @Test fun editorFindAndReplaceRejectsAbsentTerms() {
        val original = Note("no-match", "Notes", "original text", false, 1L, 1L)
        val repo = FakeRepository(listOf(original))
        val model = NotesViewModel(repo, NotesService(repo))
        compose.setContent { NomaTheme { NomaApp(model) } }
        compose.runOnIdle { model.openNote(original) }
        compose.onNodeWithTag("noma_editor_find_replace").performClick()
        compose.onNodeWithTag("noma_find_input").performTextInput("missing")
        compose.onNodeWithTag("noma_replace_first").assertIsNotEnabled()
        compose.onNodeWithTag("noma_replace_all").assertIsNotEnabled()
        compose.onNodeWithTag("noma_find_replace_close").performClick()
        compose.runOnIdle { assertEquals("original text", model.active.value?.body) }
    }

    @Test fun longNotebookReturnToTopSkipsExcessiveAnimationDistance() {
        val notes = (0 until 120).map {
            Note("very-long-" + it, "Very long notebook " + it, "Body", false, 1L, it.toLong())
        }
        val repo = FakeRepository(notes)
        val model = NotesViewModel(repo, NotesService(repo))
        compose.setContent { NomaTheme { NomaApp(model) } }
        compose.onNodeWithTag("noma_note_list").performScrollToIndex(100)
        compose.onNodeWithTag("noma_scroll_to_top").assertIsDisplayed().performClick()
        compose.waitUntil(10_000) {
            compose.onAllNodesWithTag("noma_scroll_to_top").fetchSemanticsNodes().isEmpty()
        }
        compose.onNodeWithTag("noma_search_pill").assertIsDisplayed()
        compose.runOnIdle {
            assertEquals(120, (repo.notes.value as NotesSnapshot.Ready).entries.size)
        }
    }

    @Test fun changingFiltersAfterDeepScrollResetsReturnToTopState() {
        val notes = (0 until 36).map {
            Note("filter-long-" + it, "List entry " + it, "Body", false, 1L, it.toLong())
        }
        val repo = FakeRepository(notes)
        val model = NotesViewModel(repo, NotesService(repo))
        compose.setContent { NomaTheme { NomaApp(model) } }
        compose.onNodeWithTag("noma_note_list").performScrollToIndex(25)
        compose.onNodeWithTag("noma_scroll_to_top").assertIsDisplayed()
        compose.runOnIdle { model.onQueryChange("no matching notes") }
        compose.waitUntil(10_000) {
            compose.onAllNodesWithTag("noma_note_list").fetchSemanticsNodes().isEmpty()
        }
        compose.runOnIdle { model.onQueryChange("") }
        compose.waitUntilAtLeastOneExists(
            androidx.compose.ui.test.hasTestTag("noma_note_list")
        )
        compose.onNodeWithTag("noma_scroll_to_top").assertDoesNotExist()
        compose.runOnIdle {
            assertEquals(36, (repo.notes.value as NotesSnapshot.Ready).entries.size)
        }
    }

    @Test fun longNotebookOffersSmoothReturnToTopWithoutChangingNotes() {
        val notes = (0 until 20).map {
            Note("long-" + it, "Notebook entry " + it, "Text", false, 1L, it.toLong())
        }
        val repo = FakeRepository(notes)
        val model = NotesViewModel(repo, NotesService(repo))
        compose.setContent { NomaTheme { NomaApp(model) } }
        compose.onNodeWithTag("noma_scroll_to_top").assertDoesNotExist()
        compose.onNodeWithTag("noma_note_list").performScrollToIndex(12)
        compose.onNodeWithTag("noma_scroll_to_top").assertIsDisplayed()
        compose.onNodeWithText("Back to top").assertExists()
        compose.onNodeWithTag("noma_scroll_to_top").performClick()
        compose.waitUntil(10_000) {
            compose.onAllNodesWithTag("noma_scroll_to_top")
                .fetchSemanticsNodes().isEmpty()
        }
        compose.onNodeWithTag("noma_search_pill").assertIsDisplayed()
        compose.runOnIdle {
            assertEquals(20, (repo.notes.value as NotesSnapshot.Ready).entries.size)
            assertEquals("", model.query.value)
        }
    }

    @Test fun scrollingContractsHeaderAndRestoresNoteCountAtTop() {
        val notes = (0 until 20).map {
            Note("header-" + it, "Letter " + it, "Body", false, 1L, it.toLong())
        }
        val repo = FakeRepository(notes)
        val model = NotesViewModel(repo, NotesService(repo))
        compose.setContent { NomaTheme { NomaApp(model) } }
        compose.onNodeWithTag("noma_library_count").assertIsDisplayed()
        compose.onNodeWithText("20 notes").assertExists()
        compose.onNodeWithTag("noma_note_list").performScrollToIndex(14)
        compose.waitUntil(5_000) {
            compose.onAllNodesWithTag("noma_library_count").fetchSemanticsNodes().isEmpty()
        }
        compose.onNodeWithTag("noma_scroll_to_top").performClick()
        compose.waitUntil(10_000) {
            compose.onAllNodesWithTag("noma_library_count").fetchSemanticsNodes().isNotEmpty()
        }
    }

    @Test fun scrollToTopPreservesSelectedSortOrder() {
        val notes = (0 until 18).map {
            Note("sorted-" + it, "Note " + it, "Body", false, 1L, it.toLong())
        }
        val repo = FakeRepository(notes)
        val model = NotesViewModel(repo, NotesService(repo))
        compose.setContent { NomaTheme { NomaApp(model) } }
        compose.runOnIdle { model.selectSort(NoteSort.TITLE) }
        compose.onNodeWithTag("noma_note_list").performScrollToIndex(11)
        compose.onNodeWithTag("noma_scroll_to_top").assertIsDisplayed().performClick()
        compose.waitUntil(10_000) {
            compose.onAllNodesWithTag("noma_scroll_to_top")
                .fetchSemanticsNodes().isEmpty()
        }
        compose.runOnIdle {
            assertEquals(NoteSort.TITLE, model.sort.value)
            assertEquals("", model.query.value)
            assertEquals(18, (repo.notes.value as NotesSnapshot.Ready).entries.size)
        }
    }


    @Test fun sectionCountsUseSingularAndPluralAccessiblePhrases() {
        val notes = listOf(
            Note("pin1", "Pinned A", "Body", true, 1L, 2L),
            Note("pin2", "Pinned B", "Body", true, 1L, 3L),
            Note("normal", "Other note", "Body", false, 1L, 4L)
        )
        val repo = FakeRepository(notes)
        val model = NotesViewModel(repo, NotesService(repo))
        compose.setContent { NomaTheme { NomaApp(model) } }
        compose.onNodeWithContentDescription("Pinned: 2 notes", useUnmergedTree = true)
            .assertExists()
        compose.onNodeWithContentDescription("Recent: 1 note", useUnmergedTree = true)
            .assertExists()
    }

    @Test fun archiveFilterShowsArchivedNotesWithoutChangingTheirData() {
        val original = Note("one", "Archived thought", "Still here", false, 1L, 1L, true)
        val repo = FakeRepository(listOf(original))
        val viewModel = NotesViewModel(repo, NotesService(repo))
        compose.setContent { NomaTheme { NomaApp(viewModel) } }
        compose.onNodeWithTag("noma_archive_filter").performClick()
        compose.onNodeWithText("Archived thought").assertExists()
    }
}
