/*
 * Vendored from Kyant0/backdrop v2.0.0 (io.github.kyant0:backdrop)
 * https://github.com/Kyant0/backdrop — Copyright 2025 Kyant0, Apache License 2.0
 *
 * Vendored so the library ships as source with this app (binary AARs compiled
 * against older Compose broke at runtime) and to add a backdrop resolution
 * scale for cheaper effect rendering. KMP expect/actual declarations were
 * merged into this single Android source set. Package renamed accordingly.
 */
package com.music.bitchord.ui.components.backdrop.backdrops

import androidx.compose.runtime.Composable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.ClipOp
import androidx.compose.ui.graphics.drawscope.ContentDrawScope
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.graphics.layer.drawLayer
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.node.DrawModifierNode
import androidx.compose.ui.node.GlobalPositionAwareModifierNode
import androidx.compose.ui.node.ModifierNodeElement
import androidx.compose.ui.node.invalidateDraw
import androidx.compose.ui.platform.InspectorInfo
import com.music.bitchord.ui.components.backdrop.internal.recordLayer

/**
 * Pauses backdrop recording while the page is moving too fast for the glass
 * sampling it to be worth a full-page record every frame — the player sheet
 * up or travelling, a tab switch, a fling. Drive it from the host:
 *
 * ```
 * val gate = rememberBackdropRecordingGate()
 * LaunchedEffect(playerUp, tabSwitching, flinging) {
 *     gate.paused = playerUp || tabSwitching || flinging
 * }
 * Modifier.layerBackdrop(appBackdrop, gate)
 * ```
 *
 * While paused the content still draws to the screen fresh every frame; only
 * the recording is skipped, so glass surfaces
 * sample the last recorded layer until recording resumes. The first frame and
 * any size change always record, so the sampled layer is never empty or the
 * wrong size.
 */
@Stable
class BackdropRecordingGate {
    var paused by mutableStateOf(false)

    /**
     * Strip recording: glass consumers are only the top bar and the
     * floating bottom bars, so only those strips are rasterized into
     * the sampled layer (middle stays transparent, coordinates
     * unchanged). Heights are read in the draw phase. Zero/overlap
     * falls back to a full record. The one mid-screen consumer, the
     * account selector, sets [fullRecordOnce] while open.
     * New mid-screen liquidGlass consumers must do the same.
     */
    var topStripPx: () -> Int = { 0 }
    var bottomStripPx: () -> Int = { 0 }
    var fullRecordOnce by mutableStateOf(false)
}

/** Strip heights for [heightPx], or null when a full record is needed. */
internal fun backdropStrips(
    heightPx: Int,
    topStripPx: Int,
    bottomStripPx: Int,
): Pair<Int, Int>? {
    if (heightPx <= 0 || topStripPx <= 0 || bottomStripPx <= 0) return null
    if (topStripPx + bottomStripPx >= heightPx) return null
    return topStripPx to bottomStripPx
}

@Composable
fun rememberBackdropRecordingGate(): BackdropRecordingGate =
    remember { BackdropRecordingGate() }

fun Modifier.layerBackdrop(
    backdrop: LayerBackdrop,
    gate: BackdropRecordingGate? = null,
): Modifier =
    this then LayerBackdropElement(backdrop, gate)

private class LayerBackdropElement(
    val backdrop: LayerBackdrop,
    val gate: BackdropRecordingGate?,
) : ModifierNodeElement<LayerBackdropNode>() {

    override fun create(): LayerBackdropNode {
        return LayerBackdropNode(backdrop, gate)
    }

    override fun update(node: LayerBackdropNode) {
        if (node.backdrop != backdrop) {
            node.backdrop.layerCoordinates = null
            node.backdrop = backdrop
            node.recordedSize = Size.Zero
        }
        node.gate = gate
        node.invalidateDraw()
    }

    override fun InspectorInfo.inspectableProperties() {
        name = "layerBackdrop"
        properties["backdrop"] = backdrop
        properties["gate"] = gate
    }

    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is LayerBackdropElement) return false

        if (backdrop != other.backdrop) return false
        if (gate != other.gate) return false

        return true
    }

    override fun hashCode(): Int {
        return 31 * backdrop.hashCode() + (gate?.hashCode() ?: 0)
    }
}

private class LayerBackdropNode(
    var backdrop: LayerBackdrop,
    var gate: BackdropRecordingGate?,
) : DrawModifierNode, GlobalPositionAwareModifierNode, Modifier.Node() {

    /** Size of the last recorded layer; zero until the first record. */
    var recordedSize: Size = Size.Zero
    private var fullRecordedSize: Size = Size.Zero

    override fun ContentDrawScope.draw() {
        // Vendored change: record once and composite, rather than upstream's
        // draw-then-record.
        //
        // Upstream draws the content to the screen and then draws all of it a
        // second time into the layer, which puts the entire app through the draw
        // pass twice on every frame the glass is switched on — and this node
        // wraps the whole page, so "the entire app" is what that is. Recording
        // first and then blitting the finished layer to the screen produces the
        // same pixels off one pass.
        //
        // The layer is the node's own size, so this does clip anything a child
        // paints outside its bounds. Nothing here does — the pages are lists
        // inside a full-screen container — but a child that grew a shadow past
        // the edge would lose it, which upstream would not.
        // A degenerate size would record an empty layer, and unlike upstream there
        // is no direct draw left to fall back on — the page would simply vanish.
        if (size.width < 1f || size.height < 1f) {
            drawContent()
            return
        }
        // Gated (see BackdropRecordingGate): draw the same pixels straight to
        // the screen — onDraw is the ambient floor plus the content — and skip
        // recording the whole page into the layer. Glass surfaces keep sampling
        // the last recorded layer, a frame or a fling behind, which the blur
        // hides; the page itself never freezes. Reading `paused` here, in the
        // draw phase, is what re-runs this when the host flips the gate. A
        // never-recorded or resized layer records anyway, gated or not.
        if (gate?.fullRecordOnce == true) {
            if (fullRecordedSize == size && recordedSize == size) {
                backdrop.onDraw(this@draw)
                return
            }
            recordLayer(this@LayerBackdropNode, backdrop.graphicsLayer) {
                backdrop.onDraw(this@draw)
            }
            recordedSize = size
            fullRecordedSize = size
            drawLayer(backdrop.graphicsLayer)
            return
        }
        fullRecordedSize = Size.Zero
        if (gate?.paused == true && recordedSize == size) {
            backdrop.onDraw(this@draw)
            return
        }
        val strips = gate?.let {
            backdropStrips(
                heightPx = size.height.toInt(),
                topStripPx = it.topStripPx(),
                bottomStripPx = it.bottomStripPx(),
            )
        }
        if (strips == null) {
            recordLayer(this@LayerBackdropNode, backdrop.graphicsLayer) {
                backdrop.onDraw(this@draw)
            }
            recordedSize = size
            drawLayer(backdrop.graphicsLayer)
            return
        }
        // Strip record: page draws direct to screen; only the top and
        // bottom glass strips rasterize into the sampled layer.
        backdrop.onDraw(this@draw)
        val (topStrip, bottomStrip) = strips
        recordLayer(this@LayerBackdropNode, backdrop.graphicsLayer) {
            clipRect(0f, 0f, size.width, size.height) {
                clipRect(
                    0f,
                    topStrip.toFloat(),
                    size.width,
                    size.height - bottomStrip,
                    ClipOp.Difference,
                ) {
                    backdrop.onDraw(this@draw)
                }
            }
        }
        recordedSize = size
    }

    override fun onGloballyPositioned(coordinates: LayoutCoordinates) {
        if (coordinates.isAttached) {
            backdrop.layerCoordinates = coordinates
        }
    }

    override fun onDetach() {
        backdrop.layerCoordinates = null
    }
}
