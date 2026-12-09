/** Phones use the app in portrait only, as Netflix does; only the video
 * player turns to landscape. Tablets (iPad, or an Android screen whose
 * shortest side is at least 600 points) keep every orientation. */
export function appOrientationFor(platform: string, isPad: boolean, shortestSide: number): 'portrait_up' | 'default' {
  if (platform === 'ios') return isPad ? 'default' : 'portrait_up';
  if (platform === 'android') return shortestSide >= 600 ? 'default' : 'portrait_up';
  return 'default';
}
