const assert = require('node:assert/strict');
const fs = require('node:fs');
const vm = require('node:vm');
const ts = require('typescript');
const React = require('react');
const state = [];
let stateIndex = 0, stateWrites = 0;
const playback = [];
const routes = [];
const palettes = [];
let finePointer = true;
let resumeWarmup = null;
const warmCalls = [];
let warmed = null;
const playbackWarmup = { allowed: true, intent: media => warmCalls.push(['intent', media.id, media.resumePositionTicks]), leave: media => warmCalls.push(['leave', media.id]), take: () => warmed };
const backdrop = 'https://image.tmdb.org/t/p/original/backdrop.jpg';
let cardArtwork = { poster: '/poster.jpg', background: backdrop };
let composedArtwork = null;
const measuredLogos = new Set();
// A textless poster the card has not decoded yet.
let unpreparedPoster;
class TestNode {}
class TestElement extends TestNode { matches(selector) { return selector === ':focus-visible'; } }
const routeContext = { exports: {} };
vm.runInNewContext(ts.transpileModule(fs.readFileSync('lib/series-route.ts', 'utf8'), {
    compilerOptions: { target: ts.ScriptTarget.ES2022, module: ts.ModuleKind.CommonJS },
}).outputText, routeContext);
const context = { exports: {}, Element: TestElement, Node: TestNode, window: { matchMedia: () => ({ matches: finePointer }) }, require(name) {
    if (name === '@/components/media-card-menu') return { MediaCardMenu: 'card-menu' };
    if (name === '@/components/metadata-preload') return { useMetadataIntent: () => ({ start() {}, cancel() {} }) };
    if (name === '@/components/raster-artwork-glass') return { RasterArtworkGlass: 'glass-raster' };
    if (name === '@/components/artwork-image') return { ArtworkImage: 'img' };
    if (name === '@/components/hero-wordmark') return { HeroWordmark: 'hero-wordmark', isWordmarkMeasured: src => measuredLogos.has(src) };
    if (name === '@/lib/card-artwork') return { cachedCardArtwork: () => composedArtwork, cardArtworkKey: title => `${title.type}:${title.id}`, loadCardArtwork: async () => null,
        isCardArtworkPrepared: artwork => artwork.poster !== unpreparedPoster, prepareCardArtwork: async () => true };
    if (name === '@/lib/format-runtime') { const runtime = { exports: {} }; vm.runInNewContext(ts.transpileModule(fs.readFileSync('lib/format-runtime.ts', 'utf8'), { compilerOptions: { module: ts.ModuleKind.CommonJS } }).outputText, runtime); return runtime.exports; }
    if (name === '@/lib/preload-tools') return { preloadPlayer() {} };
    if (name === '@/lib/media/playback-details') return require('./test-support/playback-context.cjs').details;
    if (name === '@/components/continue-watching-warmup') return { useContinueWatchingWarmup: () => resumeWarmup };
    if (name === '@/components/use-playback-warmup') return { usePlaybackWarmup: () => playbackWarmup };
    if (name === '@/components/home-palette-provider') return { useHomePaletteScene: () => ({
        hover: (...args) => palettes.push(['hover', ...args]), focus: (...args) => palettes.push(['focus', ...args]),
        leave: (...args) => palettes.push(['leave', ...args]), release() {},
    }) };
    if (name === 'react') return { ...React, useState(initial) {
        const index = stateIndex++;
        if (!(index in state)) state[index] = typeof initial === 'function' ? initial() : initial;
        return [state[index], value => { state[index] = typeof value === 'function' ? value(state[index]) : value; stateWrites++; }];
    }, useRef: initial => ({ current: initial }), useCallback: callback => callback, useEffect() {} };
    if (name === '@/lib/artwork') return { mediaArtwork: () => cardArtwork, backdropVariantUrl: (url, width) => url ? `${url}?width=${width}` : undefined, publicArtworkUrl: url => url, episodeHeroStillUrl: url => url };
    if (name === '@/components/watched-indicator') return { WatchedIndicator: () => null };
    if (name === '@/lib/series-route') return routeContext.exports;
    if (name === '@/contexts/MediaPlayerContext') return { usePlaybackActions: () => ({ playMedia: async item => playback.push(item), setIsPlayerVisible: visible => playback.push(visible) }) };
    if (name === 'next/link') return ({ children }) => children;
    if (name === '@/components/intent-link') return { IntentLink: ({ children }) => children };
    if (name === 'next/navigation') return { useRouter: () => ({ push: (href, options) => routes.push({ href, options }) }) };
    if (name.endsWith('.module.css')) return { __esModule: true, default: new Proxy({}, { get: (_, key) => key }) };
    return require(name);
} };
vm.runInNewContext(ts.transpileModule(fs.readFileSync('components/media-card.tsx', 'utf8'), {
    fileName: 'components/media-card.tsx',
    compilerOptions: { target: ts.ScriptTarget.ES2022, module: ts.ModuleKind.CommonJS, jsx: ts.JsxEmit.ReactJSX, esModuleInterop: true },
}).outputText, context);
function render(continueWatching = false, options = {}) {
    stateIndex = 0;
    return context.exports.MediaCard({ continueWatching, ...options, item: { id: 'tt123', name: 'Fixture', type: 'movie', progressPercent: 42, resumePositionTicks: 30, streamUrl: 'https://example.test/movie.mp4', ...options.item } }).props.children;
}
assert.equal(render(true).props['data-continue-watching'], true, 'Resume cards opt into native-style artwork composition');
function find(node, predicate) {
    if (!node || typeof node !== 'object') return;
    if (predicate(node)) return node;
    let found;
    React.Children.forEach(node.props?.children, child => { found ||= find(child, predicate); });
    return found;
}
const surface = (resume = false) => find(render(resume), node => node.props?.className?.split(' ').includes('surface'));
const thumbnail = find(render(true), node => node.type === 'img');
assert.match(thumbnail.props.sizes, /360px.*720px/, 'Resume artwork follows the responsive iPad card widths');
assert.equal(thumbnail.props.src, `${backdrop}?width=780`);
assert.equal(thumbnail.props.width, 320);
assert.equal(thumbnail.props.height, 180);
assert.ok(thumbnail.props.srcSet.includes('width=1280 1280w'));
assert.equal(render().props['data-continue-watching'], undefined, 'Regular posters retain normal hover styling');
const resumeSeries = render(true, { item: { type: 'series', seasonNumber: 2, episodeNumber: 3, resumePositionTicks: 360, resumeDurationSeconds: 1500 } });
assert.ok(find(resumeSeries, node => node.props?.children === '19m left'), 'Duration uses the exact library position instead of a rounded percentage');
assert.ok(find(resumeSeries, node => node.props?.children === 'S2 • E3'), 'Native series caption');
assert.equal(find(resumeSeries, node => node.props?.role === 'progressbar').props['aria-valuenow'], 24);
const resumeOverlay = find(resumeSeries, node => node.props?.className?.split(' ').includes('playOverlay'));
assert.ok(find(resumeOverlay, node => node.type === 'button' && node.props?.className?.split(' ').includes('playButton')), 'Resume uses the same centered Play action as ordinary posters');
const indicator = find(resumeSeries, node => node.props?.className === 'resumeIndicator');
assert.equal(indicator.type, 'span');
assert.equal(indicator.props['aria-hidden'], 'true', 'Keep the Expo footer icon without a duplicate Play control');

const brandedBackdrop = 'https://image.tmdb.org/t/p/w780/branded.jpg';
const textlessBackdrop = 'https://image.tmdb.org/t/p/w780/textless.jpg';
const logo = 'https://image.tmdb.org/t/p/original/logo.png';
cardArtwork = { ...cardArtwork, logo };
const cleanResume = render(true, { cardBackdrop: textlessBackdrop });
assert.equal(find(cleanResume, node => node.type === 'img').props.src, `${textlessBackdrop}?width=780`, 'Textless artwork leads the resume card');
assert.equal(find(cleanResume, node => node.props?.['data-resume-wordmark'] === '').props.src, logo, 'Render a separate wordmark');
const titleOverlay = find(cleanResume, node => node.props?.className === 'resumeTitleOverlay');
assert.ok(find(titleOverlay, node => node.props?.['data-resume-wordmark'] === ''), 'Place the logo in the full-card overlay');
assert.ok(!find(titleOverlay, node => node.props?.className === 'resumeMetadata'), 'Metadata cannot shift the wordmark center');
assert.equal(find(cleanResume, node => node.props?.className === 'resumeFallbackTitle'), undefined, 'Do not duplicate a loaded logo with text');
cardArtwork = { poster: '/poster.jpg', background: backdrop };
const collectionCard = render(false, { landscape: true, cardBackdrop: brandedBackdrop, titleLines: 2 });
assert.match(collectionCard.props.className, /\blandscape\b/, 'Collections use their adaptive card width');
assert.match(find(collectionCard, node => node.props?.className?.split(' ').includes('surface')).props.className, /aspect-video/);
assert.equal(find(collectionCard, node => node.type === 'img').props.src, brandedBackdrop, 'Use English artwork without changing playback artwork');
assert.ok(find(collectionCard, node => node.props?.className?.includes('line-clamp-2')), 'Long collection titles can wrap');
assert.equal(collectionCard.props['data-continue-watching'], undefined, 'Collections do not opt into resume behavior');
assert.equal(find(render(false, { landscape: true }), node => node.type === 'img').props.src, `${backdrop}?width=780`, 'Missing English artwork falls back to the normal backdrop');

{
    // Composed poster: a textless poster, the title logo and first genre,
    // over its own blur planes and shade. Fresh hook state for this card.
    const saved = state.splice(0);
    const textless = 'https://image.tmdb.org/t/p/w500/textless.jpg';
    const posterLogo = 'https://image.tmdb.org/t/p/w500/logo.png';
    composedArtwork = { poster: textless, logo: posterLogo };
    const composed = render(false, { item: { genres: ['', 'Drama', 'Crime'] } });
    assert.equal(find(composed, node => node.type === 'img').props.src, textless, 'A decoded textless poster replaces the ordinary poster');
    assert.ok(find(composed, node => node.props?.className?.includes('posterGlass')), 'The poster has its own blur and shade');
    const title = find(composed, node => node.props?.className === 'posterTitle');
    assert.equal(title.props['aria-hidden'], 'true', 'The visible title below the card stays the accessible name');
    assert.equal(find(title, node => node.type === 'hero-wordmark').props.src, posterLogo);
    assert.equal(typeof find(title, node => node.type === 'hero-wordmark').props.maxHeight, 'function', 'The logo uses the native optical size');
    assert.equal(find(title, node => node.props?.className === 'posterGenre').props.children, 'Drama', 'Show the first named genre');
    assert.equal(title.props['data-genre'], '');
    // The poster, blur, shade, logo and genre wait together, then show as one.
    const bounds = node => find(node, candidate => candidate.props?.className?.split(' ').includes('artworkBounds'));
    assert.equal(bounds(composed).props['data-composite'], 'pending', 'Nothing shows until the blur and logo are ready too');
    assert.ok(find(bounds(composed), node => node.props?.className === 'posterTitle'), 'The logo and genre share the gated layer');
    const poster = find(composed, node => node.type === 'img');
    assert.equal(poster.props.reveal, false, 'The poster does not fade in by itself');
    const blurImagesOf = tree => {
        const found = [];
        (function collect(node) {
            if (!node || typeof node !== 'object') return;
            if (node.props?.className === 'resumeBlurImage') found.push(node);
            React.Children.forEach(node.props?.children, collect);
        })(tree);
        return found;
    };
    assert.equal(blurImagesOf(composed).length, 0, 'The blur planes wait for this card\'s own image');
    poster.props.ref({ complete: true, naturalWidth: 10 });
    poster.props.onReady();
    const attached = render(false, { item: { genres: ['Drama'] } });
    assert.equal(bounds(attached).props['data-composite'], 'pending', 'The image alone does not reveal the card');
    const blurImages = blurImagesOf(attached);
    assert.equal(blurImages.length, 2, 'Both blur planes mount once the image is ready');
    blurImages.forEach(image => image.ref({ isConnected: true, complete: true, naturalWidth: 10 }));
    measuredLogos.add(posterLogo);
    assert.equal(bounds(render(false, { item: { genres: ['Drama'] } })).props['data-composite'], 'fade', 'A card that was empty fades in as one');
    state.splice(0);
    const remounted = render(false, { item: { genres: ['Drama'] } });
    assert.equal(bounds(remounted).props['data-composite'], 'pending', 'A new card still waits for its own image element');
    find(remounted, node => node.type === 'img').props.ref({ complete: true, naturalWidth: 10 });
    assert.equal(bounds(render(false, { item: { genres: ['Drama'] } })).props['data-composite'], 'shown', 'A card whose parts were all ready shows at once, without a fade');
    measuredLogos.clear();
    state.splice(0);
    const landscapeCard = render(false, { landscape: true });
    assert.equal(find(landscapeCard, node => node.props?.className === 'posterTitle'), undefined, 'Landscape cards keep their own layout');
    state.splice(0);
    const plainArtwork = cardArtwork;
    cardArtwork = { ...cardArtwork, logo: posterLogo };
    const libraryCard = render(false, { landscape: true, wordmark: true });
    assert.equal(bounds(libraryCard).props['data-composite'], 'pending', 'A landscape card waits for its blur and logo too');
    assert.ok(find(bounds(libraryCard), node => node.props?.className === 'backdropWordmark'), 'Its logo shares the gated layer');
    assert.equal(find(libraryCard, node => node.type === 'img').props.reveal, false);
    cardArtwork = plainArtwork;
    state.splice(0);
    composedArtwork = { poster: textless };
    const noLogo = render(false);
    assert.equal(find(noLogo, node => node.props?.className === 'posterFallbackTitle').props.children, 'Fixture', 'A title without a logo uses white text');
    assert.equal(find(noLogo, node => node.props?.className === 'posterTitle').props['data-genre'], undefined);
    state.splice(0);
    composedArtwork = null;
    const ordinary = render(false);
    assert.equal(find(ordinary, node => node.props?.className === 'posterTitle'), undefined, 'Without a textless poster the card is unchanged');
    assert.equal(find(ordinary, node => node.type === 'img')?.props.src, '/poster.jpg', 'A title with no textless poster shows its ordinary poster');
    // While the lookup is unanswered, or the textless poster is still
    // decoding, the card shows its surface: never the ordinary poster first.
    for (const pending of [undefined, { poster: textless, logo: posterLogo }]) {
        state.splice(0);
        composedArtwork = pending;
        unpreparedPoster = pending?.poster;
        const waiting = render(false);
        assert.equal(find(waiting, node => node.type === 'img'), undefined, 'A card waiting for its textless poster draws no ordinary poster');
        assert.equal(find(waiting, node => node.type === 'placeholder' || node.props?.role === 'img'), undefined, 'It shows no unavailable-artwork mark');
        assert.equal(find(waiting, node => node.props?.className === 'posterTitle'), undefined, 'The logo and genre wait with the poster');
    }
    unpreparedPoster = undefined;
    composedArtwork = null;
    // The saved hooks belong to a landscape card, which never looks up a
    // textless poster. Settle this portrait card's lookup as answered.
    saved[2] = { key: 'movie:tt123', artwork: null };
    state.splice(0, state.length, ...saved);
    console.log('PASS: poster cards compose a textless poster with the logo and first genre, as on iOS.');
}
for (const pointerType of ['touch', 'pen']) render().props.onPointerEnter({ pointerType });
assert.equal(palettes.length, 0, 'Touch and pen cannot create hover palette changes');
finePointer = false; render().props.onPointerEnter({ pointerType: 'mouse' }); assert.equal(palettes.length, 0);
finePointer = true;
render(true).props.onPointerEnter({ pointerType: 'mouse' });
assert.equal(palettes.at(-1)[2].primary, backdrop, 'Resume colors come from the displayed backdrop');
render().props.onPointerEnter({ pointerType: 'mouse' });
assert.equal(palettes.at(-1)[2].primary, '/poster.jpg', 'Catalog colors come from the displayed poster');
render().props.onFocusCapture({ target: new TestElement(), relatedTarget: null });
assert.equal(palettes.at(-1)[0], 'focus');
const beforePointerFocus = palettes.length;
render().props.onFocusCapture({ target: { matches: () => false } });
assert.equal(palettes.length, beforePointerFocus, 'Mouse focus cannot bypass hover intent');
const { load } = require('./test-support/react-hooks.cjs');
const { MediaSectionSkeleton } = load('components/media-section-skeleton.tsx', {
    '@/components/ui/skeleton': { Skeleton: 'skeleton' },
    './media-card.module.css': { card: 'card', skeletonCard: 'skeletonCard', surface: 'surface', frame: 'frame', resumeMetadata: 'resumeMetadata' },
    './media-section.module.css': { viewport: 'viewport', track: 'track' },
});
for (const resume of [false, true]) {
    const placeholder = MediaSectionSkeleton({ sectionName: 'Fixture', continueWatching: resume });
    const frame = find(placeholder, node => node.props?.['data-media-skeleton-frame'] === '');
    assert.equal(Boolean(find(frame, node => node.props?.['data-media-skeleton-title'] === '')), resume, 'Loading cards reserve the same metadata placement as their resolved cards');
}
function hasSeparateResumeShade(node) {
    if (!node || typeof node !== 'object') return false;
    if (node.props?.className?.includes('bg-black/35')) return true;
    return React.Children.toArray(node.props?.children).some(hasSeparateResumeShade);
}
assert.equal(hasSeparateResumeShade(render(true)), false, 'A separate shade must not be composited over the resume image');
for (const resume of [false, true]) {
    for (const end of ['onPointerLeave', 'onPointerCancelCapture', 'onPointerUpCapture', 'onBlurCapture']) {
        const card = render(resume);
        const pressedSurface = find(card, node => node.props?.className?.split(' ').includes('surface'));
        const element = { dataset: {} };
        pressedSurface.props.ref.current = element;
        const before = stateWrites;
        card.props.onPointerDownCapture({ button: 0, isPrimary: true });
        assert.equal(element.dataset.pressed, 'true', 'Press changes the DOM immediately, before any React commit');
        assert.equal(stateWrites, before, 'Press feedback must not rerender the artwork subtree');
        assert.ok(find(pressedSurface, node => node.type === 'img'), 'Artwork is inside the shared press plane');
        assert.ok(find(pressedSurface, node => node.type === 'button'), 'Play scales with the complete thumbnail');
        assert.ok(find(pressedSurface, node => Object.hasOwn(node.props ?? {}, 'aboveProgress')), 'The watched marker scales with the thumbnail');
        if (resume) assert.ok(find(pressedSurface, node => node.props?.role === 'progressbar'), 'Playback progress scales on the same plane');
        assert.equal(Boolean(find(pressedSurface, node => node.props?.className === 'resumeFallbackTitle' && node.props?.children === 'Fixture')), resume, 'Resume title follows the same press plane');
        assert.equal(Boolean(find(pressedSurface, node => node.props?.className === 'artworkGlass')), resume, 'Only resume cards add the lower artwork material');
        assert.equal(card.props.children[0].props['data-pressed'], undefined, 'The details link remains a stable hit target');
        card.props[end]({ relatedTarget: null, currentTarget: { contains: () => false } });
        assert.equal(element.dataset.pressed, undefined, end + ' must clear press feedback immediately');
        assert.equal(stateWrites, before);
    }
}
for (const event of [{ button: 2, isPrimary: true }, { button: 0, isPrimary: false }]) {
    const card = render();
    const plane = find(card, node => node.props?.className?.split(' ').includes('surface'));
    const element = { dataset: {} };
    plane.props.ref.current = element;
    card.props.onPointerDownCapture(event);
    assert.equal(element.dataset.pressed, undefined, 'Secondary click or touch must not scale the card');
}
function findButton(node) {
    if (!node || typeof node !== 'object') return;
    if (node.type === 'button') return node;
    let found;
    React.Children.forEach(node.props?.children, child => { found ||= findButton(child); });
    return found;
}
(async () => {
    cardArtwork = { poster: '/poster.jpg' };
    await findButton(render()).props.onClick({ preventDefault() {}, stopPropagation() {} });
    assert.equal(playback.at(-2).backdropUrl, undefined, 'Movie catalog Play never sends a poster as a backdrop');
    cardArtwork = { poster: '/poster.jpg', background: backdrop };
    for (const resume of [false, true]) {
        await findButton(render(resume)).props.onClick({ preventDefault() {}, stopPropagation() {} });
        assert.equal(playback.at(-2).backdropUrl, backdrop, 'Catalog and Continue Watching both pass landscape artwork');
    }
    let prevented = false, stopped = false;
    await findButton(render()).props.onClick({ preventDefault() { prevented = true; }, stopPropagation() { stopped = true; } });
    assert.equal(prevented && stopped, true);
    assert.equal(playback[0].streamUrl, 'https://example.test/movie.mp4');
    assert.equal(playback[0].resumePositionTicks, 30);
    assert.equal(playback[1], true);
    assert.equal(routes.length, 0, 'Card Play cannot switch the page before the player covers it');
    assert.equal(playback[0].detailsPath, '/movie/tt123', 'The player receives the return destination');
    const shared = { id: 'resume', promise: Promise.resolve([]) };
    resumeWarmup = { claim: () => shared, intent: () => () => {} };
    await findButton(render(true)).props.onClick({ preventDefault() {}, stopPropagation() {} });
    assert.equal(playback.at(-2).streamRequest, shared, 'Continue Watching Play hands the existing discovery request to playback');
    resumeWarmup = null;

    warmCalls.length = 0;
    const resumeCard = render(true);
    resumeCard.props.onPointerEnter({ pointerType: 'mouse' });
    findButton(resumeCard).props.onPointerEnter();
    resumeCard.props.onPointerLeave();
    assert.deepEqual(warmCalls, [['intent', 'tt123', 30], ['leave', 'tt123']],
        'A resume card warms its stream at the resume position from the whole card, and stops when the pointer leaves');
    warmCalls.length = 0;
    const catalogCard = render();
    catalogCard.props.onPointerEnter({ pointerType: 'mouse' });
    assert.deepEqual(warmCalls, [], 'A catalog card does not warm a stream when the pointer only crosses it');
    findButton(catalogCard).props.onPointerEnter();
    findButton(catalogCard).props.onPointerLeave();
    assert.deepEqual(warmCalls, [['intent', 'tt123', 30], ['leave', 'tt123']], 'A catalog card warms from its Play button only');
    warmed = { id: 'tt123', type: 'movie', name: 'Prepared', streamUrl: 'https://cdn.test/warm.mkv', resumePositionTicks: 30 };
    await findButton(render(true)).props.onClick({ preventDefault() {}, stopPropagation() {}, detail: 1 });
    assert.equal(playback.at(-2).streamUrl, 'https://cdn.test/warm.mkv', 'Play starts the warmed stream');
    assert.equal(playback.at(-2).animateEntrance, true);
    warmed = null;
    for (const continueWatching of [false, true]) {
        stateIndex = 0;
        const card = context.exports.MediaCard({ continueWatching, item: { id: 'tt-show', name: 'Show', type: 'series', seasonNumber: 2, episodeNumber: 3, mediaSourceId: 'tt-show:2:3', resumePositionTicks: 42 } });
        await findButton(card).props.onClick({ preventDefault() {}, stopPropagation() {} });
        assert.equal(playback.at(-2).detailsPath, continueWatching ? '/series/tt-show/2/3' : '/series/tt-show');
        assert.equal(playback.at(-2).resumePositionTicks, 42);
    }
    const episodeContext = { exports: {}, require: context.require };
    vm.runInNewContext(ts.transpileModule(fs.readFileSync('components/episode-card.tsx', 'utf8'), {
        compilerOptions: { target: ts.ScriptTarget.ES2022, module: ts.ModuleKind.CommonJS, jsx: ts.JsxEmit.ReactJSX, esModuleInterop: true },
    }).outputText, episodeContext);
    stateIndex = 0;
    const episode = episodeContext.exports.EpisodeCard({ seriesId: 'tmdb:114294', episode: { id: 'tmdb:114294:1:2', title: 'Episode two', season: 1, episode: 2, resumePositionTicks: 15 } });
    await findButton(episode).props.onClick({ preventDefault() {}, stopPropagation() {} });
    assert.equal(playback.at(-2).detailsPath, '/series/tmdb%3A114294/1/2', 'Episode Play retains its exact return route');
    assert.equal(playback.at(-2).mediaSourceId, 'tmdb:114294:1:2');
    console.log('PASS: press scale resets on pointer leave, cancel and release; secondary clicks are ignored; playback remains intact.');
    console.log('PASS: movie, show, Continue Watching, and episode Play navigate to their matching detail route.');
})().catch(error => { console.error(error); process.exitCode = 1; });
