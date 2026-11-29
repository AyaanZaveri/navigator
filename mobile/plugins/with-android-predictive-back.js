const { withAppBuildGradle } = require('expo/config-plugins');
const { mergeContents } = require('@expo/config-plugins/build/utils/generateCode');

module.exports = config => withAppBuildGradle(config, config => {
  const { contents } = mergeContents({
    src: config.modResults.contents,
    tag: 'navigator-predictive-back',
    // Keep the AndroidX dispatcher available for ordinary Back fallback.
    newSrc: '    implementation("androidx.activity:activity:1.8.2")',
    anchor: /^dependencies\s*\{$/m,
    offset: 1,
    comment: '//',
  });
  config.modResults.contents = contents;
  return config;
});
