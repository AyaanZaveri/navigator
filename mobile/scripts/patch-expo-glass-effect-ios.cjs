const { createHash } = require('node:crypto');
const { readFileSync, writeFileSync } = require('node:fs');
const { dirname, join } = require('node:path');

// Backport the two official Expo GlassView lifecycle fixes missing from
// the 56.0.4 npm tarball. No public API or other native files change.
// https://github.com/expo/expo/pull/48994 (defer first effect until visible)
// https://github.com/expo/expo/pull/52000 (clear effect before recycling)
const expoGlassEffectVersion = '56.0.4';
const originalHash = '2af91d20d8edfaa91c7225a89eabf0c6f8d1adb06093874938d70651ef6af638';
const patchedHash = 'cd14fea49a00c43727bfd8aa670f829b1d41d431f55c35cec1b6fdadf57a8429';
const sourceEdits = [
  [`  private var isMounted = false

`, `  private var isMounted = false
  private var visibilityLink: CADisplayLink?

`],
  [`  override public func layoutSubviews() {
    super.layoutSubviews()
    if !isMounted {
      isMounted = true
      // Clear the stale effect before re-applying so UIKit fully tears down
      // the old UIGlassEffect, otherwise re-assigning does not render GlassView correctly.\x20
      // https://github.com/expo/expo/issues/43732
      glassEffectView.effect = UIVisualEffect()
      updateEffect()
    }
  }

`, `  override public func layoutSubviews() {
    super.layoutSubviews()
    guard !isMounted, isGlassEffectAvailable() else {
      return
    }
    if isEffectRenderable {
      installEffect()
    } else {
      waitForVisibility()
    }
  }

  // UIKit silently skips the glass effect when the view's opacity is low,
  // and never installs it again.
  private var isEffectRenderable: Bool {
    guard window != nil else {
      return false
    }
    var opacity: CGFloat = 1
    var view: UIView? = self
    while let current = view {
      if current.isHidden {
        return false
      }
      opacity *= current.alpha
      view = current.superview
    }

    // This number was chosen through trial and error.
    // If adjusting it, be sure to test on various real devices.
    return opacity > 0.02
  }

  private func installEffect() {
    isMounted = true
    stopWaitingForVisibility()
    // Clear the stale effect before re-applying so UIKit fully tears down
    // the old UIGlassEffect, otherwise re-assigning does not render GlassView correctly.
    // https://github.com/expo/expo/issues/43732
    glassEffectView.effect = UIVisualEffect()
    updateEffect()
  }

  private func waitForVisibility() {
    guard visibilityLink == nil else {
      return
    }
    let link = CADisplayLink(target: WeakDisplayLinkProxy(self), selector: #selector(WeakDisplayLinkProxy.tick))
    link.add(to: .main, forMode: .common)
    visibilityLink = link
  }

  fileprivate func onVisibilityTick() {
    if isEffectRenderable {
      // UIGlassEffect must be created in layoutSubviews
      setNeedsLayout()
    }
  }

  private func stopWaitingForVisibility() {
    visibilityLink?.invalidate()
    visibilityLink = nil
  }

  deinit {
    visibilityLink?.invalidate()
  }

`],
  [`  public override func didMoveToWindow() {
    super.didMoveToWindow()
    if (self.window == nil) {
      isMounted = false
    } else {
      // https://github.com/expo/expo/issues/43732
      // UIGlassEffect must be created during layoutSubviews
      // creating it in didMoveToWindow does not render correctly.
      // layoutSubviews may not fire on re-entry if the geometry hasn't changed,
      // so explicitly request a layout pass to re-apply the glass effect.
      setNeedsLayout()
    }
  }

`, `  public override func willMove(toWindow newWindow: UIWindow?) {
    super.willMove(toWindow: newWindow)
    // A glass removed while its effect is live leaves state on its superview that stops
    // a later glass from rendering when that view is recycled into its content.
    if newWindow == nil {
      glassEffectView.effect = UIVisualEffect()
    }
  }

  public override func didMoveToWindow() {
    super.didMoveToWindow()
    if (self.window == nil) {
      isMounted = false
      stopWaitingForVisibility()
    } else {
      // https://github.com/expo/expo/issues/43732
      // UIGlassEffect must be created during layoutSubviews
      // creating it in didMoveToWindow does not render correctly.
      // layoutSubviews may not fire on re-entry if the geometry hasn't changed,
      // so explicitly request a layout pass to re-apply the glass effect.
      setNeedsLayout()
    }
  }

`],
  [`  public override func unmountChildComponentView(_ childComponentView: UIView, index: Int) {
    childComponentView.removeFromSuperview()
  }
}
`, `  public override func unmountChildComponentView(_ childComponentView: UIView, index: Int) {
    childComponentView.removeFromSuperview()
  }
}

// Use a weak proxy so CADisplayLink does not retain the view
private final class WeakDisplayLinkProxy: NSObject {
  private weak var view: GlassView?

  init(_ view: GlassView) {
    self.view = view
  }

  @objc func tick() {
    view?.onVisibilityTick()
  }
}
`]
];
const hashSource = source => createHash('sha256').update(source).digest('hex');

function patchExpoGlassEffectIos(packageRoot) {
  const { version } = JSON.parse(readFileSync(join(packageRoot, 'package.json'), 'utf8'));
  if (version !== expoGlassEffectVersion) {
    throw new Error(`Expo Glass Effect iOS patch expects ${expoGlassEffectVersion}, found ${version}. Review the backport before upgrading.`);
  }
  const swiftPath = join(packageRoot, 'ios', 'GlassView.swift');
  let source = readFileSync(swiftPath, 'utf8');
  if (hashSource(source) === patchedHash) return;
  if (hashSource(source) !== originalHash) {
    throw new Error('Expo Glass Effect iOS patch: unexpected GlassView.swift. Review the backport before upgrading.');
  }
  for (const [before, after] of sourceEdits) {
    if (source.split(before).length !== 2) throw new Error('Expo Glass Effect iOS patch: unexpected source anchor.');
    source = source.replace(before, after);
  }
  if (hashSource(source) !== patchedHash) throw new Error('Expo Glass Effect iOS patch: result does not match upstream.');
  writeFileSync(swiftPath, source);
}

if (require.main === module) {
  patchExpoGlassEffectIos(dirname(require.resolve('expo-glass-effect/package.json')));
}
module.exports = { patchExpoGlassEffectIos, expoGlassEffectVersion, originalHash, patchedHash, sourceEdits, hashSource };
