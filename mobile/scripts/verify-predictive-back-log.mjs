import { readFileSync } from 'node:fs';
import { pathToFileURL } from 'node:url';

/** A route pop alone is not evidence that the native preview animated. */
export function completedInteractiveBackCount(log) {
  let started = false;
  let progressed = false;
  let completed = 0;
  for (const line of log.split(/\r?\n/)) {
    if (!line.includes('NavigatorBack')) continue;
    if (line.includes('Back preview started')) {
      started = true;
      progressed = false;
    } else if (line.includes('Back preview progressed')) {
      if (started) progressed = true;
    } else if (line.includes('Back preview committed')) {
      if (started && progressed) completed++;
      started = progressed = false;
    } else if (line.includes('Back preview cancelled') || line.includes('Back invoked without an interactive preview')) {
      started = progressed = false;
    }
  }
  return completed;
}

if (process.argv[1] && import.meta.url === pathToFileURL(process.argv[1]).href) {
  const file = process.argv[2];
  if (!file || completedInteractiveBackCount(readFileSync(file, 'utf8')) === 0) {
    console.error('No committed Android Back gesture changed the outgoing screen transform.');
    process.exitCode = 1;
  } else {
    console.log('Verified Android Back gesture progress and native route dismissal.');
  }
}
