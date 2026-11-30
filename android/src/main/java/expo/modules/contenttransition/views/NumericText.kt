package expo.modules.contenttransition.views

import android.view.View
import android.view.ViewTreeObserver
import androidx.compose.foundation.layout.Spacer
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.key
import androidx.compose.runtime.remember
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.drawscope.withTransform
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.takeOrElse
import androidx.compose.ui.layout.IntrinsicMeasurable
import androidx.compose.ui.layout.IntrinsicMeasureScope
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.layout.Measurable
import androidx.compose.ui.layout.MeasurePolicy
import androidx.compose.ui.layout.MeasureResult
import androidx.compose.ui.layout.MeasureScope
import androidx.compose.ui.layout.ParentDataModifier
import androidx.compose.ui.layout.onPlaced
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Density
import expo.modules.contenttransition.animation.TransitionSprings
import expo.modules.contenttransition.enums.NumericTextAlignment
import expo.modules.contenttransition.enums.NumericTextMode
import expo.modules.contenttransition.enums.TransitionDirection
import expo.modules.contenttransition.glyphs.GlyphState
import expo.modules.contenttransition.glyphs.GlyphTransitionEngine
import expo.modules.contenttransition.glyphs.GlyphTypesetter
import expo.modules.contenttransition.records.NumericTextSpec
import expo.modules.contenttransition.records.TransitionShape
import kotlinx.coroutines.flow.collectLatest
import kotlin.math.abs
import kotlin.math.ceil

private const val MAX_FRAME_SECONDS = 1f / 15f

@Composable
internal fun NumericText(
  text: String,
  modifier: Modifier = Modifier,
  style: TextStyle = TextStyle.Default,
  color: Color = Color.Unspecified,
  mode: NumericTextMode = NumericTextMode.Custom,
  alignment: NumericTextAlignment = NumericTextAlignment.Start,
  direction: TransitionDirection = TransitionDirection.Automatic,
  decimalSeparator: Char = '.',
  blurEnabled: Boolean = true,
  shape: TransitionShape = TransitionShape(),
  clipEnabled: Boolean = true,
  animationsEnabled: Boolean = true,
  duration: Float = TransitionSprings.REFERENCE_DURATION,
  bounce: Float = TransitionSprings.DEFAULT_BOUNCE
) {
  val density = LocalDensity.current
  val layoutDirection = LocalLayoutDirection.current
  val measurer = rememberTextMeasurer()

  val typesetter = remember(measurer, style, density, layoutDirection) {
    GlyphTypesetter(measurer, style, density, layoutDirection)
  }

  val engine = remember { GlyphTransitionEngine() }
  val spec = NumericTextSpec(
    text = text,
    mode = mode,
    alignment = alignment,
    direction = direction,
    decimalSeparator = decimalSeparator,
    blurEnabled = blurEnabled,
    shape = shape,
    clipEnabled = clipEnabled,
    animationsEnabled = animationsEnabled,
    duration = duration,
    bounce = bounce
  )

  remember(spec, typesetter) {
    engine.apply(spec, typesetter, density.density)
  }

  LaunchedEffect(engine) {
    snapshotFlow { engine.wakeSignal }.collectLatest {
      var previousFrame = 0L
      while (engine.isRunning) {
        withFrameNanos { now ->
          val deltaTime = if (previousFrame == 0L) {
            0f
          } else {
            (now - previousFrame) / 1_000_000_000f
          }

          previousFrame = now
          if (deltaTime > 0f) {
            engine.tick(deltaTime.coerceAtMost(MAX_FRAME_SECONDS))
          }
        }
      }
    }
  }

  val hostView = LocalView.current
  val shiftTracker = remember(hostView, engine) { LayoutShiftTracker(hostView, engine) }
  DisposableEffect(shiftTracker) {
    shiftTracker.attach()
    onDispose { shiftTracker.detach() }
  }

  val resolvedColor = color.takeOrElse { style.color.takeOrElse { Color.Black } }
  val measurePolicy = remember(engine) { NumericTextMeasurePolicy(engine) }

  Layout(
    modifier = modifier.onPlaced { shiftTracker.layoutX = it.positionInRoot().x },
    measurePolicy = measurePolicy,
    content = {
      for (glyph in engine.glyphs) {
        key(glyph.id) {
          Glyph(
            state = glyph,
            engine = engine,
            color = resolvedColor,
            blurEnabled = spec.blurActive,
            clipEnabled = clipEnabled
          )
        }
      }
    }
  )
}

@Composable
private fun Glyph(
  state: GlyphState,
  engine: GlyphTransitionEngine,
  color: Color,
  blurEnabled: Boolean,
  clipEnabled: Boolean
) {
  Spacer(
    modifier = Modifier
      .then(GlyphParentData(state))
      .then(
        if (clipEnabled) {
          Modifier.maskedGlyph(state, engine, color, blurEnabled)
        } else {
          Modifier.freeGlyph(state, engine, color, blurEnabled)
        }
      )
  )
}

// The roll and scale are drawn inside the layer so the feather mask stays pinned to the line box,
// letting one offscreen pass carry the mask, the blur and the fade together.
private fun Modifier.maskedGlyph(
  state: GlyphState,
  engine: GlyphTransitionEngine,
  color: Color,
  blurEnabled: Boolean
): Modifier = graphicsLayer {
  translationX = engine.anchorX + engine.shiftX + state.x.value - state.padX
  translationY = engine.anchorY - state.padY
  alpha = state.presence
  compositingStrategy = if (state.isDisplaced) {
    CompositingStrategy.Offscreen
  } else {
    CompositingStrategy.Auto
  }
  renderEffect = state.blurEffect(blurEnabled, state.scale.value)
}.drawBehind {
  val layout = state.layout ?: return@drawBehind
  if (!state.isDisplaced) {
    drawText(layout, color = color, topLeft = Offset(state.drawX, state.drawY))
    return@drawBehind
  }

  val currentScale = state.scale.value
  withTransform({
    translate(top = state.offset.value * state.travel)
    scale(currentScale, currentScale, pivot = state.scalePivot ?: center)
  }) {
    drawText(layout, color = color, topLeft = Offset(state.drawX, state.drawY))
  }
  state.featherMask?.let { drawRect(brush = it, blendMode = BlendMode.DstIn) }
}

private fun Modifier.freeGlyph(
  state: GlyphState,
  engine: GlyphTransitionEngine,
  color: Color,
  blurEnabled: Boolean
): Modifier = graphicsLayer {
  val currentScale = state.scale.value
  translationX = engine.anchorX + engine.shiftX + state.x.value - state.padX
  translationY = engine.anchorY - state.padY + state.offset.value * state.travel
  scaleX = currentScale
  scaleY = currentScale
  transformOrigin = state.scalePivot?.let {
    TransformOrigin(it.x / state.viewportWidth, it.y / state.viewportHeight)
  } ?: TransformOrigin.Center
  alpha = state.presence
  renderEffect = state.blurEffect(blurEnabled)
}.drawBehind {
  val layout = state.layout ?: return@drawBehind
  drawText(layout, color = color, topLeft = Offset(state.drawX, state.drawY))
}

// React Native sizes this view from the text, then moves it into place (e.g. re-centres it) a frame
// or two after a change. The glyphs are laid out relative to the view, so without this they would
// jump with it before the transition plays. Before each frame is drawn this checks where the
// alignment anchor sits on screen and, if the view moved just after a change, has the engine hold
// the text where it was and glide it to its new place.
private class LayoutShiftTracker(
  private val view: View,
  private val engine: GlyphTransitionEngine
) : ViewTreeObserver.OnPreDrawListener, View.OnAttachStateChangeListener {
  // This layout's x within the host view.
  var layoutX = 0f

  private var lastAnchor = Float.NaN
  private var observer: ViewTreeObserver? = null

  fun attach() {
    view.addOnAttachStateChangeListener(this)
    if (view.isAttachedToWindow) register()
  }

  fun detach() {
    view.removeOnAttachStateChangeListener(this)
    unregister()
  }

  override fun onViewAttachedToWindow(v: View) = register()

  override fun onViewDetachedFromWindow(v: View) = unregister()

  private fun register() {
    unregister()
    lastAnchor = Float.NaN
    observer = view.viewTreeObserver.also { it.addOnPreDrawListener(this) }
  }

  private fun unregister() {
    observer?.takeIf { it.isAlive }?.removeOnPreDrawListener(this)
    observer = null
  }

  override fun onPreDraw(): Boolean {
    val anchor = offsetInWindow(view) + layoutX + engine.anchorX
    val previous = lastAnchor
    lastAnchor = anchor

    val dx = previous - anchor
    if (previous.isNaN() || abs(dx) < 0.5f || !engine.isTransitionRecent()) return true

    engine.absorbLayoutShift(dx)
    // Push the new offset to the glyph layers now, and skip this one frame so the moved view is
    // never drawn without it.
    Snapshot.sendApplyNotifications()
    return false
  }

  // The view's offset in the window from layout alone: scrolling and transforms are left out, so
  // only a real layout move registers.
  private fun offsetInWindow(view: View): Float {
    var x = 0f
    var current: View? = view
    while (current != null) {
      x += current.left
      current = current.parent as? View
    }
    return x
  }
}

private class NumericTextMeasurePolicy(private val engine: GlyphTransitionEngine) : MeasurePolicy {
  override fun MeasureScope.measure(
    measurables: List<Measurable>,
    constraints: Constraints
  ): MeasureResult {
    engine.layoutRevision

    val layoutWidth = engine.resolveWidth(constraints.minWidth, constraints.maxWidth)
    val layoutHeight = engine.resolveHeight(constraints.minHeight, constraints.maxHeight)

    engine.anchorX = engine.anchorFor(layoutWidth)
    engine.anchorY = (layoutHeight - engine.contentHeight) / 2f

    val placeables = measurables.map { measurable ->
      val glyph = measurable.parentData as? GlyphState
      if (glyph == null) {
        measurable.measure(Constraints())
      } else {
        measurable.measure(Constraints.fixed(glyph.viewportWidth, glyph.viewportHeight))
      }
    }

    return layout(layoutWidth, layoutHeight) {
      placeables.forEach { it.place(0, 0) }
    }
  }

  override fun IntrinsicMeasureScope.minIntrinsicWidth(
    measurables: List<IntrinsicMeasurable>,
    height: Int
  ): Int = ceil(engine.contentWidth).toInt().coerceAtLeast(0)

  override fun IntrinsicMeasureScope.maxIntrinsicWidth(
    measurables: List<IntrinsicMeasurable>,
    height: Int
  ): Int = ceil(engine.contentWidth).toInt().coerceAtLeast(0)

  override fun IntrinsicMeasureScope.minIntrinsicHeight(
    measurables: List<IntrinsicMeasurable>,
    width: Int
  ): Int = ceil(engine.contentHeight).toInt().coerceAtLeast(0)

  override fun IntrinsicMeasureScope.maxIntrinsicHeight(
    measurables: List<IntrinsicMeasurable>,
    width: Int
  ): Int = ceil(engine.contentHeight).toInt().coerceAtLeast(0)
}

private class GlyphParentData(private val state: GlyphState) : ParentDataModifier {
  override fun Density.modifyParentData(parentData: Any?): Any = state

  override fun equals(other: Any?): Boolean =
    other is GlyphParentData && other.state === state

  override fun hashCode(): Int = System.identityHashCode(state)
}
