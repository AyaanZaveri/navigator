import { createStoredPreference, type PreferenceStorage } from './stored-preference';

export function createHapticPreference(storage: PreferenceStorage) {
  const preference = createStoredPreference(
    storage, 'navigator.haptics.enabled', true,
    value => value === '1' ? true : value === '0' ? false : undefined,
    value => value ? '1' : '0',
  );
  return { ...preference, setEnabled: preference.set };
}
