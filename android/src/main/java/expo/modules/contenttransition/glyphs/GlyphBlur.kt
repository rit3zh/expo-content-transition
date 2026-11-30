package expo.modules.contenttransition.glyphs

import android.os.Build
import androidx.compose.ui.graphics.BlurEffect
import androidx.compose.ui.graphics.RenderEffect
import androidx.compose.ui.graphics.TileMode
import kotlin.math.roundToInt

internal object GlyphBlur {
  // Blur amounts are Gaussian standard deviations, as SwiftUI and CSS take them. Android's blur
  // takes a radius that it turns into a deviation of 0.57735·r + 0.5, so that mapping is inverted.
  private const val SIGMA_PER_RADIUS = 0.57735f
  private const val SIGMA_FLOOR = 0.5f

  // Whole-pixel buckets make a decaying blur step down in visible notches, so the glyph reads as
  // vibrating while it settles. Eighth-pixel buckets sit below that threshold and keep the cache small.
  private const val STEPS_PER_PX = 8f
  private const val MIN_RADIUS = 0.375f
  private const val MAX_CACHED = 512

  private val cache = HashMap<Int, RenderEffect>()

  fun effect(sigma: Float): RenderEffect? {
    if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S) {
      return null
    }

    val radius = (sigma - SIGMA_FLOOR) / SIGMA_PER_RADIUS
    if (radius < MIN_RADIUS) {
      return null
    }

    val bucket = (radius * STEPS_PER_PX).roundToInt()
    cache[bucket]?.let { return it }

    if (cache.size >= MAX_CACHED) {
      cache.clear()
    }

    val quantized = bucket / STEPS_PER_PX
    return BlurEffect(quantized, quantized, TileMode.Decal).also { cache[bucket] = it }
  }
}
