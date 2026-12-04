// Print a Markdown table for scroll benchmark JSON files.
// Usage: node scripts/summarize-scroll-fps.mjs <directory>...
import { readdir, readFile, appendFile } from 'node:fs/promises';
import { join } from 'node:path';

const reports = [];
for (const directory of process.argv.slice(2)) {
  for (const entry of await readdir(directory, { recursive: true })) {
    if (!entry.endsWith('.json')) continue;
    try {
      const report = JSON.parse(await readFile(join(directory, entry), 'utf8'));
      if (report.name && report.target) reports.push(report);
    } catch { /* Not a benchmark report. */ }
  }
}
reports.sort((a, b) => a.platform.localeCompare(b.platform) || a.name.localeCompare(b.name));
const lines = [
  '| Platform | Run | Scenario | FPS | Scroll updates/s | p95 frame | Max frame | Dropped | Judder | Travel | Input |',
  '| --- | --- | --- | ---: | ---: | ---: | ---: | ---: | ---: | ---: | --- |',
];
for (const report of reports) {
  if (!report.ok) { lines.push(`| ${report.platform} | ${report.name} | failed | | | | | | | | ${String(report.error).split('\n')[0]} |`); continue; }
  report.results.forEach(r => lines.push(`| ${report.platform} | ${report.name}${report.focused === false ? ' (not focused)' : ''}${report.reducedMotion ? ' (reduced motion)' : ''} | ${r.name} | ${r.fps} | ${r.scrollUpdatesPerSecond} | ${r.p95FrameMs} ms | ${r.maxFrameMs} ms | ${r.droppedFrames} | ${r.judder} | ${r.travel}px | ${r.driven}${r.wheelEvents ? ` (${r.wheelEvents} wheel)` : ''} |`));
}
const notes = reports.filter(r => r.nativeInfo?.platform && Object.keys(r.nativeInfo.platform).length)
  .map(r => `- **${r.name}**: \`${JSON.stringify(r.nativeInfo.platform)}\``);
const text = ['## Scroll frame pacing', '', ...lines, '', 'Judder is the mean frame-to-frame change in scroll speed relative to the mean speed. Lower is smoother.', '', ...(notes.length ? ['### Native webview settings', '', ...notes, ''] : [])].join('\n');
console.log(text);
if (process.env.GITHUB_STEP_SUMMARY) await appendFile(process.env.GITHUB_STEP_SUMMARY, text + '\n');
