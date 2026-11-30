import SwiftUI
import UIKit

/// Renders the value with SwiftUI's own `Text` + `.contentTransition(.numericText())`, hosted in
/// UIKit so it can sit in the same `ExpoView` as the glyph engine.
@MainActor
final class NativeNumericTextLabel: UIView {
  var onContentSizeChange: ((CGSize) -> Void)?

  private let model = NativeNumericTextModel()
  private let host: UIHostingController<NativeNumericTextContent>
  private var reportedSize: CGSize = .zero
  private var hasValue = false

  override init(frame: CGRect) {
    host = UIHostingController(rootView: NativeNumericTextContent(model: model))
    super.init(frame: frame)
    backgroundColor = .clear
    isUserInteractionEnabled = false
    clipsToBounds = false

    host.sizingOptions = []
    host.safeAreaRegions = []
    host.view.backgroundColor = .clear
    host.view.clipsToBounds = false
    host.view.isUserInteractionEnabled = false
    addSubview(host.view)
  }

  @available(*, unavailable)
  required init?(coder: NSCoder) {
    fatalError("init(coder:) has not been implemented")
  }

  override func layoutSubviews() {
    super.layoutSubviews()
    host.view.frame = bounds
  }

  override var intrinsicContentSize: CGSize { reportedSize }

  override func sizeThatFits(_ size: CGSize) -> CGSize { reportedSize }

  func update(
    text: String,
    font: UIFont,
    kerning: CGFloat,
    color: UIColor,
    alignment: NumericTextAlignment,
    direction: TransitionDirection,
    decimalSeparator: Character,
    animated: Bool,
    duration: Double?,
    bounce: Double?
  ) {
    if !model.font.isEqual(font) { model.font = font }
    if model.kerning != kerning { model.kerning = kerning }
    if !model.color.isEqual(color) { model.color = color }
    if model.alignment != alignment { model.alignment = alignment }

    if text != model.text {
      let countsDown = resolveCountsDown(
        from: model.text,
        to: text,
        direction: direction,
        decimalSeparator: decimalSeparator
      )
      if model.countsDown != countsDown { model.countsDown = countsDown }

      if animated, hasValue {
        withAnimation(Self.animation(duration: duration, bounce: bounce)) {
          model.text = text
        }
      } else {
        model.text = text
      }
    }

    hasValue = true
    reportContentSize(text: text, font: font, kerning: kerning)
  }

  private func resolveCountsDown(
    from previous: String,
    to next: String,
    direction: TransitionDirection,
    decimalSeparator: Character
  ) -> Bool {
    switch direction {
    case .up: return false
    case .down: return true
    case .auto:
      let old = GlyphSlots.numericValue(previous, decimalSeparator: decimalSeparator)
      let new = GlyphSlots.numericValue(next, decimalSeparator: decimalSeparator)
      if let old, let new, old != new {
        return new < old
      }

      return model.countsDown
    }
  }

  private func reportContentSize(text: String, font: UIFont, kerning: CGFloat) {
    let measured = (text as NSString).size(withAttributes: [.font: font, .kern: kerning])
    let size = CGSize(width: ceil(measured.width), height: ceil(max(measured.height, font.lineHeight)))
    guard size != reportedSize else { return }
    reportedSize = size
    invalidateIntrinsicContentSize()
    onContentSizeChange?(size)
  }

  /// Unset `duration`/`bounce` fall back to SwiftUI's `.smooth` spring (0.5s, no bounce).
  private static func animation(duration: Double?, bounce: Double?) -> Animation {
    let response = min(max(duration ?? Defaults.duration, 0.05), 10)
    let bounce = min(max(bounce ?? Defaults.bounce, 0), 0.95)
    return .spring(response: response, dampingFraction: 1 - bounce)
  }

  private enum Defaults {
    static let duration: Double = 0.5
    static let bounce: Double = 0
  }
}

@MainActor
final class NativeNumericTextModel: ObservableObject {
  @Published var text: String = ""
  @Published var font: UIFont = .systemFont(ofSize: 17)
  @Published var kerning: CGFloat = 0
  @Published var color: UIColor = .label
  @Published var alignment: NumericTextAlignment = .leading
  @Published var countsDown = false
}

struct NativeNumericTextContent: View {
  @ObservedObject var model: NativeNumericTextModel

  var body: some View {
    Text(model.text)
      .font(Font(model.font as CTFont))
      .kerning(model.kerning)
      .foregroundColor(Color(model.color))
      .lineLimit(1)
      .fixedSize()
      .contentTransition(.numericText(countsDown: model.countsDown))
      .frame(maxWidth: .infinity, maxHeight: .infinity, alignment: frameAlignment)
  }

  private var frameAlignment: Alignment {
    switch model.alignment {
    case .leading: return .leading
    case .center: return .center
    case .trailing: return .trailing
    }
  }
}
