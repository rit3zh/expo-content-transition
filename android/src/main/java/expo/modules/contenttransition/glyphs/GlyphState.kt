package expo.modules.contenttransition.glyphs

import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.RenderEffect
import androidx.compose.ui.text.TextLayoutResult
import expo.modules.contenttransition.animation.SpringValue
import expo.modules.contenttransition.animation.TransitionSprings
import expo.modules.contenttransition.enums.NumericTextMode
import expo.modules.contenttransition.records.GlyphPlacement
import expo.modules.contenttransition.records.GlyphSlot
import expo.modules.contenttransition.records.TransitionShape
import expo.modules.contenttransition.records.TypesetLine
import kotlin.math.ceil
import kotlin.math.ln
import kotlin.math.max

internal class GlyphState(
  val id: Long,
  val unit: String,
  springs: TransitionSprings
) {
  // The place-value slot a numeric glyph occupies; null for plain text.
  var slot: GlyphSlot? = null

  // Set while the glyph is not part of the current text, until it has faded out and is dropped.
  var invalid: Boolean = false

  // Set once the glyph has been sent on its way out.
  var leaving: Boolean = false
    private set

  var delay: Float = 0f

  // Runs when `delay` runs out. The glyph keeps animating toward its current targets meanwhile, so
  // an interrupted transition never freezes mid-motion.
  var pending: (() -> Unit)? = null

  val x = SpringValue(springs.position, 0f, epsilon = 0.05f)
  val offset = SpringValue(springs.roll, 0f, epsilon = 0.002f)
  val scale = SpringValue(springs.glyphScale, 1f, epsilon = 0.002f)
  val alpha = SpringValue(springs.opacity, 1f, epsilon = 0.002f)
  val blur = SpringValue(springs.blur, 0f, epsilon = 0.05f)

  private val presenceState = mutableFloatStateOf(1f)
  var presence: Float
    get() = presenceState.floatValue
    set(value) {
      presenceState.floatValue = value
    }

  private val displacedState = derivedStateOf {
    offset.value != 0f || scale.value != 1f || blur.value > 0f
  }
  val isDisplaced: Boolean
    get() = displacedState.value

  var layout: TextLayoutResult? = null
    private set

  var viewportWidth: Int = 1
    private set
  var viewportHeight: Int = 1
    private set

  var drawX: Float = 0f
    private set
  var drawY: Float = 0f
    private set

  var padX: Float = 0f
    private set
  var padY: Float = 0f
    private set

  // How far the glyph rolls, in pixels, when `offset` reaches ±1.
  var travel: Float = 0f
    private set

  var featherMask: Brush? = null
    private set

  // The point inside the viewport the glyph scales around; null for the viewport's centre.
  var scalePivot: Offset? = null
    private set

  // The glyph's advance, and its inked top and bottom in `layout` (NaN when it has no ink).
  var advance: Float = 0f
    private set
  var inkTop: Float = Float.NaN
    private set
  var inkBottom: Float = Float.NaN
    private set

  private var hiddenScale: Float = TransitionShape.DEFAULT_ENTER_SCALE
  private var travelScale: Float = 1f
  private var blurIntensity: Float = 1f
  private var blurCeiling: Float = Float.MAX_VALUE
  private var appearBlur: Float = 0f
  private var disappearBlur: Float = 0f

  fun adoptSprings(springs: TransitionSprings) {
    x.spring = springs.position
    offset.spring = springs.roll
    scale.spring = springs.glyphScale
    alpha.spring = springs.opacity
    blur.spring = springs.blur
  }

  fun updateMetrics(
    placement: GlyphPlacement,
    line: TypesetLine,
    density: Float,
    transition: TransitionShape,
    mode: NumericTextMode
  ) {
    layout = placement.layout
    hiddenScale = transition.enterScale
    advance = placement.advance

    val ink = placement.ink
    val inked = ink.width > 0f && ink.height > 0f
    inkTop = if (inked) ink.top else Float.NaN
    inkBottom = if (inked) ink.bottom else Float.NaN
    blurCeiling = transition.maxBlurRadius * density
    blurIntensity = transition.blurIntensity
    travelScale = transition.travelRatio / TransitionShape.DEFAULT_TRAVEL_RATIO

    val overhang: Float
    when (mode) {
      // As the iOS glyph engine: the roll is a fixed share of the line, the blur grows with the
      // log of the line height (in dp, as iOS works in points), and the glyph scales about the
      // centre of its cell.
      NumericTextMode.Custom -> {
        val heightDp = max(line.height / density, 2f)
        travel = line.height * transition.travelRatio
        appearBlur = (ln(heightDp) / LN_3 * transition.blurIntensity * density).coerceAtMost(blurCeiling)
        disappearBlur = (ln(heightDp) * transition.blurIntensity * density).coerceAtMost(blurCeiling)
        overhang = CUSTOM_OVERHANG_RATIO
      }

      // As SwiftUI's numeric text: the roll and blur come from the glyph's own ink, so a lowercase
      // letter travels less than a capital. The pivot defaults to the ink's centre; the engine
      // widens it to the whole run of glyphs changing together (see `pivotOn`).
      NumericTextMode.Native -> {
        val inkHeight = if (inked) ink.height else 0f
        applyInkHeight(inkHeight)
        overhang = OVERHANG_RATIO
      }
    }

    // In `Native` a run may share a taller glyph's blur, so leave room for the most a glyph of
    // this line can carry.
    val blurRoom = if (mode == NumericTextMode.Native) {
      (line.height * BLUR_RATIO * blurIntensity).coerceAtMost(blurCeiling)
    } else {
      max(appearBlur, disappearBlur)
    }
    val feather = ceil(line.height * FEATHER_RATIO)
    padX = ceil(max(line.height * overhang, blurRoom * BLUR_REACH))
    padY = feather

    viewportWidth = ceil(placement.advance + padX * 2f).toInt().coerceAtLeast(1)
    viewportHeight = ceil(line.height + padY * 2f).toInt().coerceAtLeast(1)
    drawX = padX
    drawY = padY + (line.baseline - placement.layout.firstBaseline)
    featherMask = featherBrush(
      height = viewportHeight.toFloat(),
      top = padY,
      bottom = padY + line.height,
      feather = feather
    )
    scalePivot = if (mode == NumericTextMode.Native && inked) {
      Offset(drawX + ink.center.x, drawY + ink.center.y)
    } else {
      null
    }
  }

  // Scales about the centre of a run of glyphs changing together, given as the run's horizontal
  // centre (in the engine's anchored x) and its inked top and bottom (in `layout`). A word then
  // shrinks and grows as one piece, its letters staying together instead of spreading apart.
  // The run also shares one roll and one blur, sized from its combined ink, so its letters stay
  // on one line instead of a capital rolling further than the lowercase beside it.
  fun pivotOn(centerX: Float, top: Float, bottom: Float) {
    scalePivot = Offset(drawX + centerX - x.value, drawY + (top + bottom) / 2f)
    applyInkHeight(bottom - top)
  }

  private fun applyInkHeight(inkHeight: Float) {
    travel = inkHeight * TRAVEL_RATIO * travelScale
    appearBlur = (inkHeight * BLUR_RATIO * blurIntensity).coerceAtMost(blurCeiling)
    disappearBlur = appearBlur
  }

  // Puts the glyph out of sight at once, rolled `from` (1 below, -1 above), ready to `show`.
  fun hide(from: Float, blurEnabled: Boolean) {
    leaving = false
    offset.snapTo(from)
    scale.snapTo(hiddenScale)
    alpha.snapTo(0f)
    blur.snapTo(if (blurEnabled) appearBlur else 0f)
  }

  fun show() {
    leaving = false
    offset.retarget(0f)
    scale.retarget(1f)
    alpha.retarget(1f)
    blur.retarget(0f)
  }

  // Sends the glyph out toward `to` (1 below, -1 above), shrinking, blurring and fading as it goes.
  fun dismiss(to: Float, blurEnabled: Boolean) {
    leaving = true
    offset.retarget(to)
    scale.retarget(hiddenScale)
    alpha.retarget(0f)
    blur.retarget(if (blurEnabled) disappearBlur else 0f)
  }

  fun snapToVisible() {
    offset.snapTo(0f)
    scale.snapTo(1f)
    alpha.snapTo(1f)
    blur.snapTo(0f)
    leaving = false
    delay = 0f
    pending = null
  }

  fun clearBlur() {
    blur.snapTo(0f)
  }

  val isAnimating: Boolean
    get() = delay > 0f ||
      !x.isSettled ||
      !offset.isSettled ||
      !scale.isSettled ||
      !alpha.isSettled ||
      !blur.isSettled

  val isVisible: Boolean
    get() = alpha.value >= VISIBILITY_THRESHOLD || alpha.target >= VISIBILITY_THRESHOLD

  fun tick(deltaTime: Float): Boolean {
    var running = false
    if (x.tick(deltaTime)) running = true
    if (offset.tick(deltaTime)) running = true
    if (scale.tick(deltaTime)) running = true
    if (alpha.tick(deltaTime)) running = true
    if (blur.tick(deltaTime)) running = true
    return running
  }

  fun blurEffect(enabled: Boolean, visibleScale: Float = 1f): RenderEffect? =
    if (enabled) GlyphBlur.effect(blur.value * visibleScale) else null

  private companion object {
    // SwiftUI's numeric text, measured against each glyph's ink height: how far it rolls, and how
    // hard it is blurred while out of sight.
    const val TRAVEL_RATIO = 0.59375f
    const val BLUR_RATIO = 0.25f

    // How many deviations of blur the viewport leaves room for beside the glyph.
    const val BLUR_REACH = 2f

    const val FEATHER_RATIO = 0.35f
    const val OVERHANG_RATIO = 0.15f
    const val CUSTOM_OVERHANG_RATIO = 0.25f
    val LN_3 = ln(3f)
    const val FEATHER_STEPS = 6
    const val VISIBILITY_THRESHOLD = 0.01f

    fun featherBrush(height: Float, top: Float, bottom: Float, feather: Float): Brush {
      val stops = ArrayList<Pair<Float, Color>>((FEATHER_STEPS + 1) * 2)
      for (step in 0..FEATHER_STEPS) {
        val t = step / FEATHER_STEPS.toFloat()
        stops.add(((top - feather * (1f - t)) / height) to Color.Black.copy(alpha = smoothstep(t)))
      }
      for (step in 0..FEATHER_STEPS) {
        val t = step / FEATHER_STEPS.toFloat()
        stops.add(((bottom + feather * t) / height) to Color.Black.copy(alpha = smoothstep(1f - t)))
      }

      return Brush.verticalGradient(*stops.toTypedArray(), startY = 0f, endY = height)
    }

    fun smoothstep(t: Float): Float = t * t * (3f - 2f * t)
  }
}
