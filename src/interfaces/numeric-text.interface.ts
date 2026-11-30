import type { StyleProp, TextStyle, ViewStyle } from 'react-native';

import type { TNumericTextAlignment, TNumericTextMode } from '../types';
import type { INumericTextTransitionProps } from './numeric-text-transition.interface';
import type { INumericTextTypographyProps } from './numeric-text-typography.interface';

interface INumericText extends INumericTextTypographyProps, INumericTextTransitionProps {
  /**
   * The text to display. Only this crosses the bridge when the value changes — measuring, diffing
   * and animating all happen natively.
   */
  value: string | number;
  /**
   * Which renderer drives the transition.
   *
   * - `custom` — the glyph engine in this library. Every transition prop applies.
   * - `native` — SwiftUI's own `Text` with `.contentTransition(.numericText())`, for the exact
   *   system look. Only `direction`, `duration`, `bounce` and `animated` shape the motion;
   *   `enterScale`, `travel`, `blur`, `blurIntensity`, `maxBlurRadius` and `clip` are ignored.
   *   When `duration` and `bounce` are unset it uses SwiftUI's `.smooth` spring (500 ms, no
   *   bounce) rather than the custom defaults.
   *
   * On Android, which has no system equivalent, `native` is a reproduction of the SwiftUI
   * transition (per-glyph springs, ink-based roll and blur, word-aware pairing for text) under the
   * same prop rules. Web always uses `custom`.
   *
   * @default 'custom'
   */
  mode?: TNumericTextMode;
  /**
   * Horizontal alignment of the line inside the component's bounds. Also settable through
   * `style.textAlign`.
   *
   * @default 'start'
   */
  alignment?: TNumericTextAlignment;
  /**
   * The character separating the whole and fractional parts. Characters are aligned around it, so
   * `123.45 → 123.46` only animates the final digit.
   *
   * @default '.'
   */
  decimalSeparator?: string;
  /**
   * Accepts text style properties as well as layout ones. `fontFamily`, `fontSize`, `fontWeight`,
   * `fontStyle`, `letterSpacing`, `color`, `fontVariant` and `textAlign` are read off and applied
   * to the glyphs; everything else styles the view. An explicit prop wins over the same value set
   * through `style`.
   */
  style?: StyleProp<TextStyle>;
}

interface INativeNumericTextProps extends INumericTextTypographyProps {
  value: string;
  mode: TNumericTextMode | null;
  alignment: TNumericTextAlignment | null;
  decimalSeparator: string | null;
  direction: INumericText['direction'] | null;
  duration: number | null;
  bounce: number | null;
  enterScale: number | null;
  travel: number | null;
  blur: boolean | null;
  blurIntensity: number | null;
  maxBlurRadius: number | null;
  clip: boolean | null;
  animated: boolean | null;
  style?: ViewStyle;
}

export type { INumericText, INativeNumericTextProps };
