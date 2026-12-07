const { createHash } = require('node:crypto');
const { readFileSync, writeFileSync } = require('node:fs');
const { dirname, join } = require('node:path');

// Reanimated 4.3.1 hands a settled animated style back to React from a JS
// interval. The native registry deletes the style two seconds after its last
// write, inside that same JS call and before it collects the settled styles.
// If the JS thread is busy for that whole window, React never receives the
// final value, and its next commit restores the first rendered value. For
// example, a launch fade from opacity 0 to 1 returns to 0.
//
// Keep each settled style until JS has received it, then for one more second
// so that React can commit it. Upstream fixed this in Reanimated 4.7.2
// (software-mansion/react-native-reanimated#10874), which requires React
// Native 0.86 or later.
const version = '4.3.1';
const marker = 'navigatorReportedTimestampMap_';
const hash = source => createHash('sha256').update(source).digest('hex');

const files = {
  'Common/cpp/reanimated/Fabric/updates/AnimatedPropsRegistry.h': {
    originalHash: '816dbc7ea96416f3cd34c51c47687642294491c9a439e9203a41a55439022c5b',
    patchedHash: '88f166e580abb893a35da831aa0481a25b39b3928428904caf96b81e49a4d509',
    edits: [
      [
        '  /// Also removes updates older than `cleanupTimestamp` from the registry.\n',
        '  /// Also removes updates that this method returned more than\n' +
        '  /// `timestamp - cleanupTimestamp` ago. Navigator never removes a settled\n' +
        '  /// update that JS has not received.\n',
      ],
      [
        '  std::unordered_map<Tag, double> timestampMap_; // viewTag -> timestamp, protected by `mutex_`\n',
        '  std::unordered_map<Tag, double> timestampMap_; // viewTag -> timestamp, protected by `mutex_`\n' +
        '  // viewTag -> time JS first received the current settled update, protected by `mutex_`\n' +
        '  std::unordered_map<Tag, double> navigatorReportedTimestampMap_;\n',
      ],
    ],
  },
  'Common/cpp/reanimated/Fabric/updates/AnimatedPropsRegistry.cpp': {
    originalHash: '2380e410cf67adebbe4d7541b062273a2dd61d3b7dbe98e3d4c2d181240146cc',
    patchedHash: '387e9882be2242c5c4767a816125a84bee7b40e29d545750a6488c6fade70679',
    edits: [
      [
        '      timestampMap_[shadowNode->getTag()] = timestamp;\n',
        '      timestampMap_[shadowNode->getTag()] = timestamp;\n' +
        '      // A new value must reach JS again before it can be removed.\n' +
        '      navigatorReportedTimestampMap_.erase(shadowNode->getTag());\n',
      ],
      [
        '  std::lock_guard<std::mutex> lock{mutex_};\n' +
        '  removeUpdatesOlderThanTimestamp(cleanupTimestamp);\n',
        '  std::lock_guard<std::mutex> lock{mutex_};\n' +
        '  // The caller passes `now - threshold` and `now - 2 * threshold`. Give\n' +
        '  // React one threshold after JS first receives an update to commit it.\n' +
        '  const double gracePeriod = timestamp - cleanupTimestamp;\n' +
        '  const double now = timestamp + gracePeriod;\n' +
        '  removeUpdatesOlderThanTimestamp(timestamp);\n',
      ],
      [
        '    if (it != timestampMap_.end() && it->second < timestamp) {\n' +
        '      updates.emplace_back(viewTag, std::cref(pair.second));\n' +
        '    }\n',
        '    if (it != timestampMap_.end() && it->second < timestamp) {\n' +
        '      updates.emplace_back(viewTag, std::cref(pair.second));\n' +
        '      navigatorReportedTimestampMap_.try_emplace(viewTag, now);\n' +
        '    }\n',
      ],
      [
        'void AnimatedPropsRegistry::removeUpdatesOlderThanTimestamp(const double timestamp) {\n' +
        '  for (auto it = timestampMap_.begin(); it != timestampMap_.end();) {\n' +
        '    const auto viewTag = it->first;\n' +
        '    const auto viewTimestamp = it->second;\n' +
        '    if (viewTimestamp < timestamp) {\n' +
        '      it = timestampMap_.erase(it);\n' +
        '      updatesRegistry_.erase(viewTag);\n' +
        '    } else {\n',
        'void AnimatedPropsRegistry::removeUpdatesOlderThanTimestamp(const double timestamp) {\n' +
        '  // Remove only updates that JS received before `timestamp`. An update\n' +
        '  // that JS never received stays, however long the JS thread was busy.\n' +
        '  for (auto it = navigatorReportedTimestampMap_.begin(); it != navigatorReportedTimestampMap_.end();) {\n' +
        '    const auto viewTag = it->first;\n' +
        '    const auto reportedTimestamp = it->second;\n' +
        '    if (reportedTimestamp < timestamp) {\n' +
        '      it = navigatorReportedTimestampMap_.erase(it);\n' +
        '      timestampMap_.erase(viewTag);\n' +
        '      updatesRegistry_.erase(viewTag);\n' +
        '    } else {\n',
      ],
      [
        '  updatesRegistry_.erase(tag);\n' +
        '  timestampMap_.erase(tag);\n' +
        '}\n',
        '  updatesRegistry_.erase(tag);\n' +
        '  timestampMap_.erase(tag);\n' +
        '  navigatorReportedTimestampMap_.erase(tag);\n' +
        '}\n',
      ],
    ],
  },
};

function patchSource(path, source) {
  const { originalHash, edits } = files[path];
  if (hash(source) !== originalHash) throw new Error(`Unexpected Reanimated ${path}; review the settled props patch before upgrading.`);
  for (const [before, after] of edits) {
    if (source.split(before).length !== 2) throw new Error(`Unexpected Reanimated ${path} patch anchor: ${before.slice(0, 80)}`);
    source = source.replace(before, after);
  }
  return source;
}

function patch(root) {
  if (JSON.parse(readFileSync(join(root, 'package.json'), 'utf8')).version !== version) {
    throw new Error('Reanimated settled props patch requires version ' + version);
  }
  for (const [path, { patchedHash }] of Object.entries(files)) {
    const file = join(root, path);
    const source = readFileSync(file, 'utf8');
    if (source.includes(marker)) {
      if (hash(source) !== patchedHash) throw new Error(`Unexpected previously patched Reanimated ${path}`);
      continue;
    }
    const patched = patchSource(path, source);
    if (hash(patched) !== patchedHash) throw new Error(`Reanimated ${path} patched hash mismatch`);
    writeFileSync(file, patched);
  }
}

if (require.main === module) patch(dirname(require.resolve('react-native-reanimated/package.json')));
module.exports = { patch, patchSource, files, marker, version, hash };
