# Ask Navigator on-device eval

This harness tests whether Apple's on-device model (FoundationModels) can run
Ask Navigator's core requests in the Swift app. It uses a fixed catalog, so it
tests tool choice and arguments, not metadata quality.

## Run

```sh
cd apple/Evals/AskNavigatorOnDevice
swift build -c release
./.build/release/AskEval on-device 1 v2   # backend, runs, tool set
```

- `v1` uses 12 fine-grained tools, like the web app (`searchMedia`, then `playMedia` with an ID).
- `v2` uses 8 intent tools. The model passes titles as the user said them,
  and Swift code resolves the title, detects ambiguity and formats numbers.
- With 1 run, decoding is greedy. With more runs, it uses default sampling.
- `private-cloud` needs the `com.apple.developer.private-cloud-compute`
  entitlement. A plain command-line build fails with ModelManagerError 1046.

## Results (2026-12-10, macOS 27.3, AFM 3 Core Advanced, 8,192-token context)

40 cases: 28 tuning cases and 12 held-out phrasings.

| Tool set | Passed | Median | p90 |
| --- | --- | --- | --- |
| v1, greedy | 29/40 | 2.6 s | 3.8 s |
| v2, greedy | 37/40 | 1.4 s | 1.9 s |
| v2, 3 sampled runs | 108/120 | 1.4 s | 2.1 s |

Fixed prompt size: v1 is 1,466 tokens. v2 is 879 tokens. The web system
prompt alone is 2,618 tokens.

Remaining v2 failures:

- "open the dark knight" plays the movie instead of opening its page.
- "play his newest movie" names the right movie but does not play it.
- "play the bear fishes" puts the episode name in the title.
- With sampling, a question about the current scene sometimes seeks the video.

Latency was measured on a Mac, not on an iPhone.
