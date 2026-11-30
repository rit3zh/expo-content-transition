package expo.modules.contenttransition.glyphs

import expo.modules.contenttransition.records.ContentGroup
import expo.modules.contenttransition.records.GroupEdit

// Splits plain text into the units a reader perceives as one piece of content — words and
// standalone symbols — and diffs them, so a transition replaces whole words instead of shuffling
// letters that merely happen to coincide across unrelated words.
internal object ContentGroups {
  // Above this many old×new group comparisons the diff stops paying for itself; everything is
  // treated as replaced, which still animates correctly.
  private const val MAX_DIFF_CELLS = 40_000

  // How much of a pair's combined length its shared prefix and suffix must cover before the pair
  // morphs letter by letter instead of cross-fading as a whole.
  private const val MORPH_SIMILARITY = 0.5f

  private const val ZERO_WIDTH_JOINER = 0x200D

  fun split(units: List<String>): List<ContentGroup> {
    val groups = ArrayList<ContentGroup>()
    var start = -1
    var inWord = false

    fun close(end: Int) {
      if (start >= 0) {
        groups.add(ContentGroup(units.subList(start, end).joinToString(""), start, end))
      }
      start = -1
      inWord = false
    }

    for (index in units.indices) {
      val unit = units[index]
      val codePoint = unit.codePointAt(0)
      when {
        isSpace(codePoint) -> close(index)

        start >= 0 && joinsPrevious(codePoint, units.getOrNull(index - 1)) -> Unit

        isWordCodePoint(codePoint) -> {
          if (!inWord) {
            close(index)
            start = index
            inWord = true
          }
        }

        inWord && isInnerPunctuation(codePoint) && units.getOrNull(index + 1)?.let {
          isWordCodePoint(it.codePointAt(0))
        } == true -> Unit

        else -> {
          close(index)
          start = index
        }
      }
    }

    close(units.size)
    return groups
  }

  fun diff(old: List<ContentGroup>, new: List<ContentGroup>): List<GroupEdit> {
    if (old.isEmpty() && new.isEmpty()) {
      return emptyList()
    }

    if (old.size.toLong() * new.size.toLong() > MAX_DIFF_CELLS) {
      return listOf(GroupEdit.Replace(old.indices.toList(), new.indices.toList()))
    }

    val lengths = Array(old.size + 1) { IntArray(new.size + 1) }
    for (i in old.indices.reversed()) {
      for (j in new.indices.reversed()) {
        lengths[i][j] = if (old[i].text == new[j].text) {
          lengths[i + 1][j + 1] + 1
        } else {
          maxOf(lengths[i + 1][j], lengths[i][j + 1])
        }
      }
    }

    val edits = ArrayList<GroupEdit>()
    val removed = ArrayList<Int>()
    val inserted = ArrayList<Int>()

    fun flush() {
      if (removed.isNotEmpty() || inserted.isNotEmpty()) {
        edits.add(GroupEdit.Replace(removed.toList(), inserted.toList()))
        removed.clear()
        inserted.clear()
      }
    }

    var i = 0
    var j = 0
    while (i < old.size && j < new.size) {
      when {
        old[i].text == new[j].text -> {
          flush()
          edits.add(GroupEdit.Keep(i, j))
          i++
          j++
        }

        lengths[i + 1][j] >= lengths[i][j + 1] -> removed.add(i++)
        else -> inserted.add(j++)
      }
    }

    while (i < old.size) removed.add(i++)
    while (j < new.size) inserted.add(j++)
    flush()
    return edits
  }

  // Pairs the units of two corresponding groups when they clearly derive from one another
  // (`Hello → Hallo`, `Send → Sent`): returns, for each new unit, the index of the old unit it
  // continues, or -1 when it arrives fresh. Returns null when the pair shares too little to be
  // a meaningful morph, in which case the groups should simply replace one another.
  fun morph(old: List<String>, new: List<String>): IntArray? {
    if (old.isEmpty() || new.isEmpty()) {
      return null
    }

    var prefix = 0
    val limit = minOf(old.size, new.size)
    while (prefix < limit && old[prefix] == new[prefix]) {
      prefix++
    }

    var suffix = 0
    while (
      suffix < limit - prefix &&
      old[old.size - 1 - suffix] == new[new.size - 1 - suffix]
    ) {
      suffix++
    }

    val shared = prefix + suffix
    if (shared == 0 || shared * 2f / (old.size + new.size) < MORPH_SIMILARITY) {
      return null
    }

    return IntArray(new.size) { index ->
      when {
        index < prefix -> index
        index >= new.size - suffix -> old.size - (new.size - index)
        else -> -1
      }
    }
  }

  // For each old unit, the new unit it may stay on screen as, or -1 when it has to be replaced.
  // Only units of the same word, or of a word that clearly derives from it, qualify, so a letter
  // never stays put just because an unrelated word happens to share it.
  fun continuity(old: List<String>, new: List<String>): IntArray {
    val result = IntArray(old.size) { -1 }
    val oldGroups = split(old)
    val newGroups = split(new)

    for (edit in diff(oldGroups, newGroups)) {
      when (edit) {
        is GroupEdit.Keep -> {
          val from = oldGroups[edit.old]
          val to = newGroups[edit.new]
          for (offset in 0 until from.end - from.start) {
            result[from.start + offset] = to.start + offset
          }
        }

        is GroupEdit.Replace -> {
          for (pair in 0 until minOf(edit.old.size, edit.new.size)) {
            val from = oldGroups[edit.old[pair]]
            val to = newGroups[edit.new[pair]]
            val morph = morph(old.subList(from.start, from.end), new.subList(to.start, to.end))
              ?: continue
            morph.forEachIndexed { offset, source ->
              if (source >= 0) result[from.start + source] = to.start + offset
            }
          }
        }
      }
    }

    return result
  }

  fun isSpace(unit: String): Boolean = unit.isNotEmpty() && isSpace(unit.codePointAt(0))

  fun isSpace(codePoint: Int): Boolean =
    Character.isWhitespace(codePoint) || Character.isSpaceChar(codePoint)

  private fun isWordCodePoint(codePoint: Int): Boolean =
    Character.isLetterOrDigit(codePoint) || isMark(codePoint)

  private fun isMark(codePoint: Int): Boolean = when (Character.getType(codePoint)) {
    Character.NON_SPACING_MARK.toInt(),
    Character.COMBINING_SPACING_MARK.toInt(),
    Character.ENCLOSING_MARK.toInt() -> true
    else -> false
  }

  // Marks, variation selectors, skin-tone modifiers and joiners belong to whatever precedes them,
  // so an accented letter or an emoji sequence is never split across groups.
  private fun joinsPrevious(codePoint: Int, previous: String?): Boolean =
    isMark(codePoint) ||
      codePoint == ZERO_WIDTH_JOINER ||
      codePoint in 0x1F3FB..0x1F3FF ||
      previous?.codePointAt(0) == ZERO_WIDTH_JOINER

  // Apostrophes and hyphens between letters keep `don't` and `well-known` as single words.
  private fun isInnerPunctuation(codePoint: Int): Boolean =
    codePoint == '\''.code || codePoint == '’'.code || codePoint == '-'.code || codePoint == '‑'.code
}
