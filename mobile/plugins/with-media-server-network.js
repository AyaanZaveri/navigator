// Lets the app reach media servers over plain HTTP, such as a Jellyfin
// server at http://192.168.1.20:8096 or http://media.example.com:8096.
// Swiftfin and Streamyfin ship the same settings.
const { mkdirSync, writeFileSync } = require('node:fs');
const { join } = require('node:path');
const { AndroidConfig, withAndroidManifest, withDangerousMod, withInfoPlist } = require('expo/config-plugins');

const resource = 'media_server_network_security';
const localNetworkUsage = 'Navigator connects to media servers on your local network, such as your Jellyfin server.';

// Android: allow cleartext for every host, with the system trust store for HTTPS.
// A network security config outlasts `usesCleartextTraffic`, which newer
// target SDKs ignore.
const networkPolicy = `<?xml version="1.0" encoding="utf-8"?>
<network-security-config>
  <base-config cleartextTrafficPermitted="true">
    <trust-anchors>
      <certificates src="system" />
    </trust-anchors>
  </base-config>
</network-security-config>
`;

/** iOS ignores NSAllowsArbitraryLoads when NSAllowsLocalNetworking or
 * NSAllowsArbitraryLoadsForMedia is also present, so this replaces the
 * template's dictionary instead of adding to it. URLSession (Aether and
 * fetch) needs the app-wide key. The media-only key covers AVFoundation only. */
function mediaServerTransportSecurity() {
  return { NSAllowsArbitraryLoads: true };
}

function withMediaServerNetwork(config) {
  config = withInfoPlist(config, config => {
    config.modResults.NSAppTransportSecurity = mediaServerTransportSecurity();
    // A connection to a LAN address shows the local network prompt with this text.
    config.modResults.NSLocalNetworkUsageDescription = localNetworkUsage;
    return config;
  });
  config = withAndroidManifest(config, config => {
    const application = AndroidConfig.Manifest.getMainApplicationOrThrow(config.modResults);
    application.$['android:networkSecurityConfig'] = `@xml/${resource}`;
    return config;
  });
  // The playback fixture plugin runs after this one in fixture builds and
  // replaces both settings with its own local-only policy.
  return withDangerousMod(config, ['android', config => {
    const directory = join(config.modRequest.platformProjectRoot, 'app', 'src', 'main', 'res', 'xml');
    mkdirSync(directory, { recursive: true });
    writeFileSync(join(directory, `${resource}.xml`), networkPolicy);
    return config;
  }]);
}

module.exports = withMediaServerNetwork;
module.exports.mediaServerTransportSecurity = mediaServerTransportSecurity;
module.exports.networkPolicy = networkPolicy;
module.exports.localNetworkUsage = localNetworkUsage;
