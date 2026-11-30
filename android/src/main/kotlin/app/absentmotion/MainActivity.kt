package app.absentmotion

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.content.pm.ActivityInfo
import android.content.res.Configuration
import android.net.Uri
import android.os.Bundle
import android.os.SystemClock
import android.util.Log
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import app.absentmotion.platform.SystemBars
import androidx.compose.foundation.LocalIndication
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.key
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalDensity
import app.absentmotion.media.dropThumbnails
import app.absentmotion.ui.editor.LocalWide
import app.absentmotion.ui.editor.dropShapeIcons
import app.absentmotion.ui.editor.dropVideoThumbnails
import app.absentmotion.ui.editor.distrustVideoThumbnails
import app.absentmotion.ui.editor.recheckVideoThumbnails
import app.absentmotion.ui.editor.isTablet
import app.absentmotion.ui.editor.tabletEditor
import app.absentmotion.ui.editor.LocalTablet
import androidx.compose.ui.unit.Density
import androidx.compose.ui.graphics.toArgb
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import app.absentmotion.compat.EffectMigration
import app.absentmotion.compat.oldAlightImport
import app.absentmotion.compat.withReimportTipShown
import app.absentmotion.editor.EditorState
import app.absentmotion.editor.MultiSelect
import app.absentmotion.engine.EngineThread
import app.absentmotion.library.AppSettings
import app.absentmotion.library.DiskThread
import app.absentmotion.library.ProjectSaver
import app.absentmotion.library.ProjectVersions
import app.absentmotion.library.Recovery
import app.absentmotion.library.RecoveryHandler
import app.absentmotion.library.RecoveryOffer
import app.absentmotion.library.ImportFailed
import app.absentmotion.library.ImportReport
import app.absentmotion.i18n.txt
import app.absentmotion.library.AlightLinks
import app.absentmotion.library.AlightImportException
import app.absentmotion.library.Importer
import app.absentmotion.library.MediaKeeper
import app.absentmotion.library.MediaRelink
import app.absentmotion.library.ProjectStore
import app.absentmotion.library.sharedProjectLink
import app.absentmotion.library.TemplateStore
import app.absentmotion.model.Layer
import app.absentmotion.model.XmlNode
import app.absentmotion.model.formatFloats
import app.absentmotion.model.fontNames
import app.absentmotion.fonts.FontName
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.job
import app.absentmotion.ui.home.EmbedRequest
import app.absentmotion.ui.home.TemplateEditor
import app.absentmotion.model.Scene
import app.absentmotion.model.withCopiedLayerIds
import app.absentmotion.model.ShapeCatalog
import app.absentmotion.ui.editor.EditorScreen
import app.absentmotion.ui.export.ExportScreen
import app.absentmotion.ui.home.HomeScreen
import app.absentmotion.ui.home.LowMemoryNotice
import app.absentmotion.i18n.Ltr
import app.absentmotion.i18n.inAppLanguage
import app.absentmotion.ui.onboarding.FirstRun
import app.absentmotion.ui.onboarding.Onboarding
import app.absentmotion.ui.home.OpenFailedDialog
import app.absentmotion.ui.home.OpeningOverlay
import app.absentmotion.ui.home.ClosedDialog
import app.absentmotion.ui.home.OutdatedHint
import app.absentmotion.ui.home.outdatedNow
import app.absentmotion.library.CrashEntry
import app.absentmotion.library.CrashLogs
import app.absentmotion.library.DebugLog
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import app.absentmotion.ui.home.UnsupportedPhone
import app.absentmotion.ui.home.UpdateAskDialog
import app.absentmotion.ui.home.UpdateDialog
import app.absentmotion.ui.home.Updates
import app.absentmotion.ui.home.autoBackupIfDue
import app.absentmotion.ui.home.VersionHistory
import app.absentmotion.ui.theme.PressIndication
import app.absentmotion.ui.theme.enterFade
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.async
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import app.absentmotion.ui.editor.MediaPicks
import app.absentmotion.ui.theme.Am
import app.absentmotion.ui.theme.enterZoom

class MainActivity : ComponentActivity() {
    private val visualPicker = registerForActivityResult(androidx.activity.result.contract.ActivityResultContracts.PickVisualMedia()) { uri ->
        if (uri != null) MediaPicks.addPictures(listOf(uri))
    }
    private val filePicker = registerForActivityResult(androidx.activity.result.contract.ActivityResultContracts.OpenMultipleDocuments()) { MediaPicks.addPictures(it) }
    private val soundPicker = registerForActivityResult(androidx.activity.result.contract.ActivityResultContracts.OpenMultipleDocuments()) { MediaPicks.addSounds(it) }
    private val notifyPermission = registerForActivityResult(androidx.activity.result.contract.ActivityResultContracts.RequestPermission()) { }
    private val treePicker = registerForActivityResult(androidx.activity.result.contract.ActivityResultContracts.OpenDocumentTree()) { uri ->
        if (uri != null) app.absentmotion.platform.LinkedMediaTrees.picked(applicationContext, uri)
    }
    internal lateinit var store: ProjectStore
    internal lateinit var settings: AppSettings
    private lateinit var templates: TemplateStore
    internal val engine by lazy { EngineThread(background = Am.PreviewBg.toArgb(), context = applicationContext) { settings.openGl } }
    internal var editor by mutableStateOf<EditorState?>(null)
    private var crashSaver: RecoveryHandler? = null
        private set
    private var closingEditor = false
    private var cameFromEditor = false
    private var exportingFromList by mutableStateOf<Scene?>(null)
    private var imported by mutableStateOf<List<ImportReport>>(emptyList())
    private var importPreview by mutableStateOf<ImportReport?>(null)
    private var editingTemplate by mutableStateOf<String?>(null)
    private var firstRun by mutableStateOf<FirstRun?>(null)
    private var whatsNew by mutableStateOf<app.absentmotion.ui.home.WhatsNew?>(null)
    private var opening by mutableStateOf(false)
    private var openingProject by mutableStateOf(false)
    private var openFailed by mutableStateOf<String?>(null)
    private var openJob: kotlinx.coroutines.Job? = null
    private var closeAnyway = false
    private var saveFailed by mutableStateOf(false)
    private var historyFor by mutableStateOf<Triple<String, String, Boolean>?>(null)
    private var projectsChanged by mutableIntStateOf(0)
    private lateinit var recovery: Recovery
    private var recovered by mutableStateOf<RecoveryOffer?>(null)
    private var crashed by mutableStateOf<CrashEntry?>(null)
    private var importFailed by mutableStateOf<String?>(null)
    private var importProgress by mutableStateOf<Float?>(null)
    private var importDetail by mutableStateOf<String?>(null)
    private var openingDetail by mutableStateOf<String?>(null)
    private var sharedMedia by mutableStateOf<List<SharedMedia>>(emptyList())
    private var projectLinkInput by mutableStateOf<String?>(null)
    private var linkAutoImport by mutableStateOf(false)
    private var fontOffer by mutableStateOf<Pair<EditorState, List<String>>?>(null)
    private val fontsDeclined = HashSet<String>()
    private var engineProblem by mutableStateOf<String?>(null)
    private var problemShown by mutableStateOf(false)
    private var elementNav: ((String) -> Unit)? = null
    private var effectLanguage = ""
    internal var memoryLow: () -> Boolean = { false }
    internal var afterImport: () -> Unit = {}

    override fun attachBaseContext(newBase: Context) = super.attachBaseContext(newBase.inAppLanguage())

    override fun onCreate(savedInstanceState: Bundle?) {
        val started = SystemClock.elapsedRealtime()
        SystemBars.screen(this, !app.absentmotion.platform.systemDark(this))
        super.onCreate(savedInstanceState)
        runCatching {
            coil3.SingletonImageLoader.setSafe {
                coil3.ImageLoader.Builder(this).components {
                    add(coil3.network.okhttp.OkHttpNetworkFetcherFactory())
                }.build()
            }
        }
        if (android.os.Build.VERSION.SDK_INT < 28) window.setSoftInputMode(window.attributes.softInputMode or android.view.WindowManager.LayoutParams.SOFT_INPUT_STATE_HIDDEN)
        app.absentmotion.i18n.keepLegacyLanguage(this)
        app.absentmotion.i18n.AppText.install(this)
        effectLanguage = app.absentmotion.i18n.currentLanguage(this).tag
        followScreenSize(resources.configuration)
        store = ProjectStore(this)
        settings = AppSettings(this)
        if (app.absentmotion.media.FfampProbe.available) {
            runCatching { app.absentmotion.media.MediaBackend.ffampReaders = app.absentmotion.ffamp.FfampMedia }
                .onFailure { Log.w("AMMedia", "FFamp is not available on this build", it) }
        }
        app.absentmotion.media.MediaBackend.enabled = settings.ffamp
        runCatching { app.absentmotion.ai.McpServer.sync(applicationContext, settings) }
        lifecycleScope.launch(kotlinx.coroutines.Dispatchers.IO) {
            runCatching { app.absentmotion.compat.AureaBackend.ensure(applicationContext) }
        }
        templates = TemplateStore(this)
        recovery = Recovery(File(filesDir, "recovery"))
        CrashLogs.install(this)
        DebugLog.install(this)
        crashSaver = RecoveryHandler.install(recovery) { editor?.let { it.projectId to it.project.toXml() } }
        val reopen = savedInstanceState?.getString(OPEN_PROJECT)
        lifecycleScope.launch {
            val (offer, crash) = withContext(DiskThread.dispatcher) { runCatching { recovery.pending(store) }.getOrNull() to runCatching { CrashLogs.collect(applicationContext) }.getOrNull() }
            crashed = crash
            recovered = offer
            if (reopen != null && offer?.id != reopen && editor == null && !opening && !openingProject) {
                openingProject = true
                openJob = lifecycleScope.launch {
                    try {
                        val state = openNow(reopen) ?: return@launch
                        state.frame = savedInstanceState.getInt(OPEN_FRAME).coerceIn(0, state.scene.lastFrame)
                        if (savedInstanceState.containsKey(OPEN_LAYER)) state.selectedId = savedInstanceState.getLong(OPEN_LAYER)
                        if (state.selected == null) state.selectedId = null
                    } finally { openingProject = false }
                }
            }
        }
        lifecycleScope.launch {
            kotlinx.coroutines.delay(15_000)
            while (editor != null || opening || editingTemplate != null || exportingFromList != null || firstRun != null || !lifecycle.currentState.isAtLeast(androidx.lifecycle.Lifecycle.State.RESUMED)) kotlinx.coroutines.delay(30_000)
            autoBackupIfDue(applicationContext, settings)
            app.absentmotion.library.sweepStorageDaily(applicationContext)
        }
        lifecycleScope.launch(Dispatchers.IO) { ShapeCatalog.load(applicationContext) }
        lifecycleScope.launch(Dispatchers.IO) { app.absentmotion.ai.AiDevice.recover(applicationContext) }
        lifecycleScope.launch(Dispatchers.IO) {
            runCatching { app.absentmotion.export.MediaStoreExport(applicationContext).discardAbandoned() }
            runCatching { app.absentmotion.library.sweepStaleTemps(filesDir, cacheDir) }
            runCatching { app.absentmotion.ai.AiModel.dropReplaced(applicationContext) }
        }
        val openElement: (String) -> Unit = { id ->
            editor?.let { it.playing = false; it.endGesture(); it.saver.snapshot(it.project.toXml()) }
            MultiSelect.clear()
            open(id)
        }
        elementNav = openElement
        app.absentmotion.editor.ElementNav.open = openElement
        MediaPicks.install(
            this,
            { visualPicker.launch(androidx.activity.result.PickVisualMediaRequest(androidx.activity.result.contract.ActivityResultContracts.PickVisualMedia.ImageAndVideo)) },
            { filePicker.launch(arrayOf("image/*", "video/*", "audio/*")) },
            { soundPicker.launch(arrayOf("audio/*", "application/ogg", "application/x-flac")) },
        ) { editor?.projectId }
        app.absentmotion.platform.LinkedMediaTrees.install(this, applicationContext) { treePicker.launch(null) }
        app.absentmotion.media.MediaLibrarySource.linkedMedia = app.absentmotion.platform.LinkedMediaTrees::listVisual
        lifecycleScope.launch {
            androidx.compose.runtime.snapshotFlow { editor }.collectLatest { state ->
                if (state == null) return@collectLatest
                while (true) {
                    androidx.compose.runtime.snapshotFlow { MediaPicks.waiting }.first { it > 0 }
                    MediaPicks.deliver(state, applicationContext)
                }
            }
        }
        watchMemory()
        TestHooks.start(this)
        lifecycleScope.launch { androidx.compose.runtime.snapshotFlow { settings.openGl }.drop(1).collect { engine.restart() } }
        app.absentmotion.ui.home.Updater.calm = ::updateCalm
        app.absentmotion.ui.home.Updater.atLaunch(applicationContext, open = intent.action == app.absentmotion.ui.home.UpdateService.OpenUpdate)
        lifecycleScope.launch { engineWorks() }
        firstRun = FirstRun.of(settings, TestHooks.onboarding(intent).takeIf { savedInstanceState == null })
        whatsNew = app.absentmotion.ui.home.WhatsNewNotes.pending(this, settings)
        window.setBackgroundDrawable(android.graphics.drawable.ColorDrawable(Am.HomeBg.toArgb()))
        importShared()
        setContent {
            app.absentmotion.ui.theme.ThemeFadeHost {
            app.absentmotion.ui.theme.FollowSystemTheme(settings)
            val open = editor
            val light = if ((open == null || open.toolOpen != 0) && editingTemplate == null) Am.homeIsLight else Am.editorIsLight
            val homeBg = Am.HomeBg
            LaunchedEffect(homeBg) { window.setBackgroundDrawable(android.graphics.drawable.ColorDrawable(homeBg.toArgb())) }
            LaunchedEffect(light) { SystemBars.screen(this@MainActivity, light) }
            val density = LocalDensity.current.density
            val fontScale = LocalDensity.current.fontScale
            val dense = remember(density, fontScale) { Density(density, fontScale.coerceAtMost(EDITOR_FONT_LIMIT)) }
            val softPress = isTablet(androidx.compose.ui.platform.LocalConfiguration.current.smallestScreenWidthDp)
            val editorPress = remember(Am.PressEditor, softPress) { PressIndication(Am.PressEditor, soft = softPress) }
            val homePress = remember(Am.PressHome, softPress) { PressIndication(Am.PressHome, soft = softPress) }
            val systemHaptics = androidx.compose.ui.platform.LocalHapticFeedback.current
            val haptics = remember(systemHaptics) { app.absentmotion.platform.AppHaptics(applicationContext, systemHaptics) { settings.vibration } }
            CompositionLocalProvider(androidx.compose.ui.platform.LocalHapticFeedback provides haptics, LocalIndication provides if (open == null) homePress else editorPress, LocalDensity provides remember(density, fontScale) { Density(density, fontScale.coerceAtMost(UI_FONT_LIMIT)) }) {
                val first = firstRun
                val outdated = outdatedNow(settings)
                val screen = when {
                    open != null -> "editing a project"
                    first != null -> "first start"
                    editingTemplate != null -> "editing a template"
                    else -> "home"
                }
                LaunchedEffect(screen) { CrashLogs.onScreen(screen) }
                if (open == null && first != null) {
                    Onboarding(settings, first, { engine }) { firstRun = null; app.absentmotion.ui.tutorial.Tutorial.firstRunFinished(settings) }
                } else if (open == null) {
                    LaunchedEffect(settings.autoUpdateCheck) { if (settings.autoUpdateCheck) Updates.atStart(applicationContext, settings) }
                    val returning = remember { cameFromEditor }
                    Box(Modifier.fillMaxSize().then(if (returning) Modifier.enterFade() else Modifier)) {
                        val config = LocalConfiguration.current
                        CompositionLocalProvider(LocalWide provides tabletEditor(config.smallestScreenWidthDp, config.screenWidthDp), LocalTablet provides isTablet(config.smallestScreenWidthDp)) {
                            HomeScreen(
                                store, settings, onOpen = ::open, onExport = ::exportFromList,
                                imported = imported, onImportShown = { imported = emptyList() }, onImportFile = { importUris(listOf(it)) },
                                onTemplate = { id -> if (!opening && !openingProject) { openingProject = true; openJob = lifecycleScope.launch { try { if (engineWorks()) editingTemplate = id } finally { openingProject = false } } } }, onTemplateProject = ::projectFromTemplate,
                                onHistory = { historyFor = Triple(it.id, it.title, it.damaged) }, onCollect = ::collectMedia, changes = projectsChanged,
                                onImportLink = { if (!opening && !openingProject) projectLinkInput = "" },
                            )
                        }
                        editingTemplate?.let { id ->
                            CompositionLocalProvider(LocalDensity provides dense) { TemplateEditor(id, engine, settings, onClose = { editingTemplate = null }, onContinue = ::projectFromTemplate) }
                        }
                        importPreview?.let { report ->
                            CompositionLocalProvider(LocalDensity provides dense) {
                                Box(Modifier.fillMaxSize().enterFade()) {
                                    app.absentmotion.ui.home.ProjectPreviewScreen(
                                        store, engine, report.id,
                                        onOpen = { id -> importPreview = null; projectsChanged++; open(id) },
                                        onClose = { importPreview = null; projectsChanged++ },
                                    )
                                }
                            }
                        }
                        exportingFromList?.let { ExportScreen(it, 0, engine, settings, fromProjectList = true, outdated) { exportingFromList = null } }
                        LowMemoryNotice()
                    }
                } else {
                    Box(Modifier.fillMaxSize().enterZoom()) {
                        val embed = EmbedRequest.templateId
                        if (embed != null) CompositionLocalProvider(LocalDensity provides dense) { TemplateEditor(embed, engine, settings, onClose = { endEmbed(open) }) { scene -> embedTemplate(open, scene) } }
                        else {
                            val screen = LocalConfiguration.current
                            CompositionLocalProvider(LocalWide provides tabletEditor(screen.smallestScreenWidthDp, screen.screenWidthDp), LocalTablet provides isTablet(screen.smallestScreenWidthDp), app.absentmotion.ui.editor.panels.LocalVibration provides settings.vibration, LocalDensity provides dense) {
                                key(open) { Ltr { EditorScreen(open, onExit = ::closeEditor) } }
                            }
                        }
                        if (open.exportOpen) ExportScreen(open.project, open.exportFrame, engine, settings, fromProjectList = false, outdated) { open.exportOpen = false }
                    }
                }
                if (opening || openingProject) OpeningOverlay(
                    onCancel = { openJob?.cancel() },
                    progress = importProgress.takeIf { opening && !openingProject },
                    detail = importDetail.takeIf { opening && !openingProject } ?: openingDetail,
                )
                engineProblem?.takeIf { problemShown }?.let { problem ->
                    UnsupportedPhone(problem, onClose = { problemShown = false }, onRetry = {
                        problemShown = false
                        engineProblem = null
                        lifecycleScope.launch {
                            if (!engineWorks()) problemShown = true
                        }
                    })
                }
                projectLinkInput?.let { input ->
                    app.absentmotion.ui.home.ProjectLinkDialog({ projectLinkInput = null; linkAutoImport = false }, input, autoStart = linkAutoImport) { uri, _ ->
                        // The downloader deletes its temporary file as soon as this
                        // callback returns, while the import runs in the background.
                        // Move it somewhere durable first, off the main thread, so a
                        // large project neither freezes the dialog nor gets pulled
                        // out from under the importer.
                        val temp = File(cacheDir, "project-link-" + System.nanoTime() + ".dat")
                        withContext(Dispatchers.IO) {
                            val source = File(uri.path.orEmpty())
                            if (!source.renameTo(temp)) {
                                runCatching { source.inputStream().use { input -> temp.outputStream().use { input.copyTo(it) } } }
                                    .getOrElse { temp.delete(); throw app.absentmotion.library.ImportFailed(app.absentmotion.i18n.txt(R.string.project_link_download_failed)) }
                            }
                        }
                        importUris(listOf(Uri.fromFile(temp)), cleanup = listOf(temp))
                    }
                }
                openFailed?.let { id -> OpenFailedDialog({ openFailed = null; historyFor = Triple(id, "", false) }, outdated) { openFailed = null } }
                importFailed?.let { reason ->
                    AlertDialog(
                        onDismissRequest = { importFailed = null },
                        text = {
                            Column {
                                Text(stringResource(R.string.home_import_failed, reason), color = Am.Navy)
                                OutdatedHint(outdated, Modifier.padding(top = 8.dp))
                            }
                        },
                        confirmButton = { TextButton({ importFailed = null }) { Text(stringResource(R.string.ok), color = Am.Navy) } },
                        containerColor = Am.Card,
                    )
                }
                fontOffer?.takeIf { it.first === open }?.let { (state, names) ->
                    AlertDialog(
                        onDismissRequest = { declineFonts(state) },
                        title = { Text(stringResource(R.string.fonts_missing_title)) },
                        text = { Text(stringResource(R.string.fonts_missing_body, names.joinToString(", ") { FontName.parse(it).label })) },
                        confirmButton = { TextButton({ downloadFonts(names) }) { Text(stringResource(R.string.update_download), color = Am.Accent) } },
                        dismissButton = { TextButton({ declineFonts(state) }) { Text(stringResource(R.string.update_not_now), color = Am.Accent) } },
                        containerColor = Am.Field, titleContentColor = Am.OnDark, textContentColor = Am.OnDark,
                    )
                }
                if (saveFailed && open != null) AlertDialog(
                    onDismissRequest = { saveFailed = false },
                    text = { Text(stringResource(R.string.home_close_save_failed)) },
                    confirmButton = { TextButton({ saveFailed = false; closeEditor() }) { Text(stringResource(R.string.home_save_failed_retry), color = Am.Accent) } },
                    dismissButton = { TextButton({ saveFailed = false; closeAnyway = true; closeEditor() }) { Text(stringResource(R.string.home_save_failed_leave), color = Am.Accent) } },
                    containerColor = Am.Field, textContentColor = Am.OnDark,
                )
                if (open?.historyOpen == true) VersionHistory(store, open.projectId, open.project.title, engine, onRestore = { restoreVersion(open.projectId, it) }, editor = true) { open.historyOpen = false }
                historyFor?.let { (id, title, damaged) ->
                    VersionHistory(store, id, title, engine, onRestore = { restoreVersion(id, it) }, onDelete = if (damaged) { { deleteDamaged(id) } } else null) { historyFor = null }
                }
                val offer = recovered
                if (problemShown) Unit
                else if (open == null && !opening && (offer != null || crashed != null)) ClosedDialog(
                    crashed, offer?.title, outdated,
                    onRestore = { seenCrash(outdated != null); offer?.let { answerRecovery(it, true) } },
                    onDiscard = { seenCrash(outdated != null); offer?.let { answerRecovery(it, false) } },
                    onClose = { seenCrash(outdated != null) },
                ) else if (open == null && first == null && !opening && editingTemplate == null && exportingFromList == null) {
                    val notes = whatsNew
                    if (notes != null) app.absentmotion.ui.home.WhatsNewDialog(notes) { whatsNew = null; app.absentmotion.ui.home.WhatsNewNotes.seen(this, settings) }
                    else UpdateDialog(settings)
                }
                app.absentmotion.ui.tutorial.TutorialHost(
                    open, store, settings,
                    homeFree = open == null && first == null && !opening && editingTemplate == null && exportingFromList == null && importPreview == null && offer == null && crashed == null && !problemShown && imported.isEmpty() && whatsNew == null && sharedMedia.isEmpty(),
                    onOpen = ::open, onCloseEditor = ::closeEditor, onChanged = { projectsChanged++ },
                )
            }
        }
        }
        window.decorView.postDelayed({ askUpdateNotifications() }, 1_500)
        Log.i("AMStart", "onCreate took ${SystemClock.elapsedRealtime() - started} ms")
        androidx.core.view.OneShotPreDrawListener.add(window.decorView) { Log.i("AMStart", "first frame after ${SystemClock.elapsedRealtime() - started} ms") }
    }



    private fun askUpdateNotifications() {
        if (Build.VERSION.SDK_INT < 33) return
        if (checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED) return
        if (!settings.autoUpdateCheck) return
        val prefs = getSharedPreferences("updates", Context.MODE_PRIVATE)
        if (prefs.getBoolean("permissionAsked", false)) return
        prefs.edit().putBoolean("permissionAsked", true).apply()
        runCatching { notifyPermission.launch(Manifest.permission.POST_NOTIFICATIONS) }
    }

    private fun updateCalm() = lifecycle.currentState.isAtLeast(androidx.lifecycle.Lifecycle.State.RESUMED) && editor == null && !closingEditor && !opening && !openingProject &&
        editingTemplate == null && exportingFromList == null && importPreview == null && firstRun == null && recovered == null && crashed == null && !problemShown && whatsNew == null &&
        settings.updatesAsked && !app.absentmotion.export.ExportRun.running

    private fun importShared() {
        val links = ImportHandOff.takeText()
        if (links.isNotEmpty() && projectLinkInput == null) {
            val shared = links.firstNotNullOfOrNull(::sharedProjectLink)
            if (shared != null) {
                projectLinkInput = shared.toString()
                linkAutoImport = true
            } else {
                importFailed = getString(R.string.share_no_project)
            }
        }
        val uris = ImportHandOff.take().map(Uri::parse)
        if (uris.isEmpty()) return
        val target = editor?.takeUnless { closingEditor }
        lifecycleScope.launch {
            val classified = withContext(Dispatchers.IO) { uris.map { it to readSharedMedia(it) } }
            val projects = classified.filter { it.second == null }.map { it.first }
            if (projects.isNotEmpty()) importUris(projects)
            val media = classified.mapNotNull { it.second }
            if (media.isEmpty()) return@launch
            if (target != null && editor === target && !closingEditor) queueSharedMedia(target.projectId, media)
            else sharedMedia += media
        }
    }

    private fun openShared(id: String?) {
        val media = sharedMedia
        if (media.isEmpty() || editor != null || opening || openingProject) return
        openingProject = true
        openJob = lifecycleScope.launch {
            try {
                val project = id ?: try { createSharedProject(applicationContext, store, settings, media) }
                catch (e: kotlinx.coroutines.CancellationException) { throw e }
                catch (e: Exception) { Log.w("AMImport", "cannot create a project from shared media", e); null }
                if (project == null) {
                    Toast.makeText(this@MainActivity, getString(R.string.home_create_project_failed), Toast.LENGTH_LONG).show()
                    return@launch
                }
                val state = openNow(project) ?: return@launch
                sharedMedia = sharedMedia.drop(media.size)
                queueSharedMedia(state.projectId, media)
            } finally { openingProject = false }
        }
    }

    private fun importUris(uris: List<Uri>, cleanup: List<File> = emptyList()) {
        lifecycleScope.launch {
            val reports = ArrayList<ImportReport>()
            var failure: String? = null
            val overlay = !opening
            if (overlay) { opening = true; openJob = coroutineContext.job }
            fun size(bytes: Long) = android.text.format.Formatter.formatFileSize(this@MainActivity, bytes)
            try {
                CrashLogs.during("importing") { withContext(Dispatchers.IO) {
                    val job = coroutineContext.job
                    val span = 1f / uris.size
                    for ((index, uri) in uris.withIndex()) {
                        val base = index * span
                        val alight = AlightLinks.isShareLink(uri)
                        val downloadPart = if (alight) 0.78f else 0f
                        importProgress = base
                        importDetail = null
                        val remote = if (alight) try {
                            runOnUiThread { importDetail = getString(R.string.import_downloaded, size(0)) }
                            withContext(Dispatchers.IO) {
                                AlightLinks.download(applicationContext, uri) { done, total ->
                                    runOnUiThread {
                                        val fraction = if (total > 0) done.toFloat().coerceAtMost(total.toFloat()) / total else 0f
                                        importProgress = base + fraction * downloadPart * span
                                        importDetail = if (total > 0) getString(R.string.import_downloading, size(done), size(total)) else getString(R.string.import_downloaded, size(done))
                                    }
                                }
                            }
                        } catch (e: AlightImportException) {
                            throw ImportFailed(txt(R.string.library_err_alight_unavailable))
                        } else null
                        runOnUiThread {
                            importProgress = base + downloadPart * span
                            importDetail = getString(if (alight) R.string.import_preparing else R.string.import_reading)
                        }
                        val importer = Importer.forApp(applicationContext, store) { part ->
                            runOnUiThread {
                                importProgress = (base + (downloadPart + part * (1f - downloadPart)) * span).coerceIn(0f, 1f)
                                if (part > 0.45f) importDetail = getString(R.string.import_preparing)
                            }
                        }
                        try {
                            val parsed = if (remote != null) importer.import(remote) else importer.import {
                                contentResolver.openInputStream(uri)?.let { stoppable(it, job) }
                            }
                            reports += parsed.map {
                                afterImport()
                                if (!it.template) it else templates.adopt(store, it.id, engine)?.let { id -> it.copy(id = id) } ?: it.copy(template = false)
                            }.onEach { report ->
                                DebugLog.write("import", "project \"${report.title}\" (${report.id}) sections: " +
                                    report.sections.joinToString(" | ") { (heading, lines) -> heading.resolve(this@MainActivity) + ": " + lines.joinToString("; ") { it.resolve(this@MainActivity) } })
                            }
                        } finally {
                            remote?.delete()
                        }
                    }
                    runOnUiThread {
                        importProgress = 1f
                        importDetail = getString(R.string.import_preparing)
                    }
                } }
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: OutOfMemoryError) {
                Log.w("AMImport", "no memory left to import", e)
                failure = failure ?: getString(R.string.crash_reason_memory)
            } catch (e: Exception) {
                Log.w("AMImport", "cannot import", e)
                DebugLog.write("import", "failed: ${e.javaClass.simpleName}: ${e.message}")
                failure = failure ?: (e as? ImportFailed)?.text?.resolve(this@MainActivity) ?: getString(R.string.backup_open_failed).takeIf { e is SecurityException } ?: e.message ?: getString(R.string.library_err_unsupported_type)
            } finally {
                cleanup.forEach { it.delete() }
                if (overlay) opening = false
                importProgress = null
                importDetail = null
                projectsChanged++
            }
            failure?.let { importFailed = it }
            val preview = reports.firstOrNull { !it.template && !it.element }
            if (preview != null) {
                imported = emptyList()
            } else if (reports.isNotEmpty()) imported = reports
            var drawn = false
            for (report in reports) if (!report.template) {
                val scene = withContext(Dispatchers.IO) { store.load(report.id) } ?: continue
                drawn = saveThumbnail(scene, scene.totalTime / 2, report.id) || drawn
            }
            if (drawn) projectsChanged++
            if (preview != null) open(preview.id)
        }
    }

    private fun stoppable(input: java.io.InputStream, job: kotlinx.coroutines.Job) = object : java.io.FilterInputStream(input) {
        override fun read(): Int { job.ensureActive(); return super.read() }
        override fun read(b: ByteArray, off: Int, len: Int): Int { job.ensureActive(); return super.read(b, off, len) }
    }

    private fun offerFonts(state: EditorState) {
        val library = engine.fonts ?: return
        if (state.projectId in fontsDeclined) return
        lifecycleScope.launch {
            val missing = withContext(Dispatchers.IO) { state.project.fontNames().filter { FontName.parse(it).source == "googlefonts" && library.localFile(it) == null } }
            if (missing.isNotEmpty() && editor === state) fontOffer = state to missing
        }
    }

    private fun declineFonts(state: EditorState) {
        fontsDeclined += state.projectId
        fontOffer = null
    }

    private fun downloadFonts(names: List<String>) {
        fontOffer = null
        val library = engine.fonts ?: return
        lifecycleScope.launch {
            if (names.count { library.resolve(it, download = true) == null } > 0) Toast.makeText(this@MainActivity, getString(R.string.font_load_failed_body), Toast.LENGTH_LONG).show()
        }
    }

    private suspend fun saveThumbnail(scene: Scene, timeMs: Int, id: String, xml: String? = null): Boolean {
        val longSide = maxOf(scene.width, scene.height, 1)
        return engine.stillPng(xml ?: withContext(Dispatchers.Default) { scene.toXml() }, timeMs, (256 * scene.width / longSide).coerceAtLeast(1), (256 * scene.height / longSide).coerceAtLeast(1), store.thumbnailFile(id))
    }

    private fun projectFromTemplate(scene: Scene) {
        if (opening) return
        opening = true
        openJob = lifecycleScope.launch {
            val project = try { withContext(Dispatchers.IO) { templates.createProject(scene, store) } }
            catch (e: java.io.IOException) {
                Toast.makeText(this@MainActivity, getString(R.string.home_create_project_failed), Toast.LENGTH_LONG).show()
                return@launch
            } finally { opening = false }
            editingTemplate = null
            open(project)
        }
    }

    private fun endEmbed(state: EditorState) {
        EmbedRequest.templateId = null
        engine.setScene(state.scene)
    }

    private fun embedTemplate(state: EditorState, template: Scene) {
        if (opening) return
        opening = true
        openJob = lifecycleScope.launch {
            val local = try { withContext(Dispatchers.IO) { templates.localize(template, store.mediaDir(state.projectId)) } }
            catch (e: java.io.IOException) {
                Toast.makeText(this@MainActivity, getString(R.string.template_add_failed), Toast.LENGTH_LONG).show()
                return@launch
            } finally { opening = false }
            val start = state.scene.frameStart(state.frame)
            val id = Layer.newId()
            val copied = local.withCopiedLayerIds().node
            val inner = copied.copy(children = copied.children.filterNot { it.name == "media" })
            val layer = Layer(XmlNode("embedScene", linkedMapOf("id" to "$id", "label" to local.title.ifBlank { getString(R.string.template) }, "startTime" to "$start", "endTime" to "${start + local.totalTime}"),
                listOf(XmlNode("transform", children = listOf(XmlNode("location", mapOf("value" to formatFloats(floatArrayOf(state.scene.width / 2f, state.scene.height / 2f, 0f)))))), inner)))
            state.edit { it.add(layer, local.media) }
            state.selectedId = id
            endEmbed(state)
        }
    }

    internal val migration by lazy { EffectMigration.read(applicationContext) }

    private suspend fun loadInBackground(id: String): Scene? {
        opening = true
        val started = SystemClock.elapsedRealtime()
        var tip = false
        val scene = try {
            openingDetail = getString(R.string.opening_reading)
            val xml = withContext(DiskThread.dispatcher) { store.text(id) }
            val loaded = CrashLogs.during("opening a project") {
                withContext(DiskThread.dispatcher) { xml?.let { store.load(id, it) } }
            }
            if (xml != null) {
                DiskThread.executor.execute { runCatching { store.versions.snapshot(id, xml) } }
            }
            loaded?.let { scene ->
                openingDetail = getString(R.string.opening_media)
                withContext(Dispatchers.IO) {
                    ShapeCatalog.load(applicationContext)
                    val relinked = MediaRelink.relink(this@MainActivity, scene)
                    openingDetail = getString(R.string.opening_effects)
                    val migrated = if (EffectMigration.needsMigration(relinked)) migration.migrate(relinked)
                        else EffectMigration.Result(relinked, emptyMap(), emptySet())
                    if (migrated.dropped.isNotEmpty()) DebugLog.write("import", "project $id could not carry over: ${migrated.dropped.joinToString("; ")}")
                    migrated.scene
                        .let { if (it.oldAlightImport()) it.withReimportTipShown().also { tip = true } else it }.also {
                        if (it != scene) try { store.save(id, it) } catch (e: java.io.IOException) { Log.e("AMStore", "cannot save the updated project $id", e) }
                    }
                }
            }.also {
                val ms = SystemClock.elapsedRealtime() - started
                Log.i("AMStart", "project $id loaded in $ms ms")
                DebugLog.write("project", "opened $id in $ms ms, ${it?.node?.children?.size ?: 0} root nodes")
            }
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: Throwable) {
            Log.e("AMStore", "cannot open project $id", e)
            null
        } finally {
            opening = false
            openingDetail = null
        }
        if (scene == null) openFailed = id
        if (tip) Toast.makeText(this, getString(R.string.alight_reimport_tip), Toast.LENGTH_LONG).show()
        return scene
    }

    private fun exportFromList(id: String) {
        if (opening || openingProject) return
        openingProject = true
        openJob = lifecycleScope.launch { try { if (engineWorks()) exportingFromList = loadInBackground(id) } finally { openingProject = false } }
    }

    private fun open(id: String) {
        if (opening || openingProject || closingEditor) return
        openingProject = true
        openJob = lifecycleScope.launch { try { openNow(id) } finally { openingProject = false } }
    }

    private suspend fun engineWorks(): Boolean {
        var failure: String? = null
        val finished = kotlinx.coroutines.withTimeoutOrNull(90_000) {
            failure = engine.startResult()
            true
        } ?: false
        if (finished && failure == null) return true
        engineProblem = failure ?: "engine start timed out"
        DebugLog.write("engine", "start failed: $engineProblem")
        problemShown = true
        return false
    }

    internal suspend fun openNow(id: String): EditorState? {
        return kotlinx.coroutines.coroutineScope {
            openingDetail = getString(R.string.opening_engine)
            val engineReady = async(kotlinx.coroutines.Dispatchers.Default) { engineWorks() }
            val scene = loadInBackground(id)
            if (!engineReady.await() || scene == null) return@coroutineScope null
            openingDetail = getString(R.string.opening_preparing)
            try {
                cameFromEditor = true
                val saver = ProjectSaver(id, store, recovery, failed = { runOnUiThread { Toast.makeText(this@MainActivity, getString(R.string.home_save_project_failed), Toast.LENGTH_LONG).show() } })
                EditorState(id, scene, store, engine, settings, saver).also { editor = it; offerFonts(it) }
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Throwable) {
                // A project that parses but cannot build an editor must fail
                // loudly in a dialog, never take the app down on open.
                Log.e("AMStore", "cannot prepare project $id", e)
                DebugLog.write("project", "preparing $id failed: $e")
                openFailed = id
                null
            }
        }
    }

    private fun collectMedia(id: String) {
        if (opening) return
        opening = true
        openJob = lifecycleScope.launch {
            val result = try { withContext(Dispatchers.IO) {
                runCatching {
                    store.load(id)?.let { scene ->
                        MediaKeeper(store, { uri -> contentResolver.openInputStream(Uri.parse(uri)) }).collect(id, MediaRelink.relink(this@MainActivity, scene)).also {
                            if (it.copied > 0) {
                                store.text(id)?.let { old -> store.versions.snapshot(id, old) }
                                store.save(id, it.scene)
                            }
                        }
                    }
                }.onFailure { Log.e("AMStore", "cannot collect the media of $id", it) }.getOrNull()
            } } finally { opening = false }
            projectsChanged++
            val message = when {
                result == null -> getString(R.string.home_collect_unreadable_project)
                result.copied == 0 && result.unreadable == 0 && !result.noSpace -> getString(R.string.home_collect_already_kept)
                else -> listOfNotNull(
                    result.copied.takeIf { it > 0 }?.let { resources.getQuantityString(R.plurals.home_collect_copied, it, it.toString()) },
                    result.unreadable.takeIf { it > 0 }?.let { resources.getQuantityString(R.plurals.home_collect_could_not_read, it, it.toString()) },
                    getString(R.string.home_collect_storage_full).takeIf { result.noSpace },
                ).joinToString(" ")
            }
            Toast.makeText(this@MainActivity, message, Toast.LENGTH_LONG).show()
        }
    }

    private fun seenCrash(hush: Boolean) {
        crashed?.let { CrashLogs.markShown(applicationContext, it.time) }
        crashed = null
        if (hush) Updates.hush()
    }

    private fun answerRecovery(offer: RecoveryOffer, restore: Boolean) {
        recovered = null
        lifecycleScope.launch {
            val done = withContext(DiskThread.dispatcher) {
                runCatching { if (restore) recovery.restore(store, offer) else recovery.discard(store, offer) }
                    .onFailure { Log.e("AMStore", "cannot answer the recovery of ${offer.id}", it) }.isSuccess
            }
            projectsChanged++
            when {
                !done -> Toast.makeText(this@MainActivity, getString(R.string.home_restore_edits_failed), Toast.LENGTH_LONG).show()
                restore -> open(offer.id)
                else -> recovered = withContext(DiskThread.dispatcher) { runCatching { recovery.pending(store) }.getOrNull() }
            }
        }
    }

    private fun deleteDamaged(id: String) {
        historyFor = null
        lifecycleScope.launch {
            withContext(Dispatchers.IO) { store.delete(id, getExternalFilesDir(null)?.resolve("ai")) }
            projectsChanged++
        }
    }

    private fun restoreVersion(id: String, version: ProjectVersions.Version) {
        val state = editor?.takeIf { it.projectId == id }
        state?.let { it.playing = false; it.endGesture(); it.historyOpen = false }
        opening = true
        historyFor = null
        openJob = lifecycleScope.launch {
            val failure = try {
                if (state != null) withContext(Dispatchers.IO) { runCatching { state.saver.flush().get() } }
                withContext(DiskThread.dispatcher) {
                    runCatching { store.restore(id, version) }.onFailure { Log.e("AMStore", "cannot restore a version of $id", it) }.exceptionOrNull()
                }
            } finally { opening = false }
            projectsChanged++
            when {
                failure != null -> Toast.makeText(this@MainActivity, getString(if (failure is ProjectStore.DamagedVersion) R.string.home_restore_version_damaged else R.string.home_restore_version_failed), Toast.LENGTH_LONG).show()
                state != null && editor === state -> openNow(id)
                else -> Toast.makeText(this@MainActivity, getString(R.string.home_version_restored), Toast.LENGTH_SHORT).show()
            }
        }
    }

    private fun closeEditor() {
        val closing = editor ?: return
        if (closingEditor) return
        closingEditor = true
        closing.playing = false
        app.absentmotion.editor.PreviewCache.remove()
        closing.endGesture()
        closing.leaveGroups()
        val scene = closing.scene
        val timeMs = closing.timeMs
        val projectId = closing.projectId
        lifecycleScope.launch {
            withContext(Dispatchers.IO) { runCatching { closing.saver.flush().get() } }
            if (closing.saver.failing && !closeAnyway) {
                closingEditor = false
                saveFailed = true
                return@launch
            }
            closeAnyway = false
            engine.audio?.release()
            MultiSelect.clear()
            // Close the editor before serialising. Saving is already durable
            // through the debounced saver, so the home screen appears at once
            // while the final XML snapshot and thumbnail finish in the background.
            if (editor === closing) editor = null
            closingEditor = false
            openingDetail = null
            projectsChanged++
            val xml = withContext(Dispatchers.Default) { scene.toXml() }
            closing.saver.snapshot(xml)
            withContext(Dispatchers.IO) { runCatching { saveThumbnail(scene, timeMs, projectId, xml) } }
            projectsChanged++
        }
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        app.absentmotion.i18n.AppText.install(this)
        val language = app.absentmotion.i18n.currentLanguage(this).tag
        if (effectLanguage.isNotEmpty() && language != effectLanguage) engine.relabelEffects(this)
        effectLanguage = language
        followScreenSize(newConfig)
    }

    private fun followScreenSize(config: Configuration) {
        val wanted = if (isInMultiWindowMode || isTablet(config.smallestScreenWidthDp)) ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED else ActivityInfo.SCREEN_ORIENTATION_PORTRAIT
        if (requestedOrientation != wanted) requestedOrientation = wanted
    }

    @Suppress("OVERRIDE_DEPRECATION", "DEPRECATION")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        app.absentmotion.ui.tutorial.Tutorial.pickerClosed(resultCode == RESULT_OK)
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        if (intent.action == app.absentmotion.ui.home.UpdateService.OpenUpdate) app.absentmotion.ui.home.Updater.atLaunch(applicationContext, open = true)
        else importShared()
        TestHooks.newIntent(this, intent)
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        editor?.let { state ->
            outState.putString(OPEN_PROJECT, state.projectId)
            outState.putInt(OPEN_FRAME, state.frame)
            state.selectedId?.let { outState.putLong(OPEN_LAYER, it) }
        }
    }

    override fun onPause() {
        super.onPause()
        distrustVideoThumbnails()
        editor?.saver?.flush()
        app.absentmotion.export.ExportRun.resumeService(this)
    }

    override fun onStop() {
        super.onStop()
        editor?.let { it.playing = false; engine.audio?.stop() }
    }

    override fun onDestroy() {
        super.onDestroy()
        if (app.absentmotion.editor.ElementNav.open === elementNav) app.absentmotion.editor.ElementNav.open = null
        elementNav = null
        MediaPicks.release(this)
        app.absentmotion.platform.LinkedMediaTrees.release(this)
        crashSaver?.current = { null }
        if (app.absentmotion.ui.home.Updater.calm == ::updateCalm) app.absentmotion.ui.home.Updater.calm = { false }
        app.absentmotion.export.ExportEngine.release(engine)
    }

    private fun watchMemory() {
        if (android.os.Build.VERSION.SDK_INT < 34) return
        val manager = getSystemService(android.app.ActivityManager::class.java) ?: return
        val info = android.app.ActivityManager.MemoryInfo()
        memoryLow = { manager.getMemoryInfo(info); info.lowMemory }
        lifecycleScope.launch {
            var low = false
            var trimmed = -MEMORY_REST_MS
            repeatOnLifecycle(androidx.lifecycle.Lifecycle.State.RESUMED) {
                while (true) {
                    val now = memoryLow()
                    if (now && !low && SystemClock.elapsedRealtime() - trimmed >= MEMORY_REST_MS) {
                        trimmed = SystemClock.elapsedRealtime()
                        Log.i("AMStart", "the phone is low on memory")
                        freeMemory(TRIM_RUNNING_LOW)
                    }
                    low = now
                    kotlinx.coroutines.delay(MEMORY_CHECK_MS)
                }
            }
        }
    }

    override fun onTrimMemory(level: Int) {
        super.onTrimMemory(level)
        freeMemory(level)
    }

    override fun onLowMemory() {
        super.onLowMemory()
        freeMemory(15)
    }

    private fun freeMemory(level: Int) {
        app.absentmotion.editor.PreviewCache.trim(level)
        if (level < TRIM_RUNNING_LOW) {
            // Thumbnails are quick to rebuild and are the largest disposable
            // bitmaps outside the preview cache. Drop them as soon as the
            // editor leaves the foreground.
            if (level >= android.content.ComponentCallbacks2.TRIM_MEMORY_UI_HIDDEN) {
                dropThumbnails()
                dropVideoThumbnails()
            }
            return
        }
        dropThumbnails()
        dropVideoThumbnails()
        dropShapeIcons()
        engine.trimMemory()
    }

    override fun onResume() {
        super.onResume()
        if (::settings.isInitialized) lifecycleScope.launch { app.absentmotion.ui.home.Updates.check(applicationContext, settings, manual = false) }
        app.absentmotion.ui.home.Updater.resumed(this)
        androidx.core.app.NotificationManagerCompat.from(this).cancel(app.absentmotion.ui.home.UPDATED_NOTIFICATION_ID)
        engine.refreshMedia()
        lifecycleScope.launch { recheckVideoThumbnails(applicationContext) }
    }

    private companion object {
        const val OPEN_PROJECT = "openProject"
        const val OPEN_FRAME = "openFrame"
        const val OPEN_LAYER = "openLayer"
        const val UI_FONT_LIMIT = 2f
        const val EDITOR_FONT_LIMIT = 1.3f
        const val TRIM_RUNNING_LOW = 10
        const val MEMORY_CHECK_MS = 5_000L
        const val MEMORY_REST_MS = 60_000L
    }
}
