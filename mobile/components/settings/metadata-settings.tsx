import { Button } from '@/components/ui/button';
import { Input } from '@/components/ui/input';
import { Text } from '@/components/ui/text';
import { validateMDBListKey, validateTMDBToken } from '@/lib/metadata-api';
import { readMetadataSettings, saveMetadataSettings, useMetadataSettings } from '@/lib/metadata-settings';
import { useRef, useState } from 'react';
import { Host, Switch } from '@expo/ui';
import { useQueryClient } from '@tanstack/react-query';
import { useColorScheme } from 'nativewind';
import { THEME } from '@/lib/theme';
import { Keyboard, View } from 'react-native';
import { isStoreBuild } from '@/lib/distribution';

type Action = 'source' | 'addon' | 'tmdb' | 'mdblist';
type Feedback = { action: Action; text: string; error?: boolean };

function CredentialField({ label, id, help, saved, busy, feedback, onSave, onRemove }: {
  label: string;
  id: string;
  help: string;
  saved: boolean;
  busy: boolean;
  feedback?: Feedback;
  onSave: (value: string) => Promise<boolean>;
  onRemove: () => Promise<boolean>;
}) {
  const [draft, setDraft] = useState('');
  const value = draft.trim();
  return (
    <View className="gap-2">
      <Text className="font-nav-medium">{label}</Text>
      <Text variant="muted">{help}</Text>
      <Input
        testID={`metadata-${id}-input`}
        accessibilityLabel={label}
        placeholder={saved ? 'Replace saved credential' : label}
        secureTextEntry
        autoCapitalize="none"
        autoCorrect={false}
        autoComplete="off"
        textContentType="none"
        spellCheck={false}
        editable={!busy}
        value={draft}
        onChangeText={setDraft}
      />
      <View className="flex-row flex-wrap gap-2">
        <Button testID={`metadata-${id}-save`} variant="secondary" disabled={busy || !value} onPress={async () => {
          if (await onSave(value)) {
            setDraft('');
            Keyboard.dismiss();
          }
        }}>
          <Text>{id === 'tmdb' ? 'Save TMDB token' : 'Save MDBList key'}</Text>
        </Button>
        {saved && <Button testID={`metadata-${id}-remove`} variant="ghost" disabled={busy} onPress={async () => {
          if (await onRemove()) setDraft('');
        }}><Text>{id === 'tmdb' ? 'Remove token' : 'Remove key'}</Text></Button>}
      </View>
      {feedback
        ? <Text selectable accessibilityLiveRegion="polite" variant="muted" className={feedback.error ? 'text-destructive' : undefined}>{feedback.text}</Text>
        : saved && <Text variant="muted">Saved on this device.</Text>}
    </View>
  );
}

export function MetadataSettings() {
  const settings = useMetadataSettings();
  const client = useQueryClient();
  const { colorScheme } = useColorScheme();
  const theme = THEME[colorScheme ?? 'light'];
  const [feedback, setFeedback] = useState<Feedback>();
  const [busy, setBusy] = useState(false);
  const inFlight = useRef(false);
  const update = async (action: Action, operation: () => Promise<void>, success: string) => {
    if (inFlight.current) return false;
    inFlight.current = true;
    setBusy(true);
    setFeedback({ action, text: 'Updating settings…' });
    try {
      await operation();
      if (action !== 'mdblist') {
        client.removeQueries({ queryKey: ['title-summary'] });
        void client.invalidateQueries({ queryKey: ['home-addon-catalogs'] });
      }
      setFeedback({ action, text: success });
      return true;
    } catch (error) {
      setFeedback({ action, text: error instanceof Error ? error.message : 'Could not update settings. Try again.', error: true });
      return false;
    } finally {
      inFlight.current = false;
      setBusy(false);
    }
  };

  return (
    <View className="gap-4 pt-4" testID="metadata-settings">
      <Text role="heading" className="text-lg font-nav-medium">Metadata</Text>
      {settings.status === 'loading' && <Text variant="muted">Loading metadata settings…</Text>}
      {settings.status === 'unavailable' && <View className="gap-2">
        <Text selectable variant="muted">Could not open secure storage for metadata settings.</Text>
        <Button variant="secondary" loading={busy} onPress={async () => {
          setBusy(true);
          await readMetadataSettings();
          setBusy(false);
        }}><Text>Try again</Text></Button>
      </View>}
      {settings.status === 'ready' && <>
        <View className="gap-2">
          <Text className="font-nav-medium">Metadata and discovery source</Text>
          <View className="flex-row flex-wrap gap-2">
            {(['cinemeta', 'tmdb'] as const).map(provider => {
              const label = provider === 'tmdb' ? 'TMDB' : 'Cinemeta';
              const selected = settings.provider === provider;
              return <Button
                key={provider}
                testID={`metadata-source-${provider}`}
                variant={selected ? 'secondary' : 'outline'}
                androidFeedback="scale"
                accessibilityState={{ selected }}
                accessibilityHint={provider === 'tmdb' && !settings.tmdbToken ? 'Save a TMDB token to enable this option' : undefined}
                disabled={busy || (provider === 'tmdb' && !settings.tmdbToken)}
                haptic="selection"
                onPress={() => { if (!selected) void update('source', () => saveMetadataSettings({ provider }), `Using ${label} for title metadata and discovery.`); }}
              ><Text>{label}</Text></Button>;
            })}
          </View>
          {feedback?.action === 'source' && <Text selectable accessibilityLiveRegion="polite" variant="muted" className={feedback.error ? 'text-destructive' : undefined}>{feedback.text}</Text>}
        </View>
        {/* The store build has no add-ons. */}
        {!isStoreBuild && <View className="gap-1">
          <Host matchContents={{ vertical: true }} colorScheme={colorScheme} seedColor={theme.primary}>
            <Switch label="Prefer add-on metadata" testID="metadata-prefer-addon"
              disabled={busy} value={settings.preferAddonMetadata}
              onValueChange={value => void update('addon', () => saveMetadataSettings({ preferAddonMetadata: value }), value ? 'Using add-on metadata when available.' : 'Using the selected metadata source.')} />
          </Host>
          <Text variant="muted">Use posters and title information from installed add-ons when available.</Text>
          {feedback?.action === 'addon' && <Text selectable accessibilityLiveRegion="polite" variant="muted" className={feedback.error ? 'text-destructive' : undefined}>{feedback.text}</Text>}
        </View>}
        <CredentialField
          id="tmdb"
          label="TMDB API Read Access Token"
          help="Save a TMDB token to use its Home catalogs, title details and artwork."
          saved={!!settings.tmdbToken}
          busy={busy}
          feedback={feedback?.action === 'tmdb' ? feedback : undefined}
          onSave={value => update('tmdb', async () => {
            await validateTMDBToken(value);
            await saveMetadataSettings({ tmdbToken: value, provider: 'tmdb' });
          }, 'TMDB token saved. Using TMDB for title metadata and discovery.')}
          onRemove={() => update('tmdb', () => saveMetadataSettings({ tmdbToken: undefined }), 'TMDB token removed. Using Cinemeta for title metadata and discovery.')}
        />
        <CredentialField
          id="mdblist"
          label="MDBList API key"
          help="Add Rotten Tomatoes critic scores to movie and TV details."
          saved={!!settings.mdbListKey}
          busy={busy}
          feedback={feedback?.action === 'mdblist' ? feedback : undefined}
          onSave={value => update('mdblist', async () => {
            await validateMDBListKey(value);
            await saveMetadataSettings({ mdbListKey: value });
          }, 'MDBList key saved. Rotten Tomatoes scores appear when available.')}
          onRemove={() => update('mdblist', () => saveMetadataSettings({ mdbListKey: undefined }), 'MDBList key removed.')}
        />
      </>}
    </View>
  );
}
