import assert from 'node:assert/strict';
import { test } from 'node:test';
import { NETWORK_MARKS } from '../assets/network-logos/marks.ts';
import { networkLogoFor, networkLogoXml } from '../lib/network-logos.ts';

test('major streaming and broadcast network names map to local vector marks', () => {
  const names = ['Netflix', 'Apple TV+', 'Apple TV', 'Amazon Prime Video', 'Prime Video', 'Hulu', 'Disney+', 'HBO', 'HBO Max', 'Max', 'Paramount+', 'Peacock', 'ABC', 'CBS', 'NBC', 'FOX', 'BBC One', 'AMC', 'FX', 'The CW', 'MTV', 'A&E', 'TNT', 'Cartoon Network', 'Adult Swim', 'PBS', 'Showtime', 'Starz'];
  for (const name of names) assert.ok(networkLogoFor(name), name);
  assert.equal(networkLogoFor('Amazon Prime Video'), networkLogoFor('Prime Video'));
  assert.notEqual(networkLogoFor('HBO'), networkLogoFor('HBO Max'));
  assert.notEqual(networkLogoFor('Max'), networkLogoFor('HBO Max'));
  assert.equal(networkLogoFor('Paramount Network'), undefined);
  assert.equal(networkLogoFor('An unknown network'), undefined);
  assert.equal(networkLogoFor('constructor'), undefined);
});

test('bundled marks are self-contained vectors with theme-controlled colors', () => {
  assert.ok(Object.keys(NETWORK_MARKS).length >= 30);
  for (const [name, mark] of Object.entries(NETWORK_MARKS)) {
    assert.ok(mark.aspect > 0 && Number.isFinite(mark.aspect), name);
    assert.match(mark.xml, /<svg viewBox=/);
    assert.doesNotMatch(mark.xml, /<(?:script|image|foreignObject)|(?:href|src)="https?:/i);
    const dark = networkLogoXml(mark, '#eeeeee', '#171717');
    const light = networkLogoXml(mark, '#171717', '#eeeeee');
    assert.ok(dark.includes('#eeeeee') && light.includes('#171717'), name);
    assert.doesNotMatch(dark, /__INK__|__SURFACE__/);
  }
});
