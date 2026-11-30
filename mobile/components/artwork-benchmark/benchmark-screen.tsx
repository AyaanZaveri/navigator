import { ProgressiveArtwork } from '@/components/effects/progressive-artwork';
import { detailArtworkHeight, detailArtworkOverlap } from '@/lib/detail-presentation';
import { episodeCardLayout } from '@/lib/episode-card';
import { decodeEpisodeGlassInIdle, episodeGlassGeometry } from '@/lib/episode-glass';
import { heroLayout } from '@/lib/hero-presentation';
import { type ArtworkQuality, type EpisodeBlurPlacement } from '@/lib/progressive-artwork';
import { Directory, File, Paths } from 'expo-file-system';
import { useEffect, useRef, useState } from 'react';
import { PixelRatio, Platform, StyleSheet, Text, View, useWindowDimensions } from 'react-native';

const REPETITIONS = 5;
const RESULT_FILE = 'navigator-artwork-benchmark-result.json';
const MARKER = 'NAVIGATOR_ARTWORK_BENCHMARK:';

function fixtureBytes(value: string): Uint8Array {
  const alphabet = 'ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789+/';
  const bytes = new Uint8Array(Math.floor(value.length * 3 / 4) - (value.endsWith('==') ? 2 : value.endsWith('=') ? 1 : 0));
  for (let i = 0, offset = 0; i < value.length; i += 4) {
    const encoded = (alphabet.indexOf(value[i]) << 18) | (alphabet.indexOf(value[i + 1]) << 12) |
      (Math.max(0, alphabet.indexOf(value[i + 2])) << 6) | Math.max(0, alphabet.indexOf(value[i + 3]));
    bytes[offset++] = encoded >>> 16;
    if (offset < bytes.length) bytes[offset++] = encoded >>> 8;
    if (offset < bytes.length) bytes[offset++] = encoded;
  }
  return bytes;
}
type Engine = 'native' | 'current';
type Mode = 'current-cold' | 'native-cold' | 'native-cached';
type Profile = {
  id: 'episode' | 'resume' | 'detail' | 'carousel'; width: number; height: number;
  quality: ArtworkQuality; placement?: EpisodeBlurPlacement; imageHeight?: number;
  imageEnd?: number; contentStart?: number; contentPosition?: { top: string; left: string };
};
type NativeMetrics = { renderMs: number; cacheHit: boolean; width: number; height: number };
// Compact rows fit Android's accessibility tree without clipping or wrapping visible text.
type Row = [Profile['id'], Mode, number, number, number | null, number | null, boolean | null];
type Trial = { id: string; profile: Profile; mode: Mode; repetition: number; source: string; sampleUri: string; onResult: (row: Row) => void; onFailure: (message: string) => void };
type Report = { version: 1; status: 'completed'; platform: string; density: number; repetitions: number; profiles: Pick<Profile, 'id' | 'width' | 'height' | 'imageEnd'>[]; rows: Row[] } | { version: 1; status: 'failed'; platform: string; reason: string; rows: Row[] };

function profilesFor(width: number, height: number): Profile[] {
  const layout = episodeCardLayout(width, 1);
  const episodeHeight = layout.artworkHeight + layout.copyHeight;
  const roomy = width >= 720;
  return [
    { id: 'carousel', quality: 'carousel', width, height: Math.round(heroLayout(width, height, 0, 0).height - 4) },
    { id: 'detail', quality: 'full', width, height: Math.round(detailArtworkHeight(width, height, roomy, false) + detailArtworkOverlap(roomy, height) - 4), contentPosition: { top: '38%', left: '50%' } },
    { id: 'resume', quality: 'episode', placement: 'lower', width: layout.width, height: Math.round(layout.width * 0.45) + 36 },
    { id: 'episode', quality: 'episode', placement: 'standard', width: layout.width, height: episodeHeight,
      imageHeight: layout.imageHeight, imageEnd: episodeGlassGeometry(layout.imageHeight, episodeHeight), contentStart: layout.artworkHeight / episodeHeight },
  ];
}

function rounded(value: number) { return Math.round(value * 10) / 10; }

function TrialArtwork({ trial }: { trial: Trial }) {
  const start = useRef(performance.now());
  const ended = useRef(false);
  const baseDisplay = useRef<number | null>(null);
  const nativeMetrics = useRef<NativeMetrics | null>(null);
  const derivativeStarted = useRef(false);
  const controller = useRef(new AbortController());
  const [glass, setGlass] = useState<Awaited<ReturnType<typeof decodeEpisodeGlassInIdle>>>(null);
  const engine: Engine = trial.mode === 'current-cold' ? 'current' : 'native';
  const profile = trial.profile;
  function fail(message: string) {
    if (ended.current) return;
    ended.current = true;
    controller.current.abort();
    trial.onFailure(trial.id + ': ' + message);
  }
  function ready() {
    if (ended.current) return;
    const metrics = nativeMetrics.current;
    if (engine === 'native' && (!metrics || metrics.cacheHit !== (trial.mode === 'native-cached'))) {
      fail('expected an actual native ' + trial.mode + ' display, received ' + JSON.stringify(metrics));
      return;
    }
    if (engine === 'native' && (!metrics || !Number.isFinite(metrics.renderMs) || metrics.renderMs < 0 || metrics.width < 1 || metrics.height < 1)) {
      fail('invalid native renderer metrics');
      return;
    }
    ended.current = true;
    trial.onResult([profile.id, trial.mode, trial.repetition, rounded(performance.now() - start.current), baseDisplay.current,
      metrics ? rounded(metrics.renderMs) : null, metrics?.cacheHit ?? null]);
  }
  function displayed() {
    if (baseDisplay.current === null) baseDisplay.current = rounded(performance.now() - start.current);
    if (engine !== 'current' || profile.id !== 'episode' || derivativeStarted.current || ended.current) return;
    derivativeStarted.current = true;
    // Match the production current episode pipeline: begin the derivative only
    // after the sharp image displays. Replace only the HTTP download with the
    // bundled small JPEG, so this measures local rendering rather than network.
    void new File(trial.sampleUri).bytes()
      .then(bytes => decodeEpisodeGlassInIdle(bytes, profile.imageEnd!, controller.current.signal))
      .then(result => {
        if (ended.current || controller.current.signal.aborted) return;
        if (!result) fail('current episode derivative failed');
        else setGlass(result);
      }, error => fail(String(error)));
  }
  useEffect(() => {
    const timer = setTimeout(() => fail('completed artwork did not display within 30 seconds'), 30_000);
    return () => { clearTimeout(timer); controller.current.abort(); };
  }, []);
  return <View style={[styles.artwork, { width: profile.width, height: profile.height }]}>
    <ProgressiveArtwork uri={trial.source} backgroundColor="#111111" quality={profile.quality}
      episodeBlurPlacement={profile.placement} episodeImageHeight={profile.imageHeight}
      episodeImageEnd={profile.imageEnd} episodeContentStart={profile.contentStart} contentPosition={profile.contentPosition}
      prominentLightScrim={profile.id === 'carousel'}
      episodeGlassUri={glass?.glassUri} episodeBrightness={glass?.brightness} episodeMaterialPending={engine === 'current' && profile.id === 'episode' && !glass}
      renderEngine={engine} benchmarkBypassCache={trial.mode === 'native-cold'} revealImmediately
      onBaseDisplayed={displayed} onCompositeReady={ready} onCompositeError={fail}
      onError={() => fail('sharp source failed to display')} onNativeMetrics={metrics => { nativeMetrics.current = metrics; }} />
    {profile.id === 'episode' && <Text pointerEvents="none" style={styles.artworkCaption}>EPISODE 2{'\n'}A fixed artwork fixture{'\n'}Full still, calibrated lower glass.</Text>}
    {profile.id === 'resume' && <Text pointerEvents="none" style={styles.resumeCaption}>▶  ━━  S1 • E2                           29 min left</Text>}
  </View>;
}

export function ArtworkBenchmarkScreen() {
  const window = useWindowDimensions();
  const initialProfiles = useRef(profilesFor(Math.round(window.width), Math.round(window.height))).current;
  const [active, setActive] = useState<Trial | null>(null);
  const [progress, setProgress] = useState(0);
  const [report, setReport] = useState<Report | null>(null);
  const rowsRef = useRef<Row[]>([]);
  useEffect(() => {
    let cancelled = false;
    let directory: Directory | undefined;
    let rejectPending: ((error: Error) => void) | undefined;
    const rows = rowsRef.current;
    const resultFile = new File(Paths.cache, RESULT_FILE);
    function publish(result: Report) {
      if (cancelled) return;
      // iOS simulator runners can read this sandbox file directly. Android's
      // release sandbox is private, so the same report is also exposed as an
      // accessibility label on the visible result status element.
      try {
        if (!resultFile.exists) resultFile.create();
        resultFile.write(JSON.stringify(result));
      }
      catch (error) { result = { version: 1, status: 'failed', platform: Platform.OS, reason: 'Unable to persist results: ' + String(error), rows }; }
      setReport(result);
    }
    async function run() {
      try {
        if (resultFile.exists) resultFile.delete();
        const fixture = require('../../assets/artwork-benchmark/fixture.json') as { scene: string; 'scene-sample': string };
        directory = new Directory(Paths.cache, 'artwork-benchmark-' + Date.now());
        directory.create();
        const original = new File(directory, 'original.jpg');
        const sample = new File(directory, 'sample.jpg');
        original.create(); sample.create();
        original.write(fixtureBytes(fixture.scene));
        sample.write(fixtureBytes(fixture['scene-sample']));
        async function execute(profile: Profile, repetition: number, mode: Mode, source: File) {
          if (cancelled) throw new Error('Benchmark cancelled');
          const id = profile.id + '-' + repetition + '-' + mode;
          const row = await new Promise<Row>((resolve, reject) => {
            rejectPending = reject;
            setActive({ id, profile, repetition, mode, source: source.uri, sampleUri: sample.uri, onResult: resolve, onFailure: message => reject(new Error(message)) });
          });
          rejectPending = undefined;
          rows.push(row);
          if (!cancelled) setProgress(rows.length);
          // Let the installed app paint and dispose of previous native views
          // before starting another timed trial. This is outside measurement.
          await new Promise(resolve => setTimeout(resolve, 260));
        }
        for (const profile of initialProfiles) {
          for (let repetition = 0; repetition < REPETITIONS; repetition++) {
            // Unique source paths with identical bytes prevent prior current
            // image transformations from making cold comparisons misleading.
            const currentSource = new File(directory, profile.id + '-' + repetition + '-current.jpg');
            const nativeSource = new File(directory, profile.id + '-' + repetition + '-native.jpg');
            await original.copy(currentSource);
            await original.copy(nativeSource);
            // Alternate order to reduce systematic warm-up/thermal bias.
            if (repetition % 2 === 0) await execute(profile, repetition, 'current-cold', currentSource);
            await execute(profile, repetition, 'native-cold', nativeSource);
            await execute(profile, repetition, 'native-cached', nativeSource);
            if (repetition % 2 !== 0) await execute(profile, repetition, 'current-cold', currentSource);
          }
        }
        publish({ version: 1, status: 'completed', platform: Platform.OS, density: PixelRatio.get(), repetitions: REPETITIONS,
          profiles: initialProfiles.map(({ id, width, height, imageEnd }) => ({ id, width, height, imageEnd })), rows: [...rows] });
      } catch (error) {
        publish({ version: 1, status: 'failed', platform: Platform.OS, reason: String(error), rows: [...rows] });
      }
    }
    void run();
    return () => {
      cancelled = true;
      rejectPending?.(new Error('Benchmark cancelled'));
      // Only remove the unique folder created for this one local run.
      try { if (directory?.exists) directory.delete(); } catch { /* OS cache cleanup can remove it later. */ }
    };
  }, [initialProfiles]);
  return <View style={styles.screen} testID="artwork-benchmark-screen">
    <View style={styles.status}>
      <Text style={styles.title}>Artwork renderer benchmark</Text>
      {report ? <Text style={styles.text} testID="artwork-benchmark-result" accessible accessibilityLabel={MARKER + JSON.stringify(report)}>
        {report.status === 'completed' ? 'Complete: ' + report.rows.length + ' displayed composites' : 'Failed: ' + report.reason}
      </Text> : <Text style={styles.text}>{progress}/{initialProfiles.length * REPETITIONS * 3} displayed composites</Text>}
      {active && <Text style={styles.text}>{active.profile.id} · {active.mode}</Text>}
    </View>
    {active && <TrialArtwork key={active.id} trial={active} />}
  </View>;
}

const styles = StyleSheet.create({
  screen: { flex: 1, backgroundColor: '#111111', alignItems: 'center', justifyContent: 'center', overflow: 'hidden' },
  status: { position: 'absolute', zIndex: 10, top: 72, alignSelf: 'center', padding: 8, borderRadius: 8, backgroundColor: '#181818', maxWidth: '90%' },
  title: { color: '#fafafa', fontSize: 16, fontWeight: '600', textAlign: 'center' },
  text: { color: '#dedede', fontSize: 13, textAlign: 'center' },
  artwork: { backgroundColor: '#111111', overflow: 'hidden' },
  artworkCaption: { color: '#fff', position: 'absolute', left: 12, right: 12, bottom: 12, fontSize: 14, lineHeight: 23 },
  resumeCaption: { color: '#dedede', position: 'absolute', left: 12, right: 12, bottom: 10, fontSize: 12 },
});
