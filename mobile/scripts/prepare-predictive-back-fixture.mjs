import { readFileSync, writeFileSync } from 'node:fs';

// Only the disposable CI checkout gets a synthetic stream response. Do not
// sign in to external services or change the shipping account implementation.
if (process.env.GITHUB_ACTIONS !== 'true' || process.env.RUNNER_OS !== 'Linux') {
  throw new Error('Predictive Back stream fixtures are for Android CI only');
}
const path = new URL('../lib/stream-session.ts', import.meta.url);
const source = readFileSync(path, 'utf8');
const declaration = 'export const stremioStreams = createStreamClient(';
if (!source.includes(declaration)) throw new Error('Stream client declaration changed');
const patched = source.replace(declaration, 'const realStremioStreams = createStreamClient(') + `
// Injected in the disposable predictive Back test checkout only.
export const stremioStreams = {
  ...realStremioStreams,
  async loadStreamSnapshot(...args: Parameters<typeof realStremioStreams.loadStreamSnapshot>) {
    const fixture: Awaited<ReturnType<typeof realStremioStreams.loadStreamSnapshot>> = {
      signedIn: true, complete: true, pending: 0, total: 1,
      addons: [{ id: 'fixture', name: 'Preview fixture' }],
      streams: [{ addonId: 'fixture', addonName: 'Preview fixture', addonIndex: 0, name: '1080p WEB-DL', title: 'Predictive Back test' }],
    };
    args[2]?.(fixture);
    return fixture;
  },
};
`;
writeFileSync(path, patched);
