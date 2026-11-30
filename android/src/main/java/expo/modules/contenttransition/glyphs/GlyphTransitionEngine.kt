package expo.modules.contenttransition.glyphs

import android.os.SystemClock
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.setValue
import expo.modules.contenttransition.animation.SpringValue
import expo.modules.contenttransition.animation.TransitionSprings
import expo.modules.contenttransition.enums.NumericTextAlignment
import expo.modules.contenttransition.enums.NumericTextMode
import expo.modules.contenttransition.enums.TransitionDirection
import expo.modules.contenttransition.records.GlyphSlot
import expo.modules.contenttransition.records.NumericTextSpec
import expo.modules.contenttransition.records.TransitionShape
import expo.modules.contenttransition.records.TypesetLine
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

// Transitions a line of glyphs in one of two modes.
//
// `Custom` mirrors the iOS glyph engine (ios/Glyphs/GlyphTransitionEngine.swift): glyphs pair by
// place-value slot and character, a new glyph taking over an occupied slot slides in from where its
// predecessor stood, and the changes are staggered across a fixed window.
//
// `Native` reproduces SwiftUI's `.contentTransition(.numericText())`, which iOS renders itself in
// that mode. A glyph that survives a change keeps its identity and glides to its new place. Every
// other glyph is replaced where it stands: the old one rolls out from exactly where it was while
// the new one rolls in exactly where it will settle, so nothing that is changing ever slides
// sideways. Both sets are sequenced in reading order, each glyph shrinking, blurring and fading on
// one spring and rolling on another.
internal class GlyphTransitionEngine {
  val glyphs = mutableStateListOf<GlyphState>()

  var wakeSignal by mutableIntStateOf(0)
    private set

  var layoutRevision by mutableIntStateOf(0)
    private set

  var anchorX by mutableFloatStateOf(0f)
  var anchorY by mutableFloatStateOf(0f)

  // React Native moves the view to its new layout position (e.g. re-centres it) a frame or two
  // after the size changes. This offset absorbs that move so the text stays where it was on screen,
  // then glides to its new place on the position spring.
  private val shift = SpringValue(
    TransitionSprings.of(
      NumericTextMode.Custom,
      TransitionSprings.REFERENCE_DURATION,
      TransitionSprings.DEFAULT_BOUNCE
    ).position,
    0f,
    epsilon = 0.05f
  )
  val shiftX: Float
    get() = shift.value

  // Uptime of the last animated change; layout moves are only absorbed shortly after one.
  var lastTransitionMillis: Long = -1L
    private set

  var contentWidth: Float = 0f
    private set
  var contentHeight: Float = 0f
    private set

  var isRunning: Boolean = false
    private set

  var alignment: NumericTextAlignment = NumericTextAlignment.Start
    private set

  var blurActive: Boolean = true
    private set

  var clipEnabled: Boolean = true
    private set

  private var springs = TransitionSprings.of(
    NumericTextMode.Custom,
    TransitionSprings.REFERENCE_DURATION,
    TransitionSprings.DEFAULT_BOUNCE
  )
  private var mode: NumericTextMode = NumericTextMode.Custom
  private var currentText: String = ""
  private var currentUnits: List<String> = emptyList()

  // The glyph showing each unit of `currentText`, or null where nothing is drawn.
  private var live: List<GlyphState?> = emptyList()

  private var hasContent: Boolean = false
  private var countsDown: Boolean = false
  private var nextId: Long = 0L
  private var lastTypesetter: GlyphTypesetter? = null

  fun apply(spec: NumericTextSpec, typesetter: GlyphTypesetter, density: Float) {
    val typographyChanged = lastTypesetter != null && lastTypesetter !== typesetter
    lastTypesetter = typesetter

    // The two modes track glyphs differently, so switching starts over rather than animating.
    val modeChanged = spec.mode != mode
    mode = spec.mode

    if (!springs.matches(spec.mode, spec.duration, spec.bounce)) {
      springs = TransitionSprings.of(spec.mode, spec.duration, spec.bounce)
      glyphs.forEach { it.adoptSprings(springs) }
      shift.spring = springs.position
    }

    alignment = spec.alignment
    blurActive = spec.blurActive
    clipEnabled = spec.clipEnabled

    // Numbers pair their digits by place value. Plain text pairs letters within words in `Native`,
    // and by position from the start of the line in `Custom`, as on iOS.
    val textMode = !spec.text.any { it.isDigit() } && !currentText.any { it.isDigit() }
    val line = typesetter.typeset(spec.text, spec.decimalSeparator, leftAnchored = textMode)

    countsDown = resolveDirection(spec)

    val shape = spec.effectiveShape
    val animate = spec.animationsEnabled && hasContent && !typographyChanged && !modeChanged
    val wordPairing = textMode && mode == NumericTextMode.Native
    live = when {
      !animate -> rebuild(line, density, shape, wordPairing)
      mode == NumericTextMode.Native -> reconcile(line, density, shape, wordPairing, typesetter.isRtl)
      else -> reconcileBySlot(line, density, shape, slideIntoSlots = !textMode)
    }

    if (!spec.blurActive) {
      glyphs.forEach { it.clearBlur() }
    }

    if (animate && spec.text != currentText) {
      lastTransitionMillis = SystemClock.uptimeMillis()
    } else if (!animate) {
      shift.snapTo(0f)
    }

    composePresence()
    contentWidth = line.width
    contentHeight = line.height
    currentText = spec.text
    currentUnits = line.units
    hasContent = true
    layoutRevision++
    wakeSignal++
    isRunning = true
  }

  fun tick(deltaTime: Float): Boolean {
    var running = false
    var index = 0
    var populationChanged = false

    while (index < glyphs.size) {
      val state = glyphs[index]
      if (state.delay > 0f) {
        running = true
        state.delay -= deltaTime
        if (state.delay <= 0f) {
          state.delay = 0f
          val pending = state.pending
          state.pending = null
          pending?.invoke()
        }
      }

      if (state.tick(deltaTime)) {
        running = true
      }

      if (state.invalid && state.delay <= 0f && !state.isVisible) {
        glyphs.removeAt(index)
        populationChanged = true
        continue
      }

      index++
    }

    if (shift.tick(deltaTime)) {
      running = true
    }

    if (populationChanged) {
      layoutRevision++
    }

    composePresence()
    isRunning = running
    return running
  }

  // Whether a layout move now belongs to the transition that just started.
  fun isTransitionRecent(now: Long = SystemClock.uptimeMillis()): Boolean =
    lastTransitionMillis >= 0L &&
      now - lastTransitionMillis < (springs.duration * 1000f).toLong().coerceAtLeast(MIN_SHIFT_WINDOW_MS)

  // Keeps the text where it was on screen after the view moved by `dx`, then lets it glide home.
  fun absorbLayoutShift(dx: Float) {
    shift.write(shift.value + dx, shift.velocity)
    shift.retarget(0f)
    if (!isRunning) {
      isRunning = true
      wakeSignal++
    }
  }

  fun resolveWidth(constraintMin: Int, constraintMax: Int): Int =
    contentWidth.roundToInt().coerceIn(constraintMin, max(constraintMin, constraintMax))

  fun resolveHeight(constraintMin: Int, constraintMax: Int): Int =
    contentHeight.roundToInt().coerceIn(constraintMin, max(constraintMin, constraintMax))

  fun anchorFor(layoutWidth: Int): Float = when (alignment) {
    NumericTextAlignment.Start -> 0f
    NumericTextAlignment.Center -> layoutWidth / 2f
    NumericTextAlignment.End -> layoutWidth.toFloat()
  }

  private fun rebuild(
    line: TypesetLine,
    density: Float,
    shape: TransitionShape,
    textMode: Boolean
  ): List<GlyphState?> {
    glyphs.clear()
    return line.placements.map { placement ->
      if (ContentGroups.isSpace(placement.unit)) {
        return@map null
      }

      val state = GlyphState(nextId++, placement.unit, springs)
      state.slot = if (textMode) null else placement.slot
      state.updateMetrics(placement, line, density, shape, mode)
      state.x.snapTo(anchoredX(placement.x, line.width))
      state.snapToVisible()
      glyphs.add(state)
      state
    }
  }

  private fun reconcile(
    line: TypesetLine,
    density: Float,
    shape: TransitionShape,
    textMode: Boolean,
    rtl: Boolean
  ): List<GlyphState?> {
    val kept = if (textMode) keptLetters(line) else keptDigits(line)
    for (state in glyphs) {
      state.invalid = true
    }

    val from = if (countsDown) -1f else 1f
    val arriving = ArrayList<GlyphState>()
    val nextLive = ArrayList<GlyphState?>(line.placements.size)

    line.placements.forEachIndexed { index, placement ->
      val target = anchoredX(placement.x, line.width)
      val survivor = kept[index]
      if (survivor != null) {
        survivor.invalid = false
        survivor.slot = if (textMode) null else placement.slot
        survivor.updateMetrics(placement, line, density, shape, mode)
        survivor.x.retarget(target)
        survivor.delay = 0f
        survivor.pending = null
        survivor.show()
        nextLive.add(survivor)
        return@forEachIndexed
      }

      if (ContentGroups.isSpace(placement.unit)) {
        nextLive.add(null)
        return@forEachIndexed
      }

      val state = GlyphState(nextId++, placement.unit, springs)
      state.slot = if (textMode) null else placement.slot
      state.updateMetrics(placement, line, density, shape, mode)
      state.x.snapTo(target)
      glyphs.add(state)
      arriving.add(state)
      nextLive.add(state)
    }

    // Glyphs already on their way out carry on undisturbed; the rest leave from where they stand.
    val departing = glyphs.filter { it.invalid && !it.leaving }

    // Each run of adjacent glyphs changing together scales as one piece: arriving runs in the new
    // line, departing runs in the old one. A glyph caught mid-scale keeps its pivot, so it never
    // jumps sideways.
    val arrivingSet = arriving.toHashSet()
    val arrivingRuns = pivotRuns(nextLive) { it in arrivingSet }
    val departingSet = departing.filterTo(HashSet()) { abs(it.scale.value - 1f) < PIVOT_TOLERANCE }
    val departingRuns = pivotRuns(live) { it in departingSet }

    // Hidden only now, once each run has settled its shared roll and blur.
    arriving.forEach { it.hide(from, blurActive) }

    if (textMode) {
      // Text changes word by word: every letter of a word moves together, so the word never
      // comes apart into letters at different sizes, and only successive words are sequenced.
      sequenceRuns(arrivingRuns, rtl) { state, delay ->
        schedule(state, delay) { state.show() }
      }
      sequenceRuns(departingRuns, rtl) { state, delay ->
        schedule(state, delay) { state.dismiss(-from, blurActive) }
      }
      // Glyphs caught mid-motion belong to no run; they turn around at once.
      for (state in departing) {
        if (state !in departingSet) {
          schedule(state, 0f) { state.dismiss(-from, blurActive) }
        }
      }
    } else {
      // Digits roll one after another, as in SwiftUI.
      sequence(arriving, rtl) { state, delay ->
        schedule(state, delay) { state.show() }
      }

      // One caught mid-motion turns around at once; only settled glyphs wait for their turn.
      sequence(departing, rtl) { state, delay ->
        schedule(state, if (state.isAnimating) 0f else delay) { state.dismiss(-from, blurActive) }
      }
    }

    return nextLive
  }

  // The iOS glyph engine's reconcile. A glyph stays when the same character sits in the same slot;
  // a new one in an occupied slot starts where the slot's previous glyph stood and slides over, and
  // the glyphs leaving follow their slot to its new place while they fade.
  // `slideIntoSlots`: a new glyph starts where its predecessor stood and slides to its own place.
  // That suits digits, whose slots barely move, but in proportional text the same position in two
  // words sits at a different x, so letters would slide sideways (e.g. "Hola" -> "Ciao"). Text is
  // replaced in place instead: each new letter rolls in where it settles, each old one rolls out
  // where it stood.
  private fun reconcileBySlot(
    line: TypesetLine,
    density: Float,
    shape: TransitionShape,
    slideIntoSlots: Boolean
  ): List<GlyphState?> {
    val buckets = HashMap<MatchKey, ArrayList<GlyphState>>(glyphs.size)
    val occupied = HashMap<GlyphSlot, GlyphState>()
    for (state in glyphs) {
      state.invalid = true
      val slot = state.slot ?: continue
      buckets.getOrPut(MatchKey(slot, state.unit)) { ArrayList(2) }.add(state)
      occupied.putIfAbsent(slot, state)
    }

    val slotTargets = HashMap<GlyphSlot, Float>(line.placements.size)
    for (placement in line.placements) {
      slotTargets[placement.slot] = anchoredX(placement.x, line.width)
    }

    val from = if (countsDown) -1f else 1f
    val arriving = ArrayList<GlyphState>()
    val nextLive = ArrayList<GlyphState?>(line.placements.size)

    for (placement in line.placements) {
      val target = anchoredX(placement.x, line.width)
      val bucket = buckets[MatchKey(placement.slot, placement.unit)]
      val reused = if (bucket.isNullOrEmpty()) {
        null
      } else {
        bucket.removeAt(bucket.indexOfFirst { !it.leaving }.coerceAtLeast(0))
      }

      if (reused != null) {
        reused.invalid = false
        reused.updateMetrics(placement, line, density, shape, mode)
        reused.x.retarget(target)
        reused.delay = 0f
        reused.pending = null
        reused.show()
        nextLive.add(reused)
        continue
      }

      if (ContentGroups.isSpace(placement.unit)) {
        nextLive.add(null)
        continue
      }

      val state = GlyphState(nextId++, placement.unit, springs)
      state.slot = placement.slot
      state.updateMetrics(placement, line, density, shape, mode)
      val predecessor = occupied[placement.slot]
      if (slideIntoSlots && predecessor != null) {
        state.x.reset(predecessor.x.value, target)
      } else {
        state.x.snapTo(target)
      }
      state.hide(from, blurActive)
      glyphs.add(state)
      arriving.add(state)
      nextLive.add(state)
    }

    val departing = glyphs.filter { it.invalid }.sortedBy { it.x.value }
    if (slideIntoSlots) {
      for (state in departing) {
        val target = state.slot?.let { slotTargets[it] } ?: continue
        state.x.retarget(target)
      }
    }

    val count = max(arriving.size, departing.size)
    val step = if (count == 0) 0f else springs.sequence / count
    arriving.forEachIndexed { index, state ->
      schedule(state, index * step) { state.show() }
    }
    departing.forEachIndexed { index, state ->
      schedule(state, if (state.isAnimating) 0f else index * step) {
        state.dismiss(-from, blurActive)
      }
    }

    return nextLive
  }

  // Splits `line` into runs of consecutive glyphs that `member` accepts, broken by anything else
  // (a glyph that stays, or a space), pivots each run about its own centre, and returns the runs.
  private inline fun pivotRuns(
    line: List<GlyphState?>,
    member: (GlyphState) -> Boolean
  ): List<List<GlyphState>> {
    val runs = ArrayList<List<GlyphState>>()
    var run = ArrayList<GlyphState>()
    for (state in line) {
      if (state != null && member(state)) {
        run.add(state)
      } else if (run.isNotEmpty()) {
        pivotRun(run)
        runs.add(run)
        run = ArrayList()
      }
    }
    if (run.isNotEmpty()) {
      pivotRun(run)
      runs.add(run)
    }
    return runs
  }

  // As `sequence`, but each run starts as one: all its glyphs share the run's delay.
  private inline fun sequenceRuns(
    runs: List<List<GlyphState>>,
    rtl: Boolean,
    action: (GlyphState, Float) -> Unit
  ) {
    if (runs.isEmpty()) {
      return
    }

    val spacing = sequenceSpacing(runs.size)
    val ordered = if (rtl) {
      runs.sortedByDescending { run -> run.maxOf { it.x.value } }
    } else {
      runs.sortedBy { run -> run.minOf { it.x.value } }
    }
    ordered.forEachIndexed { index, run ->
      val delay = springs.sequence * spacing * index
      run.forEach { action(it, delay) }
    }
  }

  private fun pivotRun(run: List<GlyphState>) {
    if (run.isEmpty()) {
      return
    }

    var left = Float.MAX_VALUE
    var right = -Float.MAX_VALUE
    var top = Float.MAX_VALUE
    var bottom = -Float.MAX_VALUE
    for (state in run) {
      left = min(left, state.x.value)
      right = max(right, state.x.value + state.advance)
      if (!state.inkTop.isNaN()) {
        top = min(top, state.inkTop)
        bottom = max(bottom, state.inkBottom)
      }
    }

    if (top > bottom) {
      return
    }

    val center = (left + right) / 2f
    for (state in run) {
      state.pivotOn(center, top, bottom)
    }
  }

  // A digit stays when the same digit sits in the same place-value slot. A glyph still fading out
  // can be called back, so quickly undoing a change reverses it rather than starting over.
  private fun keptDigits(line: TypesetLine): Array<GlyphState?> {
    val candidates = HashMap<MatchKey, ArrayList<GlyphState>>(glyphs.size)
    for (state in glyphs) {
      val slot = state.slot ?: continue
      candidates.getOrPut(MatchKey(slot, state.unit)) { ArrayList(2) }.add(state)
    }

    return Array(line.placements.size) { index ->
      val placement = line.placements[index]
      val bucket = candidates[MatchKey(placement.slot, placement.unit)]
      if (bucket.isNullOrEmpty()) {
        return@Array null
      }

      var best = 0
      for (candidate in 1 until bucket.size) {
        if (presenceRank(bucket[candidate]) > presenceRank(bucket[best])) {
          best = candidate
        }
      }
      bucket.removeAt(best)
    }
  }

  // A letter stays only within the same word, or a word that clearly derives from it
  // (`Hello → Hallo`), so it never lingers just because an unrelated word happens to share it.
  private fun keptLetters(line: TypesetLine): Array<GlyphState?> {
    val kept = arrayOfNulls<GlyphState>(line.units.size)
    ContentGroups.continuity(currentUnits, line.units).forEachIndexed { previous, next ->
      if (next >= 0) {
        live.getOrNull(previous)?.let { kept[next] = it }
      }
    }

    return kept
  }

  // SwiftUI spaces a sequence so its last glyph starts within the first 15% of the transition,
  // however many glyphs there are.
  private inline fun sequence(
    states: List<GlyphState>,
    rtl: Boolean,
    action: (GlyphState, Float) -> Unit
  ) {
    if (states.isEmpty()) {
      return
    }

    val spacing = sequenceSpacing(states.size)
    val ordered = if (rtl) states.sortedByDescending { it.x.value } else states.sortedBy { it.x.value }
    ordered.forEachIndexed { index, state -> action(state, springs.sequence * spacing * index) }
  }

  private fun sequenceSpacing(count: Int): Float = if (count < 2) {
    0f
  } else {
    minOf(
      SEQUENCE_MAX_SPACING,
      TransitionSprings.NATIVE_SEQUENCE_SECONDS * (1f / SEQUENCE_LENGTH - 1f) / (count - 1)
    )
  }

  private fun schedule(state: GlyphState, delay: Float, action: () -> Unit) {
    if (delay <= 0f) {
      state.delay = 0f
      state.pending = null
      action()
    } else {
      state.delay = delay
      state.pending = action
    }
  }

  // Quick successive changes can stack several fading glyphs in one numeric slot. Their alphas
  // would add up into a dark smear, so together they never carry more than one glyph's worth of ink.
  private fun composePresence() {
    for (state in glyphs) {
      val own = state.alpha.value.coerceIn(0f, 1f)
      val slot = state.slot
      if (!state.invalid || slot == null) {
        state.presence = own
        continue
      }

      var total = 0f
      for (other in glyphs) {
        if (other.invalid && other.slot == slot) {
          total += other.alpha.value.coerceIn(0f, 1f)
        }
      }

      state.presence = if (total > 1f) own / total else own
    }
  }

  private fun resolveDirection(spec: NumericTextSpec): Boolean = when (spec.direction) {
    TransitionDirection.Up -> false
    TransitionDirection.Down -> true
    TransitionDirection.Automatic -> {
      val previous = GlyphSlots.numericValue(currentText, spec.decimalSeparator)
      val next = GlyphSlots.numericValue(spec.text, spec.decimalSeparator)
      if (previous != null && next != null && next != previous) next < previous else countsDown
    }
  }

  private fun anchoredX(x: Float, lineWidth: Float): Float = when (alignment) {
    NumericTextAlignment.Start -> x
    NumericTextAlignment.Center -> x - lineWidth / 2f
    NumericTextAlignment.End -> x - lineWidth
  }

  // The glyph on screen ranks above any still leaving, and among those the most visible wins.
  private fun presenceRank(state: GlyphState): Float =
    if (state.leaving) state.alpha.value else 2f

  private data class MatchKey(val slot: GlyphSlot, val unit: String)

  private companion object {
    const val SEQUENCE_MAX_SPACING = 0.15f
    const val PIVOT_TOLERANCE = 0.001f
    const val SEQUENCE_LENGTH = 0.85f
  }
}

private const val MIN_SHIFT_WINDOW_MS = 250L
