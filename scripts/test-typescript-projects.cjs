const assert = require('node:assert/strict');
const fs = require('node:fs');
const os = require('node:os');
const path = require('node:path');
const ts = require('typescript');

// Resolve the web configuration in isolation, like a web-only checkout.
// A machine-wide Expo install must not hide a dependency on the mobile SDK.
const root = fs.mkdtempSync(path.join(os.tmpdir(), 'navigator-web-config-'));
try {
    const configPath = path.join(root, 'tsconfig.json');
    fs.copyFileSync('tsconfig.json', configPath);
    fs.mkdirSync(path.join(root, 'mobile'));
    fs.writeFileSync(path.join(root, 'next-env.d.ts'), '');
    fs.writeFileSync(path.join(root, 'mobile', 'app.tsx'), 'export {};');

    const config = ts.readConfigFile(configPath, ts.sys.readFile);
    assert.equal(config.error, undefined);
    const parsed = ts.parseJsonConfigFileContent(config.config, ts.sys, root, undefined, configPath);
    assert.deepEqual(parsed.errors.map(error => ts.flattenDiagnosticMessageText(error.messageText, '\n')), [],
        'The root TypeScript configuration resolves without any Expo installation');
    assert.equal(parsed.fileNames.some(file => file.startsWith(path.join(root, 'mobile') + path.sep)), false,
        'The web project excludes mobile source files');
    const mobile = ts.readConfigFile('mobile/tsconfig.json', ts.sys.readFile);
    assert.equal(mobile.error, undefined);
    assert.equal(mobile.config.extends, 'expo/tsconfig.base', 'Only the mobile project uses the Expo base configuration');
    console.log('PASS: independent web and Expo TypeScript projects');
} finally {
    fs.rmSync(root, { recursive: true, force: true });
}
