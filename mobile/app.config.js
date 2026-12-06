const { applyAppVariant } = require('./plugins/with-app-variant');

module.exports = ({ config }) => {
  // native/preview holds the seek bar preview module for both platforms.
  // native/season-menu holds the iOS season menu that opens below its label.
  const watchedDirectories = ['native/predictive-back', 'native/artwork', 'native/preview', 'native/season-menu'];
  config.plugins = [...(config.plugins ?? []), './plugins/with-android-predictive-back'];
  // Aether is the normal iOS playback engine. CI may explicitly opt out for AVPlayer comparisons.
  const aetherEnabled = process.env.NAVIGATOR_IOS_AETHER !== '0';
  config.extra = { ...config.extra, iosAetherEnabled: aetherEnabled };
  if (aetherEnabled) {
    config.ios = { ...config.ios, deploymentTarget: '18.0' };
    watchedDirectories.push('native/aether');
    config.plugins = [...(config.plugins ?? []), './plugins/with-aether-engine'];
  }
  config.experiments = { ...config.experiments, inlineModules: { watchedDirectories } };

  if (process.env.NAVIGATOR_ADAPTIVE_FIXTURES === '1') {
    config.extra = { ...config.extra, playbackAdaptiveFixtures: true };
    config.plugins = [...(config.plugins ?? []), './plugins/with-adaptive-fixtures'];
  }

  // APP_VARIANT=development gives the dev client its own ID, label and scheme.
  // Unset (CI tests and release builds) keeps the production identity.
  return applyAppVariant(config);
};
