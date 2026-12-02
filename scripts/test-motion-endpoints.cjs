const assert = require('node:assert/strict');
const fs = require('node:fs');
const postcss = require('postcss');
const { load, hooks } = require('./test-support/react-hooks.cjs');

(async () => {
    const { compile } = await import('@tailwindcss/node');
    const button = fs.readFileSync('components/ui/button.tsx', 'utf8');
    const candidates = [...button.matchAll(/"([^"\n]+)"/g)].flatMap(match => match[1].split(/\s+/));
    const compiler = await compile('@import "tailwindcss";', { base: process.cwd(), onDependency() {} });
    const css = compiler.build(candidates);
    for (const scale of ['1', '0.97']) {
        assert.ok(css.includes(`transform: translateZ(0) scale(${scale})`), `Button CSS must animate the explicit ${scale} transform endpoint`);
    }
    assert.ok(button.includes('box-shadow,transform]'), 'Button press transition owns transform in both directions');
    assert.ok(!button.includes('data-[pressed=true]:scale-'), 'No independent scale property is introduced on press');

    const titleCss = postcss.parse(fs.readFileSync('components/media-page/title-detail.module.css', 'utf8'));
    const rules = new Map();
    titleCss.walkRules(rule => rules.set(rule.selector, rule));
    const value = (selector, property) => rules.get(selector)?.nodes.find(node => node.prop === property)?.value;
    const motion = '(prefers-reduced-motion: no-preference)';
    assert.equal(value('.wordmarkLink > *', 'transform'), 'translateZ(0) scale(1)');
    assert.equal(value('.wordmarkLink > *', 'transition'), 'transform 150ms var(--ease-out)');
    assert.equal(rules.get('.wordmarkLink > *').parent.params, motion);
    assert.equal(value('.wordmarkLink:active > *', 'transform'), 'translateZ(0) scale(0.98)', 'Press scales the logo itself, not the link hit target');
    assert.equal(rules.get('.wordmarkLink:active > *').parent.params, motion, 'Press is available on touch and mouse, with reduced motion respected');
    assert.equal(value('.wordmarkLink:hover:not(:active) > *', 'transform'), 'translateZ(0) scale(1.01)', 'The normal hover cannot override the pressed endpoint');
    assert.equal(rules.get('.wordmarkLink:hover:not(:active) > *').parent.params,
        '(hover: hover) and (pointer: fine) and (prefers-reduced-motion: no-preference)');
    assert.equal(value('.wordmarkLink', 'transform'), undefined, 'The anchor and its global keyboard focus ring stay fixed');

    // Verify the actual shared frame still uses the interactive logo to return
    // from any episode route to the series page, with its accessible name.
    const h = hooks();
    const { SeriesDetailsFrame } = load('components/media-page/series-details-frame.tsx', {
        react: h.react, 'react/jsx-runtime': h.jsx,
        '@/components/media-page/title-detail.module.css': { wordmarkLink: 'wordmarkLink' },
        '@/components/media-page/backdrop-transition.module.css': {},
        '@/components/media-page/poster-image': { PosterImage: 'poster' },
        '@/components/media-page/backdrop-transition': { BackdropTransition: 'transition' },
        '@/components/vibrant-aurora-background': { VibrantAuroraBackground: 'aurora' },
        '@/components/hero-wordmark': { HeroWordmark: 'wordmark' },
        '@/components/intent-link': { IntentLink: 'intent-link' },
        '@/components/media-page/backdrop-image': { BackdropImage: 'backdrop' },
    });
    const title = { id: 'tt123', type: 'series', name: 'Fixture show', logo: '/logo.png' };
    const find = (node, type) => {
        if (!node || typeof node !== 'object') return;
        if (node.type === type) return node;
        for (const child of [node.props?.children].flat(Infinity)) {
            const found = find(child, type);
            if (found) return found;
        }
    };
    const tree = SeriesDetailsFrame({ show: title, children: 'Episode details' });
    const link = find(tree, 'intent-link');
    assert.equal(link.props.href, '/series/tt123');
    assert.equal(link.props['aria-label'], 'Go to Fixture show series page');
    assert.match(link.props.className, /\bwordmarkLink\b/);
    assert.match(link.props.className, /pointer-events-auto/);
    assert.equal(link.props.children.type, 'wordmark');
    console.log('PASS: stable button and series-logo transform endpoints, gated hover and press, fixed keyboard focus and series navigation');
})().catch(error => { console.error(error); process.exitCode = 1; });
