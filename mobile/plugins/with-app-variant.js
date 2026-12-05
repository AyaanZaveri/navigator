const { AndroidConfig, withStringsXml } = require('expo/config-plugins');

/** Development builds install beside the production app (Expo app variants).
 * `name` stays "Navigator" so the generated iOS project and scheme keep their
 * names. Only the label on the device changes. */
const DEVELOPMENT = {
  label: 'Navigator Dev',
  id: 'app.navigator.mobile.dev',
  scheme: 'navigator-mobile-dev',
};

function withAndroidLabel(config, label) {
  return withStringsXml(config, mod => {
    mod.modResults = AndroidConfig.Strings.setStringItem(
      [AndroidConfig.Resources.buildResourceItem({ name: 'app_name', value: label })],
      mod.modResults,
    );
    return mod;
  });
}

function applyAppVariant(config, variant = process.env.APP_VARIANT) {
  if (variant === undefined || variant === '' || variant === 'production') return config;
  if (variant !== 'development') throw new Error(`Unknown APP_VARIANT "${variant}". Use "development" or leave it unset.`);
  config.scheme = DEVELOPMENT.scheme;
  config.ios = {
    ...config.ios,
    bundleIdentifier: DEVELOPMENT.id,
    infoPlist: { ...config.ios?.infoPlist, CFBundleDisplayName: DEVELOPMENT.label },
  };
  config.android = { ...config.android, package: DEVELOPMENT.id };
  return withAndroidLabel(config, DEVELOPMENT.label);
}

module.exports = { applyAppVariant, DEVELOPMENT };
