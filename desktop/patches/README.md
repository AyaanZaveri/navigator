# Patched dependencies

## aiostreams-thumbs

`aiostreams-thumbs/` is a copy of the `thumbs` crate from
[AIOStreams/media](https://github.com/AIOStreams/media) at commit
`87dee2ccd7c39aa9baf1e739292e14fa9f0d8ec7`. `Cargo.toml` replaces the git
crate with this copy through `[patch]`. The license is AGPL-3.0-only, the same
as upstream (`../licenses/AIOStreams-media-AGPL-3.0.txt`).

Changes from upstream:

- `src/decode.rs`: open each decoder with `flags=+low_delay+output_corrupt`.
  Blu-ray AVC uses open GOPs, and its keyframes can be non-IDR I-frames with
  no recovery-point SEI. libavcodec does not output such a picture by default,
  because it cannot mark it as recovered. A thumbnail decodes one keyframe on
  its own, so it got no frame and the seek bar showed "Preview unavailable".
  The picture is intra-coded, so it is complete.
- `src/lib.rs`: size a keyframe read just above the 75th percentile of
  recent keyframes, not 40% above it. While a high-bitrate title plays on a
  slow link, the extra bytes on every keyframe take longer than one more
  request for the few larger keyframes.
- `Cargo.toml`: workspace fields are written out, and the `thumbs-bench`
  binary and its `bench` feature are removed.

Remove this copy when upstream makes the same changes, and point `Cargo.toml`
back at the git revision.
