import { NETWORK_MARKS } from '../assets/network-logos/marks';

type NetworkMark = keyof typeof NETWORK_MARKS;

/** Exact brand aliases only. Do not guess a network from a title or service. */
const ALIASES: Readonly<Record<string, NetworkMark>> = {
  netflix: 'netflix',
  appletv: 'appletvcurrent', appletvplus: 'appletv', 'appletv+': 'appletv',
  primevideo: 'primevideo', amazonprimevideo: 'primevideo', amazonvideo: 'primevideo', amazon: 'primevideo',
  hulu: 'hulu', 'disney+': 'disneyplus', disneyplus: 'disneyplus',
  hbo: 'hbo', hbomax: 'hbomaxwordmark', max: 'hbomax',
  'paramount+': 'paramountwordmark', paramountplus: 'paramountwordmark',
  peacock: 'peacockcurrent', peacockpremium: 'peacockcurrent',
  abc: 'abc', americanbroadcastingcompany: 'abc',
  cbs: 'cbs', nbc: 'nbc', fox: 'fox',
  amc: 'amc', fx: 'fx', showtime: 'showtime', starz: 'starz',
  thecw: 'cw', cw: 'cw', tnt: 'tnt', mtv: 'mtv', aande: 'aande', ae: 'aande',
  bbc: 'bbc', bbcone: 'bbc', bbctwo: 'bbc', bbcthree: 'bbc', bbcfour: 'bbc', bbciplayer: 'bbc',
  bbc1: 'bbc', bbc2: 'bbc', bbc3: 'bbc', bbc4: 'bbc',
  pbs: 'pbs', usanetwork: 'usa', adultswim: 'adultswim', cartoonnetwork: 'cartoonnetwork',
  channel4: 'channel4', itvx: 'itvx', sky: 'sky',
  crunchyroll: 'crunchyroll', roku: 'roku', therokuchannel: 'roku',
  youtube: 'youtube', youtubetv: 'youtubetv',
};

export function networkLogoFor(name: string) {
  const key = name.toLowerCase().replace(/[^a-z0-9+]/g, '');
  const mark = Object.hasOwn(ALIASES, key) ? ALIASES[key] : undefined;
  return mark ? NETWORK_MARKS[mark] : undefined;
}

export function networkLogoXml(mark: NonNullable<ReturnType<typeof networkLogoFor>>, ink: string, surface: string) {
  return mark.xml.replaceAll('__INK__', ink).replaceAll('__SURFACE__', surface);
}
