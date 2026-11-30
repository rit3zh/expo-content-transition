const { withPodfile } = require('expo/config-plugins');
const { mergeContents } = require('@expo/config-plugins/build/utils/generateCode');

/**
 * Raises every Pods target (including resource-bundle targets such as RNSVG-RNSVGFilters, which
 * `react_native_post_install` leaves alone) to at least the app's deployment target. Newer Xcode
 * versions refuse to build targets below iOS 15.
 */
const withPodsDeploymentTarget = (config, { minimum = '16.4' } = {}) =>
  withPodfile(config, (config) => {
    config.modResults.contents = mergeContents({
      tag: 'pods-deployment-target',
      src: config.modResults.contents,
      newSrc: [
        '    installer.pods_project.targets.each do |target|',
        '      target.build_configurations.each do |build_config|',
        "        current = build_config.build_settings['IPHONEOS_DEPLOYMENT_TARGET']",
        `        if current.nil? || Gem::Version.new(current) < Gem::Version.new('${minimum}')`,
        `          build_config.build_settings['IPHONEOS_DEPLOYMENT_TARGET'] = '${minimum}'`,
        '        end',
        '      end',
        '    end',
      ].join('\n'),
      anchor: /react_native_post_install\(/,
      offset: 0,
      comment: '#',
    }).contents;
    return config;
  });

module.exports = withPodsDeploymentTarget;
