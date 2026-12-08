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
  return { calls, render: () => host.render(SilentAudioToast, props) };
}
function find(node, predicate) {
  if (Array.isArray(node)) return node.flatMap(child => find(child, predicate));
  if (!node || typeof node !== 'object') return [];
  return [...(predicate(node) ? [node] : []), ...find(node.props?.children, predicate)];
}
const text = node => Array.isArray(node) ? node.map(text).join('') : node && typeof node === 'object' ? text(node.props?.children) : node == null || node === false ? '' : String(node);
const buttons = tree => find(tree, node => node.type === 'Button' && node.props['aria-label'] !== 'Close');

{
  // The extension is the main action, and the proxy is a quiet fallback.
  const toast = mount(chrome);
  let tree = toast.render();
  assert.equal(find(tree, node => node.props?.role === 'status').length, 1);
  const [extension, proxy] = buttons(tree);
  assert.equal(extension.props.variant, undefined, 'The extension uses the primary button');
  assert.equal(proxy.props.variant, 'ghost');
  assert.equal(text(proxy), 'Use proxy instead');
  const link = find(extension, node => node.type === 'a')[0];
  assert.equal(link.props.href, chrome.url);
  assert.equal(link.props.target, '_blank');
  assert.equal(text(link), 'Add to Chrome');
  assert.equal(find(link, node => node.type === 'Image')[0].props.src, chrome.icon);

  // Once the store opens, the main action resumes playback.
  link.props.onClick();
  tree = toast.render();
  assert.match(text(tree), /from your toolbar, then try again/);
  const [retry] = buttons(tree);
  assert.equal(text(retry), 'Try again');
  retry.props.onClick();
  buttons(tree)[1].props.onClick();
  find(tree, node => node.props?.['aria-label'] === 'Close')[0].props.onClick();
  assert.deepEqual(toast.calls, ['retry', 'proxy', 'close']);
}
{
  // Browsers without the extension get the proxy as the only action.
  const toast = mount(undefined);
  const tree = toast.render();
  const actions = buttons(tree);
  assert.equal(actions.length, 1);
  assert.equal(text(actions[0]), 'Enable proxy');
  assert.equal(actions[0].props.variant, 'default');
  assert.equal(find(tree, node => node.type === 'a').length, 0);
}
console.log('PASS: silent audio toast puts the extension first, then retries or falls back to the proxy');
