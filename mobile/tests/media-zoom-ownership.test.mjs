import assert from 'node:assert/strict';
import { test } from 'node:test';
import { createZoomOwnership } from '../lib/media-zoom-ownership.ts';

test('nested title zooms restore the previous source after each pop', () => {
  const raised = [];
  const stack = createZoomOwnership(layer => raised.push(layer?.card));
  stack.activate({ card: 'home', sections: ['home-rail'] });
  const releaseHome = stack.capture();
  stack.activate({ card: 'related', sections: ['more-like-this'] });
  const releaseRelated = stack.capture();
  releaseRelated();
  releaseHome();
  assert.deepEqual(raised, ['home', 'related', 'home', undefined]);
});

test('a menu action without a new zoom does not claim the parent source', () => {
  const raised = [];
  const stack = createZoomOwnership(layer => raised.push(layer?.card));
  stack.activate({ card: 'home', sections: [] });
  const releaseHome = stack.capture();
  const releaseMenuRoute = stack.capture();
  releaseMenuRoute();
  assert.deepEqual(raised, ['home']);
  releaseHome();
  assert.deepEqual(raised, ['home', undefined]);
});

test('unmounted source cells cannot leave stale ownership behind', () => {
  const raised = [];
  const stack = createZoomOwnership(layer => raised.push(layer?.card));
  stack.activate({ card: 'first', sections: [] });
  const releaseFirst = stack.capture();
  stack.activate({ card: 'second', sections: [] });
  const releaseSecond = stack.capture();
  stack.releaseCard('first');
  releaseFirst();
  releaseSecond();
  assert.deepEqual(raised, ['first', 'second', undefined]);
});
