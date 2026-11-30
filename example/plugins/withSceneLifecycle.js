const { withAppDelegate, withInfoPlist } = require('expo/config-plugins');

/**
 * Adopts the UIKit scene-based life cycle, which apps built with the iOS 27 SDK are required to use
 * (otherwise launch fails with "UIScene life cycle is required for apps built with this SDK").
 *
 * - Declares a `UIApplicationSceneManifest` pointing at `SceneDelegate`.
 * - Stops the AppDelegate from creating its own window and instead starts React Native from the
 *   scene delegate, forwarding URL opens / user activities back to the AppDelegate's handlers.
 */

const WINDOW_BLOCK =
  /\n#if os\(iOS\) \|\| os\(tvOS\)\n\s*window = UIWindow\(frame: UIScreen\.main\.bounds\)\n\s*factory\.startReactNative\([\s\S]*?\)\n#endif\n/;

const SCENE_DELEGATE = `
// @generated withSceneLifecycle
class SceneDelegate: UIResponder, UIWindowSceneDelegate {
  var window: UIWindow?

  func scene(
    _ scene: UIScene,
    willConnectTo session: UISceneSession,
    options connectionOptions: UIScene.ConnectionOptions
  ) {
    guard let windowScene = scene as? UIWindowScene,
          let appDelegate = UIApplication.shared.delegate as? AppDelegate,
          let factory = appDelegate.reactNativeFactory else { return }

    let window = UIWindow(windowScene: windowScene)
    self.window = window
    appDelegate.window = window

    var launchOptions: [UIApplication.LaunchOptionsKey: Any] = [:]
    if let url = connectionOptions.urlContexts.first?.url {
      launchOptions[.url] = url
    }

    factory.startReactNative(
      withModuleName: "main",
      in: window,
      launchOptions: launchOptions)

    if let userActivity = connectionOptions.userActivities.first {
      self.scene(scene, continue: userActivity)
    }
  }

  func scene(_ scene: UIScene, openURLContexts URLContexts: Set<UIOpenURLContext>) {
    guard let context = URLContexts.first,
          let appDelegate = UIApplication.shared.delegate as? AppDelegate else { return }
    var options: [UIApplication.OpenURLOptionsKey: Any] = [:]
    if let sourceApplication = context.options.sourceApplication {
      options[.sourceApplication] = sourceApplication
    }
    if let annotation = context.options.annotation {
      options[.annotation] = annotation
    }
    _ = appDelegate.application(UIApplication.shared, open: context.url, options: options)
  }

  func scene(_ scene: UIScene, continue userActivity: NSUserActivity) {
    guard let appDelegate = UIApplication.shared.delegate as? AppDelegate else { return }
    _ = appDelegate.application(UIApplication.shared, continue: userActivity, restorationHandler: { _ in })
  }
}
`;

const withSceneManifest = (config) =>
  withInfoPlist(config, (config) => {
    config.modResults.UIApplicationSceneManifest = {
      UIApplicationSupportsMultipleScenes: false,
      UISceneConfigurations: {
        UIWindowSceneSessionRoleApplication: [
          {
            UISceneConfigurationName: 'Default Configuration',
            UISceneDelegateClassName: '$(PRODUCT_MODULE_NAME).SceneDelegate',
          },
        ],
      },
    };
    return config;
  });

const withSceneDelegate = (config) =>
  withAppDelegate(config, (config) => {
    if (config.modResults.language !== 'swift') {
      throw new Error('withSceneLifecycle only supports a Swift AppDelegate.');
    }
    let contents = config.modResults.contents;
    if (contents.includes('@generated withSceneLifecycle')) {
      return config;
    }
    if (!WINDOW_BLOCK.test(contents)) {
      throw new Error(
        'withSceneLifecycle: could not find the window setup block in AppDelegate.swift; the template may have changed.'
      );
    }
    contents = contents.replace(
      WINDOW_BLOCK,
      '\n    // Window and React Native startup happen in SceneDelegate (UIScene life cycle).\n'
    );
    config.modResults.contents = contents.trimEnd() + '\n' + SCENE_DELEGATE;
    return config;
  });

module.exports = (config) => withSceneDelegate(withSceneManifest(config));
