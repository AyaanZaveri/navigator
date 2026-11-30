const { withAppBuildGradle } = require('expo/config-plugins');
const { mergeContents } = require('@expo/config-plugins/build/utils/generateCode');

module.exports = config => withAppBuildGradle(config, config => {
  const { contents } = mergeContents({
    src: config.modResults.contents,
    tag: 'navigator-predictive-back',
    // Match the transition libraries shipped by react-native-screens 4.26.
    newSrc: [
      '    implementation("androidx.activity:activity:1.8.2")',
      '    implementation("androidx.transition:transition-ktx:1.7.0")',
      '    implementation("com.google.android.material:material:1.13.0")',
    ].join('\n'),
    anchor: /^dependencies\s*\{$/m,
    offset: 1,
    comment: '//',
  });
  config.modResults.contents = contents;
  return config;
});
