module.exports = ({ config }) => {
  const watchedDirectories = ['native/predictive-back', 'native/artwork'];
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

  return config;
};
