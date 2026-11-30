import Foundation

enum NumericTextMode: String {
  case custom
  case native

  init(propValue: String?) {
    self = propValue == "native" ? .native : .custom
  }
}
