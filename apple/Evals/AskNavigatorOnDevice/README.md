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

## Shipped tools: old rules vs model-only (AskEvalShipped)

`AskEvalShipped` runs the exact tools and instructions the app ships, from
NavigatorKit (`AskNavigatorModel`), against a small mock library that records
what each call would play, open or look up. `Legacy.swift` keeps the approach
from commit 6a8fe8f9 for comparison: one play tool plus code rules that read
the typed request (a play-word list, an episode code reader, an "X from Y"
split and a field repair).

```sh
swift build -c release --product AskEvalShipped
./.build/release/AskEvalShipped new 1    # approach (new|old), runs, optional name filter
./.build/release/AskEvalShipped old 3
```

Each run writes `results-<approach>-<greedy|sampled3>.json`. A case passes
when the visible action (play, open or appearance) is exactly the expected
one, any expected look-up happened, and the reply has the expected words.
13 held-out cases were written before either approach ran and were not used
to tune the prompt.

### Results (2026-12-10, macOS 27.3, AFM 3 Core Advanced)

| Measure | New (model decides) | Old (code rules) |
| --- | --- | --- |
| Greedy, all 43 | 41 (95%) | 34 (79%) |
| Greedy, 13 held-out | 13 (100%) | 9 (69%) |
| 3 sampled runs, 129 | 121 (94%) | 101 (78%) |
| Wrong actions, sampled | 0 | 1 |
| Median / p90 time | 1.55 s / 2.06 s | 1.31 s / 1.69 s |
| Prompt size | 1,069 tokens | 791 tokens |

The old play-word list stopped typed requests such as "wtch interstellar"
and "plya the fly frm breaking bad". The new tools are about 0.25 s slower,
because the prompt is larger.

Remaining new failures:

- "play the fly" with Breaking Bad on screen plays nothing: the model reads
  it as the 1986 film, which is not in the mock library.
- "b99" is not expanded to Brooklyn Nine-Nine.
- Greedy decoding in the iOS simulator does not always match the Mac run.
  In the app, "plya the fly frm breaking bad" once sent the whole phrase
  as the title.
