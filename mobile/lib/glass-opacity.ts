/** Never create native glass before the ancestor transition has settled.
 * Once installed, retain its host while clearing the material for an exit. */
export function glassSurfacePhase(ready: boolean, mounted: boolean): 'fallback' | 'native' | 'retiring' {
  return ready ? 'native' : mounted ? 'retiring' : 'fallback';
}
