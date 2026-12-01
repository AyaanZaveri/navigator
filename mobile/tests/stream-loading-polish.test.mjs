import assert from 'node:assert/strict';
import { readFileSync } from 'node:fs';
import { test } from 'node:test';

const read = path => readFileSync(new URL(`../${path}`, import.meta.url), 'utf8');

test('the moving loading highlight is masked to text and stops when motion or focus is disabled', () => {
  const screen = read('components/details/stream-results-screen.tsx');
  const loading = screen.slice(screen.indexOf("const empty = emptyState.kind === 'loading'"), screen.indexOf('const listHeader'));
  assert.match(loading, /<ShimmerText[^>]*active=\{focused\}>Finding streams…<\/ShimmerText>/);
  const shimmer = read('components/ui/shimmer-text.tsx');
  assert.match(shimmer, /useReducedMotion\(\)/);
  assert.match(shimmer, /active && !reducedMotion && Platform.OS !== 'web'/);
  assert.match(shimmer, /<Text[^>]*accessibilityLiveRegion="polite"/);
  assert.match(shimmer, /<MaskedView[^>]*accessible=\{false\} accessibilityElementsHidden/);
  assert.match(shimmer, /maskElement=\{<Text/);
  assert.match(shimmer, /animationName: sweep/);
  assert.match(shimmer, /animationIterationCount: 'infinite'/);
  assert.match(shimmer, /translateX: '-100%'/);
  assert.match(shimmer, /translateX: '200%'/);
  assert.doesNotMatch(shimmer, /setInterval|setTimeout|useState|requestAnimationFrame/);
});

test('episode stream badges have less clearance and their star shares one fill and outline color', () => {
  const screen = read('components/details/stream-results-screen.tsx');
  assert.match(screen, /paddingBottom: movie \? 24 : 16, justifyContent: 'flex-end'/);
  assert.match(screen, /tabletDetailsGroup: \{ alignItems: 'center', width: '100%', gap: 8 \}/);
  const badges = read('components/details/title-metadata-badges.tsx');
  assert.match(badges, /<Icon as=\{Star\} size=\{12\} color=\{starColor\} fill=\{starColor\}/);
});
