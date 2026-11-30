package expo.modules.contenttransition.records

// A word or standalone symbol, spanning the units [start, end) of its line.
internal data class ContentGroup(val text: String, val start: Int, val end: Int)

internal sealed interface GroupEdit {
  data class Keep(val old: Int, val new: Int) : GroupEdit

  data class Replace(val old: List<Int>, val new: List<Int>) : GroupEdit
}
