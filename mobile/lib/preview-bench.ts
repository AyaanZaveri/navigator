/**
 * Seek preview benchmark for CI simulators and emulators. It runs the desktop
 * preview A/B scenarios (scripts/preview-ab in the preview-ab branch) through
 * the seek bar's own preview code, against a throttled 4K origin.
 *
 * A "hover" here is a finger that rests on the bar at one position. "Exact"
 * is the picture for the target itself, and "useful" is the first picture
 * within 20 seconds of it.
 */
import type { ScrubPreview } from './scrub-preview';

export type BenchDisplay = { at: number; time: number | null; exact: boolean; target: number | null };
export type BenchStatus = { position: number; ahead: number; stalled: boolean; failed: boolean };
export type BenchSession = {
  previews: ScrubPreview;
  displays: BenchDisplay[];
  play(): void;
  pause(): void;
  seek(time: number): void;
  status(): BenchStatus;
};
export type BenchRow = Record<string, unknown> & { scenario: string };
export type BenchHost = {
  open(phase: string, start: number): Promise<BenchSession | null>;
  close(): Promise<void>;
  report(row: BenchRow): Promise<void>;
  originStats(reset: boolean): Promise<Record<string, number> | null>;
  now(): number;
  sleep(ms: number): Promise<void>;
};

export const BENCH_LIMIT_MS = 6000;
export const WATCH_SECONDS = 90;
export const HUNT = [70, 100, 50, 130, 20, 190, 160, 5, 250, 110, 300, 40];
const JUMP_ROUNDS: [number[], number[], [number, number]][] = [
  [[155, 160, 165, 170, 175, 180, 185], [306, 308, 311, 313, 316, 318], [305, 320]],
  [[205, 210, 215, 220, 225, 230, 235], [126, 128, 131, 133, 136, 138], [125, 140]],
  [[245, 250, 255, 260, 265, 280, 285], [96, 98, 101, 103, 106, 108], [95, 110]],
];

function median(values: number[]) {
  if (values.length === 0) return null;
  const sorted = [...values].sort((a, b) => a - b);
  return sorted[Math.floor(sorted.length / 2)];
}

async function waitDisplay(host: BenchHost, session: BenchSession, from: number, match: (display: BenchDisplay) => boolean, until: number) {
  for (;;) {
    for (let index = from; index < session.displays.length; index += 1) {
      if (match(session.displays[index])) return session.displays[index];
    }
    from = session.displays.length;
    if (host.now() >= until) return null;
    await host.sleep(10);
  }
}

/** The answer to the finger resting at `target`. */
function reply(target: number) {
  return (display: BenchDisplay) => display.exact && display.target === target && display.time !== null;
}

export async function runPreviewBench(host: BenchHost) {
  let ticker: ReturnType<typeof setInterval> | null = null;
  let stalls = 0;
  let wasStalled = false;
  const failures: string[] = [];

  async function open(phase: string, start: number) {
    await host.originStats(true);
    const session = await host.open(phase, start);
    if (!session) {
      await host.report({ scenario: 'open', phase, ok: false });
      return null;
    }
    session.seek(start);
    // The seek bar feeds the previews from the player state.
    ticker = setInterval(() => {
      const status = session.status();
      if (status.stalled && !wasStalled) stalls += 1;
      wasStalled = status.stalled;
      session.previews.playback(status.position, status.ahead, status.stalled);
    }, 250);
    await host.report({ scenario: 'open', phase, ok: true, failed: session.status().failed });
    return session;
  }

  async function close(phase: string, session: BenchSession) {
    // Which path answered: the native keyframe reader or the player's extractor.
    await host.report({ scenario: 'path', phase, path: session.previews.path(), reason: session.previews.fallbackReason() });
    if (ticker) clearInterval(ticker);
    ticker = null;
    const origin = await host.originStats(false);
    if (origin) await host.report({ scenario: 'origin', phase, ...origin });
    await host.close();
  }

  async function hover(session: BenchSession, position: number, scenario: string, limit = 1500) {
    const from = session.displays.length;
    const started = host.now();
    session.previews.move(position);
    const found = await waitDisplay(host, session, from, reply(position), started + BENCH_LIMIT_MS);
    const ms = found ? Math.max(0, found.at - started) : BENCH_LIMIT_MS;
    session.previews.release();
    if (!found || ms > limit) failures.push(`${scenario}: image=${!!found} ms=${Math.round(ms)} limit=${limit}`);
    return { ms, image: !!found };
  }

  // Main session: hovers, jumps, continuous motion, after a seek and after idle.
  const main = await open('main', 30);
  let first: { ms: number } | null = null;
  const later: number[] = [];
  const jumpFirsts: number[] = [];
  const jumpSettles: number[] = [];
  if (main) {
    await host.sleep(2000);
    first = await hover(main, 200, 'first-hover');
    await host.report({ scenario: 'first-hover', ...first });
    // Same 5-second keyframe interval as 200 s.
    const intra = await hover(main, 204, 'cached-intra-gop', 50);
    await host.report({ scenario: 'cached-intra-gop', ...intra });
    for (const target of [240, 90, 300, 150, 270, 120]) {
      const result = await hover(main, target, `later-hover ${target}`);
      later.push(result.ms);
      await host.report({ scenario: 'later-hover', target, ...result });
    }

    // Jump: flick across one area, then scrub a far area in the same touch.
    for (const [round, [flick, scrub, [low, high]]] of JUMP_ROUNDS.entries()) {
      for (const target of flick) {
        main.previews.move(target);
        await host.sleep(30);
      }
      const jumped = host.now();
      const jumpedAt = main.displays.length;
      for (const target of scrub) {
        main.previews.move(target);
        await host.sleep(50);
      }
      const stopped = host.now();
      const last = scrub[scrub.length - 1];
      const answer = await waitDisplay(host, main, jumpedAt, reply(last), stopped + BENCH_LIMIT_MS);
      const inArea = (display: BenchDisplay) => display.time !== null && display.time >= low && display.time < high;
      const seen = main.displays.slice(jumpedAt);
      const firstNew = seen.find(inArea);
      const firstMs = firstNew ? firstNew.at - jumped : BENCH_LIMIT_MS;
      const settleMs = answer ? Math.max(0, answer.at - stopped) : BENCH_LIMIT_MS;
      const picturesInNewArea = seen.filter(display => inArea(display) && display.at <= stopped).length;
      main.previews.release();
      jumpFirsts.push(firstMs);
      jumpSettles.push(settleMs);
      await host.report({ scenario: 'jump-scrub', round: round + 1, firstMs, settleMs, image: !!answer, picturesInNewArea });
      if (!answer || firstMs > 1500 || settleMs > 1500) failures.push(`jump-scrub ${round + 1}: image=${!!answer} first=${Math.round(firstMs)} settle=${Math.round(settleMs)}`);
      // A short pause before the next gesture, as a person makes.
      await host.sleep(1500);
    }

    // Continuous motion: a new target every 70 ms as the finger slides.
    const motion = main.displays.length;
    let last = 0;
    for (let step = 0; step < 30; step += 1) {
      last = 62 + step * 9.1;
      main.previews.move(last);
      await host.sleep(70);
    }
    const stopped = host.now();
    const answer = await waitDisplay(host, main, motion, reply(last), stopped + BENCH_LIMIT_MS);
    const settleMs = answer ? Math.max(0, answer.at - stopped) : BENCH_LIMIT_MS;
    const picturesDuringMotion = main.displays.slice(motion).filter(display => display.time !== null && display.at <= stopped).length;
    main.previews.release();
    await host.report({ scenario: 'continuous-scrub', settleMs, image: !!answer, picturesDuringMotion });
    if (!answer || settleMs > 1500) failures.push(`continuous-scrub: image=${!!answer} ms=${Math.round(settleMs)}`);

    // A hover straight after a seek, while the new position buffers.
    main.seek(250);
    await host.sleep(200);
    const afterSeek = await hover(main, 100, 'after-seek', 2500);
    await host.report({ scenario: 'after-seek', ...afterSeek });
    // The controls hide while the person watches. Then the finger comes back.
    await host.sleep(14000);
    const afterIdle = await hover(main, 180, 'after-idle');
    await host.report({ scenario: 'after-idle', ...afterIdle });
    const afterIdleUncached = await hover(main, 45, 'after-idle-uncached');
    await host.report({ scenario: 'after-idle-uncached', ...afterIdleUncached });
    await close('main', main);
  }

  // Fast sweep across the title in a fresh session, so every picture is a new read.
  const fast = await open('fast', 30);
  if (fast) {
    await host.sleep(2000);
    const from = fast.displays.length;
    let last = 0;
    for (let step = 0; step < 16; step += 1) {
      last = 12 + step * 20;
      fast.previews.move(last);
      await host.sleep(24);
    }
    const stopped = host.now();
    const answer = await waitDisplay(host, fast, from, reply(last), stopped + BENCH_LIMIT_MS);
    const settleMs = answer ? Math.max(0, answer.at - stopped) : BENCH_LIMIT_MS;
    const end = answer ? fast.displays.indexOf(answer) : fast.displays.length;
    const passed = new Set(fast.displays.slice(from, end)
      .filter(display => display.time !== null && display.time !== answer?.time)
      .map(display => display.time));
    fast.previews.release();
    await host.report({ scenario: 'fast-scrub', settleMs, image: !!answer, passedKeyframesShown: passed.size });
    if (!answer || settleMs > 1500) failures.push(`fast-scrub: image=${!!answer} ms=${Math.round(settleMs)}`);
    await close('fast', fast);
  }

  // Watch, pause, then hunt for a scene: near the playhead first, then farther away.
  const watched = await open('watched', 60);
  if (watched) {
    stalls = 0;
    wasStalled = false;
    watched.play();
    await host.sleep(20000);
    watched.pause();
    await host.sleep((WATCH_SECONDS - 20) * 1000);
    const gridFrames = await watched.previews.frames();
    await host.report({ scenario: 'watched-grid', frames: gridFrames, stalls, seconds: WATCH_SECONDS, aheadAtEnd: watched.status().ahead, failed: watched.status().failed });
    const useful: number[] = [];
    const exact: number[] = [];
    let instantCount = 0;
    for (const target of HUNT) {
      const from = watched.displays.length;
      const asked = host.now();
      watched.previews.move(target);
      const answer = await waitDisplay(host, watched, from, reply(target), asked + BENCH_LIMIT_MS);
      const near = watched.displays.slice(from).find(display => display.time !== null && Math.abs(display.time - target) <= 20);
      const usefulMs = near ? Math.max(0, near.at - asked) : BENCH_LIMIT_MS;
      const exactMs = answer ? Math.max(0, answer.at - asked) : BENCH_LIMIT_MS;
      const instant = usefulMs <= 50;
      instantCount += instant ? 1 : 0;
      useful.push(usefulMs);
      exact.push(exactMs);
      watched.previews.release();
      await host.report({ scenario: 'watched-hover', target, instant, usefulMs, exactMs, image: !!answer });
      // The person looks at the picture before moving on.
      await host.sleep(400);
    }
    await host.report({
      scenario: 'watched-summary', instantShare: instantCount / HUNT.length,
      usefulMedianMs: median(useful), exactMedianMs: median(exact), gridFrames, stalls,
    });

    // Slow local scrub: one keyframe every 300 ms through one scene.
    const from = watched.displays.length;
    let last = 0;
    for (let step = 0; step < 10; step += 1) {
      last = 272 + step * 5;
      watched.previews.move(last);
      await host.sleep(300);
    }
    const stopped = host.now();
    const answer = await waitDisplay(host, watched, from, reply(last), stopped + BENCH_LIMIT_MS);
    const shown = new Set(watched.displays.slice(from)
      .filter(display => display.time !== null && display.time >= 270 && display.time < 320 && display.at <= stopped)
      .map(display => display.time));
    watched.previews.release();
    await host.report({
      scenario: 'local-scrub', keyframesShownWhileMoving: shown.size,
      settleMs: answer ? Math.max(0, answer.at - stopped) : BENCH_LIMIT_MS, image: !!answer,
    });
    await close('watched', watched);
  }

  await host.report({
    scenario: 'summary', firstMs: first?.ms ?? null, laterMedianMs: median(later),
    jumpFirstMedianMs: median(jumpFirsts), jumpSettleMedianMs: median(jumpSettles), failures,
  });
  await host.report({ scenario: 'done' });
}
