/** Playback time left, rounded up to whole minutes. Matches the web app.
 * `label` is compact for cards ("42m left", "1h 42m left"). `spoken` is for
 * screen readers ("1 hour 42 minutes left"). */
export function formatTimeLeft(seconds: number): { label: string; spoken: string } {
  const total = Number.isFinite(seconds) ? Math.max(0, Math.ceil(seconds / 60)) : 0;
  const hours = Math.floor(total / 60), minutes = total % 60;
  const label = hours ? (minutes ? `${hours}h ${minutes}m` : `${hours}h`) : `${minutes}m`;
  const unit = (count: number, word: string) => `${count} ${word}${count === 1 ? '' : 's'}`;
  const spoken = [hours ? unit(hours, 'hour') : '', minutes || !hours ? unit(minutes, 'minute') : ''].filter(Boolean).join(' ');
  return { label: `${label} left`, spoken: `${spoken} left` };
}
