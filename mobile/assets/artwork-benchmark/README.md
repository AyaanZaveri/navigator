# Artwork renderer benchmark fixture

`fixture.json` contains two JPEG images encoded as base64: a deterministic synthetic 1280 × 720 scene and the same scene resized to 300 × 169. The image has textured upper regions, broad color transitions and contrasting features at the lower edge to exercise the episode glass extension. The source is not a downloaded title image.

The diagnostic route copies the original bytes to unique local paths before measuring each cold derivative. The current episode renderer uses the smaller JPEG, which reproduces the size of its normal provider request. All fixture bytes are bundled with the app, so the benchmark does not depend on network access or a provider's image cache.
