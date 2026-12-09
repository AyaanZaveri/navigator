# Mobile language flags

The local `flags.json` bundle is generated from the web player's vendored
`public/flags/circle` SVGs (Circle Flags v2.8.0, MIT) and the language map in
`lib/media/track-flags.ts`. It contains each country asset once and a map of
representative language flags with English names. The flags are decorative;
an explicit region takes priority and no regional dialect is inferred.

Regenerate after changes to the web flag assets or language map with:

```sh
node mobile/scripts/generate-track-flags.mjs
```
