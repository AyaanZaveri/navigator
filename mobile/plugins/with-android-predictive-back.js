const { withAppBuildGradle, withProjectBuildGradle } = require('expo/config-plugins');
const { mergeContents } = require('@expo/config-plugins/build/utils/generateCode');

const EXPO_DEPS_TAG = '// @generated navigator-predictive-back-expo';

module.exports = config => {
  config = withAppBuildGradle(config, config => {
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

  // Inline Expo modules compile inside :expo, so expose Material transitions there too.
  return withProjectBuildGradle(config, config => {
    if (!config.modResults.contents.includes(EXPO_DEPS_TAG)) {
      config.modResults.contents = `${config.modResults.contents.trimEnd()}\n\n${EXPO_DEPS_TAG}\nsubprojects { subproject ->\n  if (subproject.name == "expo") {\n    subproject.plugins.withId("com.android.library") {\n      subproject.dependencies {\n        implementation("androidx.transition:transition-ktx:1.7.0")\n        implementation("com.google.android.material:material:1.13.0")\n      }\n    }\n  }\n}\n`;
    }
    return config;
  });
};
