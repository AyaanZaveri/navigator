/** Small deterministic spread avoids restarting every exhausted card at once. */
export function artworkRetryDelay(attempt: number, identity: string): number | undefined {
  const delay = [2000, 6000][attempt];
  if (delay === undefined) return undefined;
  let hash = 0;
  for (let index = 0; index < identity.length; index++) {
    hash = (Math.imul(hash, 31) + identity.charCodeAt(index)) >>> 0;
  }
  return delay + hash % 1000;
}
