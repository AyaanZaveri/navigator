const assert = require('node:assert/strict');
const { load, hooks } = require('./test-support/react-hooks.cjs');

// A pressed library chip shows as current at once, before its page loads.
let pathname = '/library/movies';
const state = hooks();
const { LibraryChips } = load('components/library-chips.tsx', {
  react: state.react,
  'react/jsx-runtime': state.jsx,
  'next/link': { __esModule: true, default: 'a' },
  'next/navigation': { usePathname: () => pathname, useRouter: () => ({ refresh() {} }) },
  '@/components/ui/button': { Button: 'button' },
});
const links = [{ name: 'Movies', href: '/library/movies' }, { name: 'Shows', href: '/library/shows' }];
const find = (node, test, found = []) => {
  if (Array.isArray(node)) node.forEach(child => find(child, test, found));
  else if (node && typeof node === 'object') { if (test(node)) found.push(node); find(node.props?.children, test, found); }
  return found;
};
const chips = () => find(state.render(LibraryChips, { links }), node => node.type === 'a');
const current = () => chips().filter(chip => chip.props['aria-current'] === 'page').map(chip => chip.props.href);

assert.deepEqual(current(), ['/library/movies']);

// A modified click opens a new tab, so this page keeps its chip.
chips()[1].props.onClick({ button: 0, metaKey: true });
assert.deepEqual(current(), ['/library/movies']);

chips()[1].props.onClick({ button: 0 });
assert.deepEqual(current(), ['/library/shows'], 'the pressed chip shows at once');

// Back to the earlier page: the press no longer applies.
pathname = '/library/shows';
assert.deepEqual(current(), ['/library/shows']);
pathname = '/library/movies';
assert.deepEqual(current(), ['/library/movies']);

console.log('library chips: ok');
