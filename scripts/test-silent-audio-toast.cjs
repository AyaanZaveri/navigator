const assert = require('node:assert/strict');
const { load, hooks } = require('./test-support/react-hooks.cjs');

const { corsExtensionStore } = load('lib/media/cors-extension.ts');
const chrome = corsExtensionStore('Mozilla/5.0 (Macintosh; Intel Mac OS X 10_15_7) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/156.0.0.0 Safari/537.36');

function mount(store) {
  const host = hooks();
  const calls = [];
  const { SilentAudioToast } = load('components/silent-audio-toast.tsx', {
    react: host.react, 'react/jsx-runtime': host.jsx,
    'lucide-react': { X: 'X' }, 'next/image': { __esModule: true, default: 'Image' },
    '@/components/ui/button': { Button: 'Button' },
    '@/components/arc/floating-surface.module.css': { surface: 'surface' },
  });
  const props = { store, onRetry: () => calls.push('retry'), onEnableProxy: () => calls.push('proxy'), onClose: () => calls.push('close') };
  // ActionToast and its buttons have no hooks, so expanding them inline is safe.
  return { calls, render: () => expand(host.render(SilentAudioToast, props)) };
}
function expand(node) {
  if (Array.isArray(node)) return node.map(expand);
  if (!node || typeof node !== 'object') return node;
  if (typeof node.type === 'function') return expand(node.type(node.props));
  return { ...node, props: { ...node.props, children: expand(node.props?.children) } };
}
function find(node, predicate) {
  if (Array.isArray(node)) return node.flatMap(child => find(child, predicate));
  if (!node || typeof node !== 'object') return [];
  return [...(predicate(node) ? [node] : []), ...find(node.props?.children, predicate)];
}
const text = node => Array.isArray(node) ? node.map(text).join('') : node && typeof node === 'object' ? text(node.props?.children) : node == null || node === false ? '' : String(node);
const actions = tree => find(tree, node => node.type === 'Button' && node.props['aria-label'] !== 'Close');
const close = tree => find(tree, node => node.props?.['aria-label'] === 'Close')[0];
// The inline mark has no text, so the spaces around it collapse the way the browser shows them.
const description = tree => text(find(tree, node => node.type === 'p')[1]).replace(/\s+/g, ' ');

{
  // The extension is the main action, and the proxy is a quiet fallback.
  const toast = mount(chrome);
  let tree = toast.render();
  assert.equal(find(tree, node => node.props?.role === 'status').length, 1);
  assert.equal(description(tree), 'Add the free Allow CORS extension and turn it on from your toolbar');
  assert.doesNotMatch(description(tree), /\.$/, 'A one-sentence toast has no terminal period');
  const [extension, proxy] = actions(tree);
  assert.equal(extension.props.variant, 'default', 'The extension uses the primary button');
  assert.equal(proxy.props.variant, 'ghost');
  assert.equal(text(proxy), 'Use proxy instead');
  assert.match(extension.props.className, /\bh-8\b/, 'Toast buttons are compact');
  const link = find(extension, node => node.type === 'a')[0];
  assert.equal(link.props.href, chrome.url);
  assert.equal(link.props.target, '_blank');
  assert.equal(text(link), 'Add to Chrome');
  assert.equal(find(link, node => node.type === 'Image')[0].props.src, chrome.icon);

  // Once the store opens, the main action resumes playback.
  link.props.onClick();
  tree = toast.render();
  assert.equal(description(tree), 'Turn on Allow CORS from your toolbar to play the audio');
  const toolbarIcon = find(find(tree, node => node.type === 'p')[1], node => node.type === 'svg')[0];
  assert.ok(toolbarIcon, 'Show the toolbar mark people look for');
  assert.equal(toolbarIcon.props.fill, 'currentColor', 'The mark takes the text color');
  assert.equal(toolbarIcon.props['aria-hidden'], 'true', 'The name after the mark identifies it');
  const [retry, fallback] = actions(tree);
  assert.equal(text(retry), 'Try again');
  retry.props.onClick();
  fallback.props.onClick();
  close(tree).props.onClick();
  assert.deepEqual(toast.calls, ['retry', 'proxy', 'close']);
}
{
  // Browsers without the extension get the proxy as the only action.
  const toast = mount(undefined);
  const tree = toast.render();
  const [only, ...rest] = actions(tree);
  assert.equal(rest.length, 0);
  assert.equal(text(only), 'Enable proxy');
  assert.equal(only.props.variant, 'default');
  assert.equal(find(tree, node => node.type === 'a').length, 0);
}
{
  // The TMDB prompt uses the same toast.
  const host = hooks();
  const { TmdbSetupToast } = load('components/tmdb-setup-toast.tsx', {
    react: host.react, 'react/jsx-runtime': host.jsx,
    'lucide-react': { X: 'X' }, 'next/image': { __esModule: true, default: 'Image' },
    '@/components/ui/button': { Button: 'Button' },
    '@/components/arc/floating-surface.module.css': { surface: 'surface' },
  });
  let configured = 0;
  const tree = expand(host.render(TmdbSetupToast, { actionLabel: 'Configure TMDB', onAction: () => configured++, onClose() {} }));
  const [configure, ...rest] = actions(tree);
  assert.equal(rest.length, 0);
  assert.equal(text(configure), 'Configure TMDB');
  assert.match(configure.props.className, /\bh-8\b/);
  configure.props.onClick();
  assert.equal(configured, 1);
}
console.log('PASS: action toasts put the main action first, and the no-audio toast retries or falls back to the proxy');
