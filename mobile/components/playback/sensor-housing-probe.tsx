import type { SensorHousingSide } from '@/lib/player-presentation';
import { SensorType, useAnimatedReaction, useAnimatedSensor } from 'react-native-reanimated';
import { scheduleOnRN } from 'react-native-worklets';

// Reanimated reports UIInterfaceOrientation with each iOS sensor event:
// 90 is landscapeRight (Home side on the right, so the housing is on the
// left) and 270 is landscapeLeft.
const HOUSING_LEFT = 90;
const HOUSING_RIGHT = 270;

/**
 * Reports which side of the landscape screen holds the Dynamic Island or
 * notch. iOS reports equal side insets, so JS cannot tell otherwise. Mount it
 * only while the player chrome is visible; it stops the sensor on unmount.
 */
export function SensorHousingProbe({ onChange }: { onChange: (side: SensorHousingSide) => void }) {
  const { sensor } = useAnimatedSensor(SensorType.GRAVITY, { interval: 500 });
  useAnimatedReaction(
    () => sensor.value.interfaceOrientation,
    (orientation, previous) => {
      if (orientation === previous) return;
      if (orientation === HOUSING_LEFT) scheduleOnRN(onChange, 'left');
      else if (orientation === HOUSING_RIGHT) scheduleOnRN(onChange, 'right');
    },
  );
  return null;
}
