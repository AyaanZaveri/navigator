import { appOrientationFor } from '@/lib/app-orientation-policy';
import { Dimensions, Platform } from 'react-native';

const screen = Dimensions.get('screen');
export const appOrientation = appOrientationFor(Platform.OS, Platform.OS === 'ios' && Platform.isPad, Math.min(screen.width, screen.height));

/** The same rule for native tab screens, which name orientations differently
 * and otherwise fall back to every orientation in Info.plist. */
export const tabsOrientation = appOrientation === 'portrait_up' ? 'portraitUp' as const : 'inherit' as const;
