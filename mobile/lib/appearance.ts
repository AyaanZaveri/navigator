import AsyncStorage from '@react-native-async-storage/async-storage';
import { colorScheme } from 'nativewind';
import { useSyncExternalStore } from 'react';
import { createAppearancePreference } from './appearance-preference';

const preference = createAppearancePreference(AsyncStorage, value => colorScheme.set(value));

export const initializeAppearancePreference = preference.hydrate;
export const setAppearancePreference = preference.setAppearance;

export function useAppearancePreference() {
  return useSyncExternalStore(preference.subscribe, preference.getSnapshot, preference.getSnapshot);
}
