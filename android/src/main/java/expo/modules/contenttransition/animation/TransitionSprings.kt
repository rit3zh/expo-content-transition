package expo.modules.contenttransition.animation

import expo.modules.contenttransition.enums.NumericTextMode

// The springs one transition runs on, scaled together by the requested duration.
internal class TransitionSprings private constructor(
  val mode: NumericTextMode,
  val duration: Float,
  val bounce: Float,
  // A glyph that survives a change glides to its new place.
  val position: Spring,
  // The vertical roll, the only motion that overshoots.
  val roll: Spring,
  val glyphScale: Spring,
  val opacity: Spring,
  val blur: Spring,
  // The span that changing glyphs are spread across, in reading order.
  val sequence: Float
) {
  fun matches(mode: NumericTextMode, duration: Float, bounce: Float): Boolean =
    this.mode == mode && this.duration == duration && this.bounce == bounce

  companion object {
    // `custom`: the same springs as the iOS glyph engine (ios/Animation/TransitionSprings.swift).
    const val REFERENCE_DURATION = 0.42f
    const val DEFAULT_BOUNCE = 0.46f

    // `native`: SwiftUI's `.smooth` spring, which iOS falls back to when duration and bounce are unset.
    const val NATIVE_REFERENCE_DURATION = 0.5f
    const val NATIVE_DEFAULT_BOUNCE = 0f

    const val MAX_BOUNCE = 0.95f

    // SwiftUI spreads a sequence over this span (scaled by duration).
    const val NATIVE_SEQUENCE_SECONDS = 0.8f

    fun of(mode: NumericTextMode, duration: Float, bounce: Float): TransitionSprings = when (mode) {
      NumericTextMode.Custom -> custom(duration, bounce)
      NumericTextMode.Native -> native(duration, bounce)
    }

    private fun custom(duration: Float, bounce: Float): TransitionSprings {
      val scale = (duration / REFERENCE_DURATION).coerceIn(MIN_SCALE, MAX_SCALE)
      val clampedBounce = bounce.coerceIn(0f, MAX_BOUNCE)
      return TransitionSprings(
        mode = NumericTextMode.Custom,
        duration = duration,
        bounce = bounce,
        position = Spring(response = 0.5f * scale, dampingRatio = 1f),
        roll = Spring(response = 0.4f * scale, dampingRatio = (1f - clampedBounce).coerceAtLeast(0.05f)),
        glyphScale = Spring(response = 0.3f * scale, dampingRatio = 1f),
        opacity = Spring(response = 0.42f * scale, dampingRatio = 1f),
        blur = Spring(response = 0.42f * scale, dampingRatio = 0.8f),
        sequence = 0.2f * scale
      )
    }

    // SwiftUI's numeric text runs each glyph on its own internal springs, measured from the system
    // transition: opacity, scale and blur share one just short of critical (stiffness 344, damping
    // 37); the roll (stiffness 470, damping 34, mass 2) overshoots on its own, and `bounce` only
    // adds to that.
    private fun native(duration: Float, bounce: Float): TransitionSprings {
      val scale = (duration / NATIVE_REFERENCE_DURATION).coerceIn(MIN_SCALE, MAX_SCALE)
      val clampedBounce = bounce.coerceIn(0f, MAX_BOUNCE)
      val fade = Spring(response = FADE_RESPONSE * scale, dampingRatio = FADE_DAMPING)
      return TransitionSprings(
        mode = NumericTextMode.Native,
        duration = duration,
        bounce = bounce,
        // Critically damped, stiffness 16π².
        position = Spring(response = 0.5f * scale, dampingRatio = 1f),
        roll = Spring(
          response = ROLL_RESPONSE * scale,
          dampingRatio = (ROLL_DAMPING * (1f - clampedBounce)).coerceAtLeast(0.05f)
        ),
        glyphScale = fade,
        opacity = fade,
        blur = fade,
        sequence = NATIVE_SEQUENCE_SECONDS * scale
      )
    }

    private const val MIN_SCALE = 0.1f
    private const val MAX_SCALE = 10f

    private const val FADE_RESPONSE = 0.33877f
    private const val FADE_DAMPING = 0.99745f
    private const val ROLL_RESPONSE = 0.40987f
    private const val ROLL_DAMPING = 0.5545f
  }
}
