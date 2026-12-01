import { createStoredPreference, type PreferenceStorage } from './stored-preference';

export type AppearancePreference = 'system' | 'light' | 'dark';

export function createAppearancePreference(
  storage: PreferenceStorage,
  applyAppearance: (value: AppearancePreference) => void,
) {
  const preference = createStoredPreference<AppearancePreference>(
    storage, 'navigator.appearance', 'system',
    value => value === 'system' || value === 'light' || value === 'dark' ? value : undefined,
    value => value,
  );
  return {
    getSnapshot: preference.getSnapshot,
    subscribe: preference.subscribe,
    async hydrate() {
      await preference.hydrate();
      applyAppearance(preference.getSnapshot());
    },
    setAppearance(value: AppearancePreference) {
      const write = preference.set(value);
      applyAppearance(value);
      return write;
    },
  };
}
