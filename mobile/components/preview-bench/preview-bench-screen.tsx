import { useAetherPlayer } from '@/components/playback/aether-player';
import { extractExpoThumbnail } from '@/components/playback/expo-thumbnail';
import type { PlayerThumbnail } from '@/components/playback/player-types';
import { runPreviewBench, type BenchHost, type BenchRow, type BenchSession, type BenchStatus } from '@/lib/preview-bench';
import { NATIVE_PREVIEW_MODULE } from '@/lib/native-preview';
import { createScrubPreview } from '@/lib/scrub-preview';
import { requireOptionalNativeModule, useEvent, useEventListener } from 'expo';
import { Image } from 'expo-image';
import { useVideoPlayer, VideoView } from 'expo-video';
import { useEffect, useRef, useState } from 'react';
import { Platform, StyleSheet, Text, View } from 'react-native';

type Thumbnail = Exclude<PlayerThumbnail, null>;
type PlayerHandle = {
  duration: number;
  extract: (time: number) => Promise<PlayerThumbnail>;
  play(): void;
  pause(): void;
  seek(time: number): void;
  status(): BenchStatus;
};
type PlayerProps = { media: string; onReady: (handle: PlayerHandle | null) => void };

const OPEN_LIMIT_MS = 60000;
/** A title the simulator cannot decode still has previews to measure. */
const FIRST_FRAME_LIMIT_MS = 20000;
const sleep = (ms: number) => new Promise<void>(resolve => setTimeout(resolve, ms));
const aether = Platform.OS === 'ios' && requireOptionalNativeModule('NavigatorAether') !== null;
// Whether this build registered the native keyframe reader at all.
const previewModule = requireOptionalNativeModule(NATIVE_PREVIEW_MODULE) !== null;

/** Calls `onReady` once: when the title has a duration and a first frame, or gives up. */
function useReadyOnce(duration: number, firstFrame: boolean, failed: boolean, handle: () => PlayerHandle, onReady: PlayerProps['onReady']) {
  const done = useRef(false);
  const knownAt = useRef<number | null>(null);
  const [, tick] = useState(0);
  useEffect(() => {
    const timer = setInterval(() => tick(value => value + 1), 500);
    const limit = setTimeout(() => {
      if (!done.current) {
        done.current = true;
        onReady(null);
      }
    }, OPEN_LIMIT_MS);
    return () => {
      clearInterval(timer);
      clearTimeout(limit);
    };
  }, [onReady]);
  if (done.current || !(duration > 0)) return;
  knownAt.current ??= Date.now();
  if (firstFrame || failed || Date.now() - knownAt.current >= FIRST_FRAME_LIMIT_MS) {
    done.current = true;
    const ready = handle();
    queueMicrotask(() => onReady(ready));
  }
}

function AetherBenchPlayer({ media, onReady }: PlayerProps) {
  const { status, video, extract, play, pause, seek } = useAetherPlayer({ source: media, renderSubtitle: false });
  const latest = useRef<BenchStatus>({ position: 0, ahead: 0, stalled: false, failed: false });
  latest.current = { position: status.currentTime, ahead: 0, stalled: status.isBuffering, failed: status.failed };
  useReadyOnce(status.duration, status.firstFrame, status.failed, () => ({
    duration: status.duration, extract, play, pause, seek, status: () => latest.current,
  }), onReady);
  return <View style={styles.video}>{video}</View>;
}

function ExpoBenchPlayer({ media, onReady }: PlayerProps) {
  const player = useVideoPlayer(media, instance => {
    instance.timeUpdateEventInterval = 0.25;
    instance.play();
  });
  const { status } = useEvent(player, 'statusChange', { status: player.status });
  const [time, setTime] = useState({ position: 0, buffered: 0 });
  const [duration, setDuration] = useState(0);
  const [firstFrame, setFirstFrame] = useState(false);
  useEventListener(player, 'timeUpdate', event => {
    setTime({ position: event.currentTime, buffered: event.bufferedPosition });
  });
  useEventListener(player, 'sourceLoad', event => {
    if (Number.isFinite(event.duration) && event.duration > 0) setDuration(event.duration);
  });
  useEffect(() => {
    if (status === 'readyToPlay' && Number.isFinite(player.duration) && player.duration > 0) setDuration(player.duration);
  }, [player, status]);
  const latest = useRef<BenchStatus>({ position: 0, ahead: 0, stalled: false, failed: false });
  latest.current = {
    position: time.position,
    ahead: Math.max(0, time.buffered - time.position),
    stalled: status === 'loading',
    failed: status === 'error',
  };
  useReadyOnce(duration, firstFrame, status === 'error', () => ({
    duration,
    extract: at => extractExpoThumbnail(player, at),
    play: () => player.play(),
    pause: () => player.pause(),
    seek: at => { player.currentTime = at; },
    status: () => latest.current,
  }), onReady);
  return (
    <VideoView player={player} style={styles.video} nativeControls={false} surfaceType="surfaceView"
      fullscreenOptions={{ enable: false }} onFirstFrameRender={() => setFirstFrame(true)} />
  );
}

export function PreviewBenchScreen({ media, report, label }: { media: string; report: string; label: string }) {
  const [phase, setPhase] = useState<{ key: number; name: string } | null>(null);
  const [state, setState] = useState('Starting');
  const [done, setDone] = useState(false);
  const [image, setImage] = useState<Thumbnail | null>(null);
  const counter = useRef(0);
  const pending = useRef<((session: BenchSession | null) => void) | null>(null);
  const session = useRef<BenchSession | null>(null);
  const start = useRef(0);
  const mediaRef = useRef(media);
  const engine = aether ? 'aether' : Platform.OS === 'android' ? 'media3' : 'avplayer';

  const onReady = useRef((handle: PlayerHandle | null) => {
    const resolve = pending.current;
    pending.current = null;
    if (!resolve) return;
    if (!handle) {
      resolve(null);
      return;
    }
    const displays: BenchSession['displays'] = [];
    const previews = createScrubPreview<Thumbnail>({
      duration: handle.duration,
      // The seek bar's path: the native keyframe reader, else the player's extractor.
      source: { uri: mediaRef.current },
      playhead: start.current,
      extract: handle.extract,
      onDisplay: (preview, exact, target) => {
        displays.push({ at: Date.now(), time: preview?.time ?? null, exact, target });
        setImage(preview?.frame ?? null);
      },
    });
    const opened: BenchSession = {
      previews, displays, play: handle.play, pause: handle.pause, seek: handle.seek, status: handle.status,
    };
    session.current = opened;
    resolve(opened);
  }).current;

  useEffect(() => {
    // React Native's URL class lacks origin and pathname.
    const origin = /^[a-z]+:\/\/[^/]+/i.exec(media)?.[0] ?? media;
    const file = media.split('?')[0].split('/').pop();
    const post = async (row: BenchRow) => {
      const body = JSON.stringify({ platform: Platform.OS, engine, label, file, previewModule, at: Date.now(), ...row });
      console.log(`PREVIEW_BENCH ${body}`);
      setState(row.scenario);
      try {
        await fetch(`${report}/row`, { method: 'POST', headers: { 'Content-Type': 'application/json' }, body });
      } catch {
        // The CI step fails when rows are missing.
      }
    };
    const host: BenchHost = {
      open: (name, at) => new Promise(resolve => {
        pending.current = resolve;
        start.current = at;
        counter.current += 1;
        setPhase({ key: counter.current, name });
      }),
      close: async () => {
        session.current?.previews.dispose();
        session.current = null;
        setImage(null);
        setPhase(null);
        await sleep(1000);
      },
      report: post,
      originStats: async reset => {
        try {
          const response = await fetch(`${origin}/__stats${reset ? '?reset=1' : ''}`);
          return await response.json() as Record<string, number>;
        } catch {
          return null;
        }
      },
      now: Date.now,
      sleep,
    };
    void runPreviewBench(host)
      .catch(error => post({ scenario: 'error', message: String(error) }))
      .finally(() => setDone(true));
    // The benchmark runs once per launch.
    // eslint-disable-next-line react-hooks/exhaustive-deps
  }, []);

  const Player = aether ? AetherBenchPlayer : ExpoBenchPlayer;
  return (
    <View testID="preview-bench" style={styles.screen}>
      <Text style={styles.text}>{`Preview benchmark · ${engine} · ${label}`}</Text>
      <Text style={styles.text}>{phase ? `${phase.name}: ${state}` : state}</Text>
      {phase && <Player key={phase.key} media={media} onReady={onReady} />}
      <View style={styles.preview}>
        {image && <Image source={image} style={StyleSheet.absoluteFill} contentFit="contain" transition={0} />}
      </View>
      {done && <Text testID="preview-bench-done" style={styles.text}>Done</Text>}
    </View>
  );
}

const styles = StyleSheet.create({
  screen: { flex: 1, backgroundColor: '#000', paddingTop: 60, paddingHorizontal: 16, gap: 12 },
  text: { color: '#fff' },
  video: { width: 320, height: 180, backgroundColor: '#111' },
  preview: { width: 320, height: 180, backgroundColor: '#222' },
});
