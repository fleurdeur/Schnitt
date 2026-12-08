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
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.systemBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.absentmotion.R
import app.absentmotion.editor.EditorPanel
import app.absentmotion.editor.EditorState
import app.absentmotion.editor.PointMode
import app.absentmotion.ui.theme.Am
import app.absentmotion.ui.theme.Presence
import app.absentmotion.ui.theme.enterFade
import app.absentmotion.ui.theme.presence
import app.absentmotion.ui.tutorial.tutorialGuard
import app.absentmotion.ui.tutorial.tutorialTarget

/**
 * Landscape phone layout following the resolve Edit-page arrangement,
 * resized to Android and Schnitt's theme: media bin left, viewer +
 * transport + timeline/deck center, inspector right (layer properties in
 * Layers, scopes in Color, mixer strips in Audio), page tabs along the
 * bottom. Every control is wired to the same editor state as portrait.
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
        val showBin = deck == 0 && screenW >= 760.dp
        val showRight = screenW >= 700.dp && (deck != 0 || state.selectedId != null)
        // Changeable deck layout: docked decks live full-height in the right
        // panel (bottom stays the timeline); undocked decks keep the old
        // bottom-strip + scopes/mixer right panel.
        val rightDocked = deck != 0 && showRight && state.settings.deckDockRight
        val timelineH = (state.settings.timelineHeightDp.takeIf { it >= 180 }?.dp ?: 220.dp)
            .coerceIn(140.dp, (screenH * 0.55f).coerceAtLeast(140.dp))
        val textEdit = state.panel == EditorPanel.EditText &&
            state.selectedId?.let { state.scene.layer(it) }?.kind == "text"
        val textUi = remember { TextEditUi() }
        Column(Modifier.fillMaxSize()) {
            EditorTopBar(
                state, onExit,
                Modifier.fillMaxWidth().height(42.dp).enterFade().tutorialGuard(any = true),
            )
            Row(Modifier.fillMaxWidth().weight(1f)) {
                if (showBin) {
                    Column(Modifier.width(204.dp).fillMaxHeight().background(Am.Panel)) {
                        Row(
                            Modifier.fillMaxWidth().height(38.dp).padding(horizontal = 10.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Icon(IconMediaGrid, null, Modifier.size(18.dp), tint = Am.Accent)
                            Spacer(Modifier.width(6.dp))
                            Text("Media Pool", color = Am.HomeInk, fontSize = 13.sp, fontWeight = FontWeight.Bold)
                        }
                        MediaTab(state, Modifier.weight(1f).fillMaxWidth(), addLibrary)
                    }
                    Box(Modifier.width(1.dp).fillMaxHeight().background(Am.HomeLine))
                }
                Column(Modifier.weight(1f).fillMaxHeight()) {
                    Box(Modifier.fillMaxWidth().weight(1f).tutorialTarget("preview")) {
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
                    Box(Modifier.fillMaxWidth().height(46.dp).background(Am.TimelineBg).tutorialTarget("playbar")) {
                        PlayBar(state, Modifier.fillMaxSize().tutorialGuard(any = true))
                        LevelMeter(state, Modifier.align(Alignment.BottomStart).fillMaxWidth().height(2.1.dp))
                    }
                    TimelineResizeHandle(state, timelineH, (screenH * 0.62f).coerceAtLeast(320.dp))
                    Box(Modifier.fillMaxWidth().height(timelineH).background(Am.TimelineBg).tutorialTarget("timeline")) {
                        TimelineDeckContent(state, Modifier.fillMaxSize(), showBar = false, rightDocked = rightDocked) {
                            Timeline(state, Modifier.fillMaxSize())
                        }
                    }
                }
                if (showRight) {
                    Box(Modifier.width(1.dp).fillMaxHeight().background(Am.HomeLine))
                    Column(Modifier.width(if (deck == 0) 348.dp else if (rightDocked) 348.dp else 304.dp).fillMaxHeight().background(Am.Panel)) {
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
                }
            }
            if (deckSwitchOn) PageTabBar(state)
        }
        // Narrow landscape phones: inspector as a card over the preview.
        if (deck == 0 && !showRight && screenW < 700.dp && state.selectedId != null && !state.addOpen) {
            Box(
                Modifier.align(Alignment.CenterEnd)
                    .padding(top = 50.dp, end = 8.dp, bottom = 96.dp)
                    .width(320.dp).fillMaxHeight()
                    .clip(RoundedCornerShape(12.dp)).background(Am.Panel)
                    .pointerInput(Unit) {}.tutorialTarget("side_panel"),
            ) {
                LandscapeInspector(state, addLibrary, textEdit, textUi)
            }
        }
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
private fun PageTabBar(state: EditorState) {
    val tabs = listOf(
        Triple(0, IconLayers, R.string.deck_layers),
        Triple(1, IconColorDrop, R.string.deck_color),
        Triple(2, IconAudioWave, R.string.deck_audio),
    )
    Box(Modifier.fillMaxWidth().height(44.dp).background(Am.TimelineBg), Alignment.Center) {
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            tabs.forEach { (index, icon, label) ->
                val on = state.timelineDeck == index
                Row(
                    Modifier.clip(RoundedCornerShape(50))
                        .background(if (on) Am.Accent else Am.Card)
                        .clickable { state.timelineDeck = index }
                        .padding(horizontal = 14.dp, vertical = 7.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Icon(icon, null, Modifier.size(17.dp), tint = if (on) Am.OnAccent else Am.HomeInk)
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
