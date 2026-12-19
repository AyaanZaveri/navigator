# backdrop (vendored)

Kyant0/backdrop v2.0.0, Copyright 2025 Kyant0, under the
[Apache License 2.0](https://www.apache.org/licenses/LICENSE-2.0).
Source: https://github.com/Kyant0/backdrop

The copy came from kushagrasinghx/BitChord (GPL-3.0), which compiles it as
source because the published AAR crashed with newer Compose, and which added a
resolution scale (`backdropScale`) and an exported glass layer
(`exportedBackdrop`). Navigator renamed the package and replaced
`asFrameworkPaint()` with `nativePaint`. Use it through
`app.navigator.ui.components.liquidGlass`, not directly.
