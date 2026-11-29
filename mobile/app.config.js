module.exports = ({ config }) => {
  const watchedDirectories = ['native/predictive-back'];
  config.plugins = [...(config.plugins ?? []), './plugins/with-android-predictive-back'];
  if (process.env.NAVIGATOR_IOS_AETHER === '1') {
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
