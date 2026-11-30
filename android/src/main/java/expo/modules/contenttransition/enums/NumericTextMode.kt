package expo.modules.contenttransition.enums

// Mirrors ios/Enums/NumericTextMode.swift. Anything but "native" falls back to the glyph engine.
internal enum class NumericTextMode {
  Custom,
  Native;

  companion object {
    fun fromProp(value: String?): NumericTextMode = if (value == "native") Native else Custom
  }
}
