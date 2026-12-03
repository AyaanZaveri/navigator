const assert = require('node:assert/strict');
const fs = require('node:fs');
const vm = require('node:vm');
const ts = require('typescript');
const { hooks, load } = require('./test-support/react-hooks.cjs');

const playerSource = fs.readFileSync('components/ui/media-player.tsx', 'utf8');
const playerAst = ts.createSourceFile('media-player.tsx', playerSource, ts.ScriptTarget.Latest, true, ts.ScriptKind.TSX);

function extractFunction(name) {
  const node = playerAst.statements.find(n => ts.isFunctionDeclaration(n) && n.name?.text === name);
  assert.ok(node, `Expected function ${name} in components/ui/media-player.tsx`);
  return node.getText(playerAst);
}

// 1. MediaPlayerVideo: macOS Control-click does not toggle play/pause.
{
  function mountVideo({ desktopPlatform = null, browserPlatform = '' } = {}) {
    const host = hooks(), sent = [];
    const actions = { MEDIA_PLAY_REQUEST: 'PLAY', MEDIA_PAUSE_REQUEST: 'PAUSE' };
    const context = {
      exports: {},
      React: host.react,
      jsx: host.jsx.jsx,
      useMediaPlayerContext: () => ({ mediaRef: { current: null }, cancelSpeedHold() {}, descriptionId: 'desc', labelId: 'lbl', mediaId: 'media' }),
      useMediaDispatch: () => action => sent.push(action),
      useMediaRef: () => () => {},
      useComposedRefs: (...refs) => node => refs.forEach(ref => { if (typeof ref === 'function') ref(node); }),
      desktopBridge: () => desktopPlatform ? { platform: desktopPlatform } : null,
      navigator: { platform: browserPlatform },
      MediaActionTypes: actions,
      Slot: 'Slot',
    };
    context.globalThis = context;
    const code = `${extractFunction('isApplePlatform')}\n${extractFunction('MediaPlayerVideo')}\nexports.Video = MediaPlayerVideo;`;
    vm.runInNewContext(ts.transpileModule(code, {
      compilerOptions: { target: ts.ScriptTarget.ES2022, module: ts.ModuleKind.CommonJS, jsx: ts.JsxEmit.ReactJSX, jsxImportSource: 'test' },
    }).outputText.replace(/require\("test\/jsx-runtime"\)/g, '({ jsx })'), context);
    const tree = host.render(context.exports.Video, {});
    const video = { paused: false };
    return {
      sent,
      click(extra = {}) {
        tree.props.onClick({ currentTarget: video, defaultPrevented: false, ctrlKey: false, ...extra });
      },
    };
  }

  const macDesktop = mountVideo({ desktopPlatform: 'macos', browserPlatform: 'MacIntel' });
  macDesktop.click({ ctrlKey: true });
  assert.equal(macDesktop.sent.length, 0, 'macOS desktop Control-click must not toggle play/pause');
  macDesktop.click({ ctrlKey: false });
  assert.deepEqual(macDesktop.sent.map(a => a.type), ['PAUSE'], 'macOS desktop plain click toggles playback');

  const macWeb = mountVideo({ desktopPlatform: null, browserPlatform: 'MacIntel' });
  macWeb.click({ ctrlKey: true });
  assert.equal(macWeb.sent.length, 0, 'macOS browser Control-click must not toggle play/pause');
  macWeb.click({ ctrlKey: false });
  assert.deepEqual(macWeb.sent.map(a => a.type), ['PAUSE']);

  const windowsDesktop = mountVideo({ desktopPlatform: 'windows', browserPlatform: 'Win32' });
  windowsDesktop.click({ ctrlKey: true });
  assert.deepEqual(windowsDesktop.sent.map(a => a.type), ['PAUSE'], 'Windows Control-click retains primary click behavior');
}

// 2. MediaPlayerRootImpl: clicking the video to dismiss an open menu suppresses the video click and speed hold.
{
  const host = hooks(), sent = [], timers = new Map();
  let timerId = 0;
  class Element {
    constructor(kind = '') { this.kind = kind; }
    closest(selector) { return this.kind && selector.includes(this.kind) ? this : null; }
    hasAttribute() { return false; }
  }
  const document = {
    activeElement: null, body: new Element(), documentElement: new EventTarget(),
    hasFocus: () => true, querySelector: () => null,
    addEventListener() {}, removeEventListener() {},
  };
  const root = new Element('[data-slot="media-player"]');
  root.focus = () => {}; root.contains = target => target === root; root.querySelector = () => null;
  class Video extends Element {
    constructor() { super(); Object.assign(this, { currentTime: 10, duration: 100, volume: 1, paused: false, muted: false, playbackRate: 1 }); }
    addEventListener() {} removeEventListener() {}
    closest(selector) { return selector === '[data-slot="media-player-video"]' ? this : null; }
    setPointerCapture() {}
  }
  const media = new Video();
  const button = new Element('button');
  const timer = {
    setTimeout(fn, delay) { timers.set(++timerId, { fn, delay }); return timerId; },
    clearTimeout(id) { timers.delete(id); },
    setInterval: () => 1,
    clearInterval() {},
  };
  const { createPlaybackSpeedHold } = load('lib/media/playback-speed-hold.ts', {}, timer);
  const { createKeyboardScrubber, KEYBOARD_SEEK_STEP } = load('lib/media/keyboard-scrubbing.ts', {}, { performance });
  const state = { controlsVisible: true, dragging: false, seekMode: null, menuOpen: true, seekPreviewTime: null, volumeIndicatorVisible: false };
  const store = { setState(key, value) { state[key] = value; }, getState: () => state };
  const actions = Object.fromEntries(['SEEK', 'VOLUME', 'MUTE', 'UNMUTE', 'PLAY', 'PAUSE'].map(key => [`MEDIA_${key}_REQUEST`, key]));
  const context = {
    exports: {}, document, window: new EventTarget(), Element, Node: Element, HTMLVideoElement: Video,
    createKeyboardScrubber, KEYBOARD_SEEK_STEP, createPlaybackSpeedHold,
    React: { ...host.react, useLayoutEffect: host.react.useEffect, useId: () => 'id' },
    jsx: host.jsx.jsx, jsxs: host.jsx.jsxs, useMediaFullscreenRef: () => null,
    useComposedRefs: (...refs) => node => refs.forEach(ref => { if (ref && typeof ref === 'object') ref.current = node; }),
    useDirection: () => 'ltr', useMediaDispatch: () => action => sent.push(action),
    useStoreContext: () => store, useStoreSelector: selector => selector(state),
    useMediaSelector: selector => selector({ mediaPaused: false }), desktopBridge: () => ({ platform: 'macos' }),
    setMacOSWindowControlsVisible() {}, playerControlsActive: () => false,
    MediaPlayerContext: { Provider: 'Provider' }, MediaPlayerVolumeIndicator: 'Volume', FastForwardIcon: 'FastForward',
    playerControlSelector: '[data-player-control]',
    ROOT_NAME: 'MediaPlayer', FLOATING_MENU_SIDE_OFFSET: 10, cn: () => '', SEEK_STEP_SHORT: 5, MediaActionTypes: actions,
    ...timer,
  };
  vm.runInNewContext(ts.transpileModule(`${extractFunction('MediaPlayerRootImpl')}\nexports.Root = MediaPlayerRootImpl;`, {
    compilerOptions: { target: ts.ScriptTarget.ES2022, module: ts.ModuleKind.CommonJS, jsx: ts.JsxEmit.ReactJSX, jsxImportSource: 'test' },
  }).outputText.replace(/require\("test\/jsx-runtime"\)/g, '({ jsx, jsxs })'), context);

  const tree = host.render(context.exports.Root, { autoHide: true });
  tree.props.children.props.ref(root);
  tree.props.value.mediaRef.current = media;
  host.flush();

  const rootProps = tree.props.children.props;
  // Click video while menuOpen is true -> dismissed click is suppressed on capture.
  rootProps.onPointerDownCapture({ isPrimary: true, button: 0, pointerId: 1, pointerType: 'mouse', clientX: 50, clientY: 50, target: media, defaultPrevented: false });
  state.menuOpen = false; // Menu closes on outside pointerdown before click fires.
  let prevented = false, stopped = false;
  rootProps.onClickCapture({ detail: 1, target: media, defaultPrevented: false, preventDefault() { prevented = true; }, stopPropagation() { stopped = true; } });
  assert.equal(prevented && stopped, true, 'Click on video dismissing an open menu must not pass through to play/pause');

  // Next click on video with menu closed passes through normally.
  rootProps.onPointerDownCapture({ isPrimary: true, button: 0, pointerId: 2, pointerType: 'mouse', clientX: 50, clientY: 50, target: media, defaultPrevented: false });
  prevented = false; stopped = false;
  rootProps.onClickCapture({ detail: 1, target: media, defaultPrevented: false, preventDefault() { prevented = true; }, stopPropagation() { stopped = true; } });
  assert.equal(prevented || stopped, false, 'Normal video click after menu dismissal passes through');

  // Clicking a control button while menuOpen is true is not swallowed by the video-dismiss guard.
  state.menuOpen = true;
  rootProps.onPointerDownCapture({ isPrimary: true, button: 0, pointerId: 3, pointerType: 'mouse', clientX: 10, clientY: 10, target: button, defaultPrevented: false });
  state.menuOpen = false;
  prevented = false; stopped = false;
  rootProps.onClickCapture({ detail: 1, target: button, defaultPrevented: false, preventDefault() { prevented = true; }, stopPropagation() { stopped = true; } });
  assert.equal(prevented || stopped, false, 'Clicking a non-video control while a menu is open still works');
}

// 3. PlayerContextMenu: contextmenu opens/repositions cleanly, syncs menuOpen, respects touch and inputs.
{
  const host = hooks();
  const listeners = new Map();
  const menuOpenHistory = [];
  const dispatched = [];
  const statsToggles = [];
  let paused = false;
  let statsOpen = false;
  let highlightResets = 0;

  class Element {
    constructor(tag = 'div') { this.tag = tag; }
    closest(selector) {
      if (selector.includes('media-player') && this.tag === 'player') return this;
      if (selector.includes('input') && this.tag === 'input') return this;
      return null;
    }
    querySelector() { return null; }
    getBoundingClientRect() { return { left: 10, top: 20, width: 800, height: 450 }; }
    addEventListener(type, fn) { listeners.set(type, fn); }
    removeEventListener(type, fn) { if (listeners.get(type) === fn) listeners.delete(type); }
    focus() {}
  }

  const playerEl = new Element('player');
  const inputEl = new Element('input');
  const videoEl = new Element('video');
  const anchorEl = { closest: () => playerEl };

  const { PlayerContextMenu } = load('components/player-context-menu.tsx', {
    react: host.react,
    'lucide-react': { GlassesIcon: 'Glasses', Maximize2Icon: 'Maximize', Minimize2Icon: 'Minimize', PauseIcon: 'Pause', PictureInPicture2Icon: 'PipExit', PictureInPictureIcon: 'Pip', PlayIcon: 'Play' },
    'media-chrome/react/media-store': {
      MediaActionTypes: { MEDIA_PLAY_REQUEST: 'PLAY', MEDIA_PAUSE_REQUEST: 'PAUSE', MEDIA_ENTER_FULLSCREEN_REQUEST: 'FULLSCREEN', MEDIA_EXIT_FULLSCREEN_REQUEST: 'EXIT_FULLSCREEN', MEDIA_ENTER_PIP_REQUEST: 'PIP', MEDIA_EXIT_PIP_REQUEST: 'EXIT_PIP' },
      useMediaDispatch: () => action => dispatched.push(action),
      useMediaSelector: selector => selector({ mediaPaused: paused }),
    },
    '@/components/ui/dropdown-menu': {
      DropdownMenu: 'DropdownMenu',
      DropdownMenuContent: 'DropdownMenuContent',
      DropdownMenuGroup: 'DropdownMenuGroup',
      DropdownMenuItem: 'DropdownMenuItem',
      DropdownMenuLabel: 'DropdownMenuLabel',
      DropdownMenuTrigger: 'DropdownMenuTrigger',
    },
    '@/components/ui/media-player': {
      useSetMediaPlayerMenuOpen: () => open => menuOpenHistory.push(open),
    },
    '@/components/use-action-menu-highlight': {
      useActionMenuHighlight: () => ({ groupProps: {}, highlightElement: null, resetHighlight: () => highlightResets++ }),
    },
    '@/components/arc/floating-surface.module.css': { default: { surface: 'glass-surface' } },
    '@/components/player-settings-menu.module.css': { default: { settingsMenu: 'settings-menu' } },
  }, { Element });

  let pip = false;
  const render = () => {
    const tree = host.render(PlayerContextMenu, {
      pip,
      stats: { open: statsOpen, onOpenChange: next => { statsOpen = next; statsToggles.push(next); } },
    });
    const triggerSpan = tree.props.children[0].props.children;
    if (triggerSpan.props.ref) triggerSpan.props.ref.current = anchorEl;
    host.flush();
    return tree;
  };

  let tree = render();
  assert.equal(tree.props.open, false);

  const fire = (type, event) => listeners.get(type)?.(event);
  const makeContextEvent = (extra = {}) => ({
    defaultPrevented: false, button: 2, ctrlKey: false, clientX: 110, clientY: 140, target: videoEl,
    preventDefault() { this.defaultPrevented = true; },
    ...extra,
  });

  // Touch long-press stays with hold-to-speed.
  fire('pointerdown', { pointerType: 'touch' });
  const touchCtx = makeContextEvent({ pointerType: 'touch', button: 0 });
  fire('contextmenu', touchCtx);
  assert.equal(touchCtx.defaultPrevented, false, 'Touch long-press must not open context menu');
  tree = render();
  assert.equal(tree.props.open, false);

  // Keyboard context menu after touch still opens centered in the player.
  fire('keydown', { key: 'F10', shiftKey: true });
  const keyCtx = makeContextEvent({ pointerType: '', button: -1, clientX: 0, clientY: 0 });
  fire('contextmenu', keyCtx);
  assert.equal(keyCtx.defaultPrevented, true, 'Keyboard contextmenu opens Navigator menu after touch');
  tree = render();
  assert.equal(tree.props.open, true);
  assert.deepEqual({ ...tree.props.children[0].props.children.props.style }, { left: 400, top: 225 });
  assert.equal(menuOpenHistory.at(-1), true, 'Opening context menu sets MediaPlayer menuOpen');
  const firstKey = tree.props.children[1].key;

  // Second right-click at a new location updates anchor position AND increments content key.
  fire('pointerdown', { pointerType: 'mouse' });
  const secondCtx = makeContextEvent({ pointerType: 'mouse', clientX: 250, clientY: 300 });
  fire('contextmenu', secondCtx);
  assert.equal(secondCtx.defaultPrevented, true);
  tree = render();
  assert.deepEqual({ ...tree.props.children[0].props.children.props.style }, { left: 240, top: 280 });
  assert.notEqual(tree.props.children[1].key, firstKey, 'Second contextmenu increments content key to force Popper reposition');

  // Text inputs keep their native context menu.
  const inputCtx = makeContextEvent({ pointerType: 'mouse', target: inputEl });
  fire('contextmenu', inputCtx);
  assert.equal(inputCtx.defaultPrevented, false, 'Input elements keep native editing menu');

  // Menu items: Play/Pause, Fullscreen, Picture in picture (web only) and Stats for nerds.
  const menuItems = t => t.props.children[1].props.children[1].props.children.slice(1).filter(Boolean);
  let items = menuItems(tree);
  assert.equal(items.length, 3, 'Native playback hides Picture in picture');
  items[0].props.onSelect();
  items[1].props.onSelect();
  assert.deepEqual(dispatched.map(a => a.type), ['PAUSE', 'FULLSCREEN']);
  items[2].props.onSelect();
  assert.deepEqual(statsToggles, [true]);
  pip = true;
  tree = render();
  items = menuItems(tree);
  assert.equal(items.length, 4, 'Web playback offers Play, Fullscreen, Picture in picture and Stats for nerds');
  items[2].props.onSelect();
  assert.equal(dispatched.at(-1).type, 'PIP');

  // Closing the menu clears menuOpen and the hover highlight.
  tree.props.onOpenChange(false);
  tree = render();
  assert.equal(tree.props.open, false);
  assert.ok(highlightResets > 0, 'Closing the menu resets the hover highlight');
  assert.equal(menuOpenHistory.at(-1), false, 'Closing context menu clears MediaPlayer menuOpen');
}

console.log('PASS: macOS Control-click guard, menu-dismiss video click suppression, context menu repositioning, touch/keyboard/input handling and menuOpen sync');
