# Navigator identity

Approved on 12 December 2026. Use the [full logo](navigator-lockup.svg) when the mark and name appear together. Scale it as one piece to preserve the spacing.

<picture>
  <source media="(prefers-color-scheme: dark)" srcset="png/navigator-lockup-white.png">
  <img src="png/navigator-lockup-ink.png" width="460" alt="Navigator with the Spindle S11 mark">
</picture>

## Artwork

| Artwork | SVG master | Transparent PNG | Size in pixels |
| --- | --- | --- | --- |
| Full logo | [Lockup](navigator-lockup.svg) | [Ink](png/navigator-lockup-ink.png) · [White](png/navigator-lockup-white.png) | 4096 × 961 |
| Spindle alone | [Mark](navigator-mark.svg) | [Ink](png/navigator-mark-ink.png) · [White](png/navigator-mark-white.png) | 1024 × 1024 |
| Name alone | [Wordmark](navigator-wordmark.svg) | [Ink](png/navigator-wordmark-ink.png) · [White](png/navigator-wordmark-white.png) | 4096 × 964 |

All three SVGs use `currentColor`. The lettering consists of outlines, so it needs no installed font. The play triangle is a transparent cutout. Keep the `evenodd` fill rule.

## GitHub banners

The README uses the [2048 × 512 animated banner](../../docs/media/navigator-banner.avif) when the reader allows motion. Use the [4096 × 1024 still](../../docs/media/navigator-banner.png) for reduced motion and as the fallback. It shows the opening pose of the seven-second loop. Use the [1280 × 640 social preview](../../docs/media/navigator-social-preview.png) for shared links.

Center the visible logo and subtitle as one group. Keep the title fixed and the smoke steady. Use a faint tint of Navigator teal in the haze on the right. Stagger the gusts so the sand rises and settles across the width, with lower arcs below the subtitle and higher arcs at the sides.

In the [animated film cover](../../docs/media/navigator-iphone-ipad.avif), the haze drifts up and to the right. Keep the lighting, devices, screens and lettering fixed. Use the still cover for reduced motion and as the fallback. Both versions link to the same film.

For the README banner and [iPhone and iPad film cover](../../docs/media/navigator-iphone-ipad.png), set the corner radius to 1/64 of the image width. That gives the banner a 64 px radius and the cover a 30 px radius. Export transparent corners so both images work on light and dark backgrounds. Keep the masters and social preview square at the corners.

## Approved settings

| Element | Setting |
| --- | --- |
| Mark | Spindle S11 (Type Match) |
| Tip and play corner radii | 3.2 units on a 100 × 100 grid |
| Wordmark | Sunghyun Sans SemiBold (600) with the original kerning |
| Letter spacing | −0.02em between letters |
| Mark canvas | 1.30em square, relative to the wordmark font size |
| Horizontal gap | 0.16em from the rightmost tip to the left edge of the N |

At this scale, the radius of each tip closely matches the corner of the N. The spindle curves away from the N, so the gap opens to about 0.30em halfway down the letter. In the blind comparison, 0.12em crowded the tip and 0.20em looked loose at large sizes. The selected 0.16em kept the two shapes together at both sizes.

## Recreate the exports

Open `docs/identity/spindle.html` in the Navigator repository. Select the settings above and save the full logo, icon and wordmark. The study includes the Sunghyun Sans outlines. The font license is in `app/fonts/sunghyun-sans/LICENSE`.

For PNGs, render each SVG at the listed width with a transparent background. Use ink (`#27272A`) on light surfaces and white (`#FFFFFF`) on dark surfaces. Keep the original viewBox and aspect ratio.
