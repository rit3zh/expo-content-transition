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
  private var pendingShift: PendingShift?
  private var shiftAnimator: UIViewPropertyAnimator?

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
    // `bounds`/`center` instead of `frame`: the host may carry a compensating transform.
    host.view.bounds = CGRect(origin: .zero, size: bounds.size)
    host.view.center = CGPoint(x: bounds.midX, y: bounds.midY)
    compensateAnchorShiftIfNeeded()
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
    let alignmentChanged = model.alignment != alignment
    if alignmentChanged { model.alignment = alignment }

    if text != model.text {
      let countsDown = resolveCountsDown(
        from: model.text,
        to: text,
        direction: direction,
        decimalSeparator: decimalSeparator
      )
      if model.countsDown != countsDown { model.countsDown = countsDown }

      if animated, hasValue {
        // Snapshot where the text sits *before* React Native re-lays this view out.
        pendingShift = alignmentChanged ? nil : anchorPoint().map {
          PendingShift(
            anchor: $0,
            size: bounds.size,
            alignment: alignment,
            createdAt: CACurrentMediaTime(),
            duration: duration,
            bounce: bounce
          )
        }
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

  /// The reported size changes immediately, so React Native moves this view to its new layout
  /// position (e.g. re-centres it) a frame or two into the transition. SwiftUI only animates the
  /// text *inside* the host, so without this the outgoing text would jump with the frame. We keep
  /// the text's alignment anchor where it was on screen and spring it to its new position using
  /// the same spring as the content transition.
  private func compensateAnchorShiftIfNeeded() {
    guard let pending = pendingShift, bounds.size != pending.size else { return }
    pendingShift = nil

    let (response, damping) = Self.springParameters(duration: pending.duration, bounce: pending.bounce)
    guard
      pending.alignment == model.alignment,
      CACurrentMediaTime() - pending.createdAt < response,
      let anchor = anchorPoint()
    else { return }

    let dx = pending.anchor.x - anchor.x
    let dy = pending.anchor.y - anchor.y
    guard abs(dx) > 0.5 || abs(dy) > 0.5 else { return }

    // Stopping leaves the view at its in-flight value, so chained changes stay continuous.
    shiftAnimator?.stopAnimation(true)
    shiftAnimator = nil
    let inFlight = host.view.transform
    host.view.transform = CGAffineTransform(
      translationX: dx + inFlight.tx,
      y: dy + inFlight.ty
    )

    let stiffness = pow(2 * .pi / response, 2)
    let timing = UISpringTimingParameters(
      mass: 1,
      stiffness: stiffness,
      damping: 4 * .pi * damping / response,
      initialVelocity: .zero
    )
    let animator = UIViewPropertyAnimator(duration: response, timingParameters: timing)
    animator.addAnimations { [host] in
      host.view.transform = .identity
    }
    animator.addCompletion { [weak self] _ in
      self?.shiftAnimator = nil
    }
    animator.startAnimation()
    shiftAnimator = animator
  }

  /// The point the text is pinned to, in a space that ignores scrolling (the nearest scroll view's
  /// content space, or the window).
  private func anchorPoint() -> CGPoint? {
    guard let window else { return nil }
    let x: CGFloat
    switch model.alignment {
    case .leading: x = bounds.minX
    case .center: x = bounds.midX
    case .trailing: x = bounds.maxX
    }

    var space: UIView = window
    var ancestor = superview
    while let view = ancestor {
      if view is UIScrollView {
        space = view
        break
      }
      ancestor = view.superview
    }
    return convert(CGPoint(x: x, y: bounds.midY), to: space)
  }

  /// Unset `duration`/`bounce` fall back to SwiftUI's `.smooth` spring (0.5s, no bounce).
  private static func animation(duration: Double?, bounce: Double?) -> Animation {
    let (response, damping) = springParameters(duration: duration, bounce: bounce)
    return .spring(response: response, dampingFraction: damping)
  }

  private static func springParameters(duration: Double?, bounce: Double?) -> (response: Double, damping: Double) {
    let response = min(max(duration ?? Defaults.duration, 0.05), 10)
    let bounce = min(max(bounce ?? Defaults.bounce, 0), 0.95)
    return (response, 1 - bounce)
  }

  private struct PendingShift {
    let anchor: CGPoint
    let size: CGSize
    let alignment: NumericTextAlignment
    let createdAt: CFTimeInterval
    let duration: Double?
    let bounce: Double?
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
