package app.absentmotion.ui.editor

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.displayCutoutPadding
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.systemBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.itemsIndexed
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.absentmotion.R
import app.absentmotion.editor.EditorPanel
import app.absentmotion.editor.EditorState
import app.absentmotion.editor.PointMode
import app.absentmotion.editor.addShape
import app.absentmotion.editor.addText
import app.absentmotion.model.ShapeCatalog
import app.absentmotion.ui.theme.Am
import app.absentmotion.ui.theme.Presence
import app.absentmotion.ui.theme.enterFade
import app.absentmotion.ui.theme.presence
import app.absentmotion.ui.tutorial.tutorialGuard
import app.absentmotion.ui.tutorial.tutorialTarget

/**
 * Landscape phone layout following the resolve Edit-page arrangement,
 * resized to Android and Schnitt's theme: media bin left, viewer +
 * transport + timeline/deck center, page tabs along the bottom. Every
 * control is wired to the same editor state as portrait.
 *
 * The layer inspector is NOT a layout column: selecting a layer floats it
 * as a card over the preview's right edge (close button = deselect), so
 * the preview and timeline keep their size instead of being squeezed or
 * made to look broken by the panel appearing/disappearing. Only decks
 * the user explicitly docked right (Color/Audio, `deckDockRight`) keep a
 * real right-hand column. Both side columns (and the inspector card) are
 * drag-resizable, persisted like the timeline height.
 *
 * Compact phones (<500dp tall) use the CapCut-PC arrangement instead:
 * media/preview share the top row and the timeline runs full-width
 * underneath them, so the preview keeps a reserved minimum height at
 * phone-landscape heights (~320-430dp) instead of being squeezed between
 * the timeline and the tab bar.
 */
@Composable
internal fun LandscapeEditorBody(state: EditorState, onExit: () -> Unit, addLibrary: AddLibrary) {
    BoxWithConstraints(
        Modifier.fillMaxSize().background(Am.TopBar).systemBarsPadding().displayCutoutPadding().imePadding(),
    ) {
        val screenW = maxWidth
        val screenH = maxHeight
        val deckSwitchOn = state.settings.timelineDeckSwitch
        val deck = if (deckSwitchOn) state.timelineDeck else 0
        // Compact landscape (phones held sideways, ~320-430dp tall): every
        // fixed strip shrinks and the side columns narrow so the preview
        // always keeps a usable height and width instead of being squeezed
        // to nothing between the timeline and the tab bar.
        val compact = screenH < 500.dp
        // Side-column widths, persisted across sessions in the same
        // "settings" prefs store and apply() pattern as timelineHeightDp
        // (AppSettings); 0 means automatic (the fixed widths below).
        // Kept here so resizable-column plumbing stays inside the
        // landscape editor instead of growing AppSettings.
        val context = LocalContext.current
        val prefs = remember { context.getSharedPreferences("settings", android.content.Context.MODE_PRIVATE) }
        var binWidthStored by remember { mutableIntStateOf(prefs.getInt("landscapeBinWidthDp", 0)) }
        var rightWidthStored by remember { mutableIntStateOf(prefs.getInt("landscapeRightWidthDp", 0)) }
        val onBinResize: (Dp) -> Unit = { v ->
            val dp = kotlin.math.round(v.value).toInt()
            binWidthStored = dp
            prefs.edit().putInt("landscapeBinWidthDp", dp).apply()
        }
        val onBinReset: () -> Unit = {
            binWidthStored = 0
            prefs.edit().putInt("landscapeBinWidthDp", 0).apply()
        }
        val onRightResize: (Dp) -> Unit = { v ->
            val dp = kotlin.math.round(v.value).toInt()
            rightWidthStored = dp
            prefs.edit().putInt("landscapeRightWidthDp", dp).apply()
        }
        val onRightReset: () -> Unit = {
            rightWidthStored = 0
            prefs.edit().putInt("landscapeRightWidthDp", 0).apply()
        }
        val binMaxW = minOf(340.dp, (screenW * 0.45f).coerceAtLeast(140.dp))
        val binW = (binWidthStored.takeIf { it > 0 }?.dp ?: if (compact) 168.dp else 204.dp)
            .coerceIn(140.dp, 340.dp).coerceAtMost(binMaxW)
        val autoRightW = if (compact) 288.dp else if (deck == 0) 348.dp else if (state.settings.deckDockRight && deck != 0) 348.dp else 304.dp
        val rightMaxW = minOf(440.dp, (screenW * 0.62f).coerceAtLeast(240.dp))
        val rightW = (rightWidthStored.takeIf { it > 0 }?.dp ?: autoRightW)
            .coerceIn(240.dp, 440.dp).coerceAtMost(rightMaxW)
        val topBarH = if (compact) 38.dp else 42.dp
        val playBarH = if (compact) 38.dp else 46.dp
        val tabBarH = if (compact) 36.dp else 44.dp
        val handleH = 16.dp
        val showBin = deck == 0 && screenW >= if (compact) 800.dp else 760.dp
        // Only decks get a layout column on the right now (Color/Audio
        // scopes/mixer, docked or not). The layer inspector (deck 0) is an
        // overlay card — see inspectorOverlay below — so selecting a layer
        // never shrinks the preview or narrows the timeline.
        val showRight = screenW >= (if (compact) 640.dp else 700.dp) && deck != 0
        // Changeable deck layout: docked decks live full-height in the right
        // panel (bottom stays the timeline); undocked decks keep the old
        // bottom-strip + scopes/mixer right panel.
        val rightDocked = deck != 0 && showRight && state.settings.deckDockRight
        val inspectorOverlay = deck == 0 && state.selectedId != null && !state.addOpen
        // Reserve the preview first: fixed chrome + a minimum preview strip
        // come off the height before the timeline gets its share. The 16dp
        // resize handle is counted too — leaving it out used to shrink the
        // preview by exactly that strip on every compact phone.
        val timelineH: Dp = if (compact) {
            val previewMin = 132.dp
            val timelineMin = 92.dp
            val avail = screenH - topBarH - handleH - if (deckSwitchOn) tabBarH else 0.dp
            val maxTimeline = avail - playBarH - previewMin
            val wanted = (state.settings.timelineHeightDp.takeIf { it >= 180 }?.dp ?: 220.dp) * 0.6f
            if (maxTimeline >= timelineMin) {
                wanted.coerceIn(timelineMin, maxTimeline)
            } else {
                // Below ~340dp tall both minimums cannot hold; split what is
                // left proportionally so neither preview nor timeline vanishes.
                (avail * 0.40f).coerceIn(64.dp, (avail - playBarH - 80.dp).coerceAtLeast(64.dp))
            }
        } else {
            val fixedH = topBarH + playBarH + if (deckSwitchOn) tabBarH else 0.dp
            val timelineBudget = (screenH - fixedH - 160.dp).coerceAtLeast(96.dp)
            (state.settings.timelineHeightDp.takeIf { it >= 180 }?.dp ?: 220.dp)
                .coerceIn(140.dp, minOf(timelineBudget, (screenH * 0.55f).coerceAtLeast(140.dp)))
        }
        val textEdit = state.panel == EditorPanel.EditText &&
            state.selectedId?.let { state.scene.layer(it) }?.kind == "text"
        val textUi = remember { TextEditUi() }
        if (compact) {
            // CapCut-PC style: media column left, preview center, timeline
            // bottom full-width. The media/deck columns are only as tall
            // as the preview row and scroll internally; the inspector
            // floats over the preview (below), and the timeline gets the
            // full width.
            Column(Modifier.fillMaxSize()) {
                EditorTopBar(
                    state, onExit,
                    Modifier.fillMaxWidth().height(topBarH).enterFade().tutorialGuard(any = true),
                )
                Row(Modifier.fillMaxWidth().weight(1f)) {
                    if (showBin) {
                        LandscapeBin(state, addLibrary, binW)
                        ColumnResizeHandle(
                            current = binW, min = 140.dp, max = binMaxW, growRight = true,
                            description = "Resize media pool", onResize = onBinResize, onReset = onBinReset,
                        )
                    }
                    Column(Modifier.weight(1f).fillMaxHeight()) {
                        LandscapePreviewPane(state, Modifier.weight(1f).fillMaxWidth())
                        LandscapePlayBar(state, playBarH)
                    }
                    if (showRight && !state.addOpen) {
                        ColumnResizeHandle(
                            current = rightW, min = 240.dp, max = rightMaxW, growRight = false,
                            description = "Resize inspector", onResize = onRightResize, onReset = onRightReset,
                        )
                        Column(Modifier.width(rightW).fillMaxHeight().background(Am.Panel)) {
                            LandscapeRightPane(state, addLibrary, textEdit, textUi, deck, rightDocked)
                        }
                    }
                }
                TimelineResizeHandle(state, timelineH, (screenH * 0.62f).coerceAtLeast(320.dp))
                Box(Modifier.fillMaxWidth().height(timelineH).background(Am.TimelineBg).tutorialTarget("timeline")) {
                    TimelineDeckContent(state, Modifier.fillMaxSize(), showBar = false, rightDocked = rightDocked) {
                        // The inspector overlay stops above the timeline
                        // (bottom inset = timeline + handle + tab bar), so
                        // no portrait panel covers the timeline: selection
                        // must never truncate/hide lane rows (see Timeline).
                        CompositionLocalProvider(LocalTimelineUncovered provides true) {
                            Timeline(state, Modifier.fillMaxSize())
                        }
                    }
                }
                if (deckSwitchOn) PageTabBar(state, tabBarH)
            }
            // The add panel is taller than the compact preview row, so it
            // floats over the preview instead of being clipped inside the
            // short preview row.
            if (state.addOpen) {
                Box(
                    Modifier.align(Alignment.BottomEnd)
                        .padding(end = 8.dp, bottom = (if (deckSwitchOn) tabBarH else 0.dp) + timelineH + handleH + 8.dp)
                        .width(minOf(440.dp, screenW * 0.62f)).height(AddPopupHeight),
                ) {
                    AddPopup(state, Modifier.fillMaxSize(), addLibrary)
                }
            }
        } else {
            Column(Modifier.fillMaxSize()) {
                EditorTopBar(
                    state, onExit,
                    Modifier.fillMaxWidth().height(topBarH).enterFade().tutorialGuard(any = true),
                )
                Row(Modifier.fillMaxWidth().weight(1f)) {
                    if (showBin) {
                        LandscapeBin(state, addLibrary, binW)
                        ColumnResizeHandle(
                            current = binW, min = 140.dp, max = binMaxW, growRight = true,
                            description = "Resize media pool", onResize = onBinResize, onReset = onBinReset,
                        )
                    }
                    Column(Modifier.weight(1f).fillMaxHeight()) {
                        LandscapePreviewPane(state, Modifier.weight(1f).fillMaxWidth())
                        LandscapePlayBar(state, playBarH)
                        TimelineResizeHandle(state, timelineH, (screenH * 0.62f).coerceAtLeast(320.dp))
                        Box(Modifier.fillMaxWidth().height(timelineH).background(Am.TimelineBg).tutorialTarget("timeline")) {
                            TimelineDeckContent(state, Modifier.fillMaxSize(), showBar = false, rightDocked = rightDocked) {
                                CompositionLocalProvider(LocalTimelineUncovered provides true) {
                                    Timeline(state, Modifier.fillMaxSize())
                                }
                            }
                        }
                    }
                    if (showRight) {
                        ColumnResizeHandle(
                            current = rightW, min = 240.dp, max = rightMaxW, growRight = false,
                            description = "Resize inspector", onResize = onRightResize, onReset = onRightReset,
                        )
                        Column(Modifier.width(rightW).fillMaxHeight().background(Am.Panel)) {
                            LandscapeRightPane(state, addLibrary, textEdit, textUi, deck, rightDocked)
                        }
                    }
                }
                if (deckSwitchOn) PageTabBar(state, tabBarH)
            }
            // Same floating add panel as compact: the inspector card is gone
            // from the row, so AddPopup must not live in a layout column.
            if (state.addOpen) {
                Box(
                    Modifier.align(Alignment.BottomEnd)
                        .padding(end = 8.dp, bottom = (if (deckSwitchOn) tabBarH else 0.dp) + timelineH + handleH + 8.dp)
                        .width(minOf(440.dp, screenW * 0.62f)).height(AddPopupHeight),
                ) {
                    AddPopup(state, Modifier.fillMaxSize(), addLibrary)
                }
            }
        }
        // Layer inspector as a floating card over the preview's right edge
        // (all landscape widths, compact and non-compact): it never takes
        // layout width, so selecting a layer cannot shrink the preview or
        // narrow/shift the timeline. Its bottom inset stops above the
        // timeline strip (timeline + its resize handle + tab bar), and the
        // rest of the canvas stays tappable for selecting/dragging layers.
        // Dismiss via the close button (deselects), tapping the selected
        // timeline row again, or selecting another layer (card follows).
        // Docked Color/Audio decks are unaffected — they keep the real
        // right column above (deck != 0, so this never shows then).
        if (inspectorOverlay) {
            Box(
                Modifier.align(Alignment.CenterEnd)
                    .padding(
                        top = topBarH + 8.dp, end = 8.dp,
                        bottom = (if (deckSwitchOn) tabBarH else 0.dp) + timelineH + handleH + 8.dp,
                    )
                    .width(rightW).fillMaxHeight()
                    .clip(RoundedCornerShape(12.dp)).background(Am.Panel)
                    .pointerInput(Unit) {}.tutorialTarget("side_panel"),
            ) {
                Row(Modifier.fillMaxSize()) {
                    ColumnResizeHandle(
                        current = rightW, min = 240.dp, max = rightMaxW, growRight = false,
                        description = "Resize inspector", onResize = onRightResize, onReset = onRightReset,
                    )
                    Column(Modifier.weight(1f).fillMaxHeight()) {
                        Row(
                            Modifier.fillMaxWidth().height(32.dp).padding(start = 10.dp, end = 4.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text("Inspector", color = Am.HomeInk, fontSize = 13.sp, fontWeight = FontWeight.Bold)
                            Spacer(Modifier.weight(1f))
                            Box(
                                Modifier.size(28.dp).clip(RoundedCornerShape(8.dp)).background(Am.Card)
                                    .clickable { state.selectedId = null },
                                Alignment.Center,
                            ) {
                                Icon(ChromeIcons.CloseThick, stringResource(R.string.action_close), Modifier.size(15.dp), tint = Am.HomeInk)
                            }
                        }
                        Box(Modifier.weight(1f).fillMaxWidth()) {
                            LandscapeInspector(state, addLibrary, textEdit, textUi)
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun LandscapeBin(state: EditorState, addLibrary: AddLibrary, width: Dp) {
    // 0 Media, 1 Shapes, 2 Audio. Text is a direct quick-add tile (like the
    // phone FAB QuickBar), not a page. Each page is a lazy grid that scrolls
    // inside this fixed-width column, so the bin never squeezes the preview:
    // width stays `width` and the page only takes the column's own height.
    var tab by remember { mutableIntStateOf(0) }
    Column(Modifier.width(width).fillMaxHeight().background(Am.Panel)) {
        Row(
            Modifier.fillMaxWidth().height(38.dp).padding(horizontal = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Icon(IconMediaGrid, null, Modifier.size(18.dp), tint = Am.Accent)
            Spacer(Modifier.width(6.dp))
            Text("Media Pool", color = Am.HomeInk, fontSize = 13.sp, fontWeight = FontWeight.Bold)
        }
        Row(
            Modifier.fillMaxWidth().height(46.dp).padding(horizontal = 4.dp),
            horizontalArrangement = Arrangement.spacedBy(4.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            LandscapeBinTab(IconMediaGrid, stringResource(R.string.add_tab_media), tab == 0, Modifier.weight(1f).fillMaxHeight()) { tab = 0 }
            LandscapeBinTab(IconShapes, stringResource(R.string.add_tab_shape), tab == 1, Modifier.weight(1f).fillMaxHeight()) { tab = 1 }
            LandscapeBinTab(IconMusicNote, stringResource(R.string.add_tab_audio), tab == 2, Modifier.weight(1f).fillMaxHeight()) { tab = 2 }
            LandscapeBinTab(IconTextTitle, stringResource(R.string.add_quick_text), false, Modifier.weight(1f).fillMaxHeight()) { state.addText() }
        }
        Box(Modifier.weight(1f).fillMaxWidth()) {
            when (tab) {
                1 -> LandscapeShapes(state, Modifier.fillMaxSize())
                // Side-library mode lays both tabs out as vertical grids in
                // the narrow column (the phone popup uses horizontal grids).
                2 -> CompositionLocalProvider(LocalSideLibrary provides true) {
                    AudioTab(state, Modifier.fillMaxSize(), addLibrary)
                }
                else -> CompositionLocalProvider(LocalSideLibrary provides true) {
                    MediaTab(state, Modifier.fillMaxSize(), addLibrary)
                }
            }
        }
    }
}

@Composable
private fun LandscapeBinTab(icon: ImageVector, label: String, active: Boolean, modifier: Modifier, onClick: () -> Unit) {
    val tint = if (active) Am.Accent else Am.HomeMid
    Column(
        modifier.clip(RoundedCornerShape(8.dp))
            .background(if (active) Am.Accent.copy(alpha = 0.16f) else Am.Card)
            .clickable(onClick = onClick)
            .padding(horizontal = 2.dp, vertical = 4.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center,
    ) {
        Icon(icon, null, Modifier.size(18.dp), tint = tint)
        Spacer(Modifier.height(2.dp))
        Text(
            label, color = tint, fontSize = 9.sp, lineHeight = 11.sp, fontWeight = FontWeight.Bold,
            maxLines = 1, overflow = TextOverflow.Ellipsis, textAlign = TextAlign.Center,
            modifier = Modifier.fillMaxWidth(),
        )
    }
}

/** Shapes quick-add grid: same add action as the phone FAB shape pages (`state.addShape(def)`). */
@Composable
private fun LandscapeShapes(state: EditorState, modifier: Modifier = Modifier) {
    LazyVerticalGrid(
        GridCells.Adaptive(72.dp), modifier,
        contentPadding = PaddingValues(8.dp),
        horizontalArrangement = Arrangement.spacedBy(6.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        itemsIndexed(ShapeCatalog.all) { _, def ->
            Column(
                Modifier.clip(RoundedCornerShape(8.dp)).background(Am.Card)
                    .clickable { state.addShape(def) }
                    .padding(6.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                ShapeThumbnail(def, state.engine, Modifier.size(40.dp))
                Spacer(Modifier.height(4.dp))
                Text(
                    stringResource(def.title), color = Am.HomeInk, fontSize = 10.sp, lineHeight = 12.sp,
                    maxLines = 2, overflow = TextOverflow.Ellipsis, textAlign = TextAlign.Center,
                    modifier = Modifier.fillMaxWidth().height(24.dp),
                )
            }
        }
    }
}

@Composable
private fun LandscapePreviewPane(state: EditorState, modifier: Modifier = Modifier) {
    Box(modifier.tutorialTarget("preview")) {
        Preview(state, Modifier.fillMaxSize())
        (state.drawing as? PointMode)?.let { PointOverlay(state, it, Modifier.fillMaxSize()) }
        if (state.sculptOpen && state.sculptSession != null) {
            app.absentmotion.ui.editor.panels.MotionSculptOverlay(state, Modifier.fillMaxSize())
        }
        Presence(state.previewPanelOpen) {
            PreviewModePanel(
                state,
                Modifier.align(Alignment.CenterEnd).presence(slideX = 0.4f).tutorialGuard(any = true),
            )
        }
        AnimateButton(state, Modifier.align(Alignment.BottomEnd))
        if (state.settings.transitionInPreview) {
            TransitionButton(state, Modifier.align(Alignment.BottomStart).padding(12.dp).tutorialTarget("transition"))
        }
        HistoryNotes(state, Modifier.align(Alignment.BottomCenter))
    }
}

@Composable
private fun LandscapePlayBar(state: EditorState, height: Dp) {
    Box(Modifier.fillMaxWidth().height(height).background(Am.TimelineBg).tutorialTarget("playbar")) {
        PlayBar(state, Modifier.fillMaxSize().tutorialGuard(any = true))
        LevelMeter(state, Modifier.align(Alignment.BottomStart).fillMaxWidth().height(2.1.dp))
    }
}

@Composable
private fun LandscapeRightPane(
    state: EditorState,
    addLibrary: AddLibrary,
    textEdit: Boolean,
    textUi: TextEditUi,
    deck: Int,
    rightDocked: Boolean,
) {
    when (deck) {
        1 -> if (rightDocked) {
            ColorDeck(state, Modifier.fillMaxSize(), dockedRight = true)
        } else {
            LandscapeRightHeader(IconScopes, "Scopes", IconDockRight) { state.settings.deckDockRight = true }
            val layer = state.selectedLayer
            if (layer != null) {
                ScopesPanel(state, layer)
            } else {
                Text(
                    stringResource(R.string.deck_select_layer),
                    color = Am.HomeMid, fontSize = 13.sp,
                    modifier = Modifier.padding(12.dp),
                )
            }
        }
        2 -> if (rightDocked) {
            AudioDeck(state, Modifier.fillMaxSize(), dockedRight = true)
        } else {
            LandscapeRightHeader(IconMixer, "Mixer", IconDockRight) { state.settings.deckDockRight = true }
            MixerStrips(state)
        }
        else -> LandscapeInspector(state, addLibrary, textEdit, textUi)
    }
}

@Composable
private fun LandscapeRightHeader(
    icon: ImageVector,
    title: String,
    actionIcon: ImageVector? = null,
    onAction: (() -> Unit)? = null,
) {
    Row(
        Modifier.fillMaxWidth().height(38.dp).padding(horizontal = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(icon, null, Modifier.size(18.dp), tint = Am.Accent)
        Spacer(Modifier.width(6.dp))
        Text(title, color = Am.HomeInk, fontSize = 13.sp, fontWeight = FontWeight.Bold)
        Spacer(Modifier.weight(1f))
        if (actionIcon != null && onAction != null) {
            Box(
                Modifier.size(32.dp).clip(RoundedCornerShape(8.dp)).background(Am.Card)
                    .clickable { onAction() },
                Alignment.Center,
            ) {
                Icon(actionIcon, "Dock deck right", Modifier.size(17.dp), tint = Am.HomeInk)
            }
        }
    }
}

@Composable
private fun LandscapeInspector(state: EditorState, addLibrary: AddLibrary, textEdit: Boolean, textUi: TextEditUi) {
    BoxWithConstraints(Modifier.fillMaxSize()) {
        CompositionLocalProvider(LocalSideHeight provides maxHeight) {
            if (textEdit) {
                TextEditor(state, textUi, embedded = true)
            } else {
                LowerPanels(state, addLibrary, top = true)
            }
        }
    }
}

@Composable
private fun PageTabBar(state: EditorState, barHeight: Dp = 44.dp) {
    val tabs = listOf(
        Triple(0, IconLayers, R.string.deck_layers),
        Triple(1, IconColorDrop, R.string.deck_color),
        Triple(2, IconAudioWave, R.string.deck_audio),
    )
    Box(Modifier.fillMaxWidth().height(barHeight).background(Am.TimelineBg), Alignment.Center) {
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            tabs.forEach { (index, icon, label) ->
                val on = state.timelineDeck == index
                Row(
                    Modifier.clip(RoundedCornerShape(50))
                        .background(if (on) Am.Accent else Am.Card)
                        .clickable { state.timelineDeck = index }
                        .padding(horizontal = 14.dp, vertical = if (barHeight < 44.dp) 4.dp else 7.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Icon(icon, null, Modifier.size(if (barHeight < 44.dp) 15.dp else 17.dp), tint = if (on) Am.OnAccent else Am.HomeInk)
                    Spacer(Modifier.width(6.dp))
                    Text(
                        stringResource(label),
                        color = if (on) Am.OnAccent else Am.HomeInk,
                        fontSize = 12.sp, fontWeight = FontWeight.SemiBold,
                    )
                }
            }
        }
    }
}
