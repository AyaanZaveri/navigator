# Mobile language flags

The local `flags.json` bundle is generated from the web player's vendored
`public/flags/3x2` SVGs (country-flag-icons 1.6.20, MIT). It contains each country
asset once and a map of representative language assets. The flags are decorative;
an explicit region takes priority and no regional dialect is inferred.

Regenerate after changes to the web flag assets with:

```sh
node mobile/scripts/generate-track-flags.mjs
```
