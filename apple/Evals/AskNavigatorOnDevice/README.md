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

### Follow-up: "go to" (2026-12-11)

In the app, "go to pluribus" got the reply "I can't navigate to other
apps". The model knew "go to severance" but not Pluribus, which is newer
than its training, so it read the name as an app. One call-shape example
("go to tidewater": openTitlePage) fixed it. A rule that names you do not
know are still titles did not, so it was dropped. Six cases were added:
three "go to" and "take me to" requests and three other requests about
Pluribus.

| Measure | Before | After |
| --- | --- | --- |
| Greedy | 41 of 43 | 47 of 49 |
| 3 sampled runs, first 43 cases | 121 of 129 | 119 of 129 |
| 3 sampled runs, all 49 cases | | 137 of 147 (93%) |
| Wrong actions | 0 | 0 |
| Prompt size | 1,069 tokens | 1,091 tokens |
| Median / p90 time, greedy | 1.55 s / 2.06 s | 1.51 s / 2.07 s |

The two fewer sampled passes on the first 43 cases are the typo request
"plya the fly frm breaking bad" (one more miss) and one "H episode on
screen" miss. Both cases passed in greedy runs.

Remaining new failures:

- "play the fly" with Breaking Bad on screen plays nothing: the model reads
  it as the 1986 film, which is not in the mock library.
- "b99" is not expanded to Brooklyn Nine-Nine.
- Greedy decoding in the iOS simulator does not always match the Mac run.
  In the app, "plya the fly frm breaking bad" once sent the whole phrase
  as the title.

### Follow-up: play after a question, no director for a show (2026-12-13)

Two problems were found on Android with Gemini Nano. iOS uses the same
instructions text.

- After a question such as "who directed severance", the request "play
  the third episode" sometimes got a reply such as "Playing season 1,
  episode 3", but nothing played.
- A show's fact sheet lists only creators, so "who directed severance" got
  "Dan Erickson directed Severance". Dan Erickson is the creator.

The fix is the same text as Android:

- Two instruction sentences: for play, watch, start or put on, call
  playTitle or playEpisode, even right after a question. Say a title is
  playing only when a play tool reports it.
- One example: after a question about tidewater, "play the second
  episode".
- A show's fact sheet without a Director credit gets the line "Directors:
  none for the whole show, each episode has its own. The creators are not
  its directors."

A case can now list earlier requests (`before`). They run in the same
session. Only the last request is scored and timed. Six "Follow-up" cases
were added. The mock gives shows the new director line in both columns.

| Measure | Before | After |
| --- | --- | --- |
| Greedy, all 55 | 52 | 52 |
| Tuned, 36 | 34 | 33 |
| Held-out, 13 | 13 | 13 |
| Follow-up, 6 | 5 | 6 |
| Wrong actions | 0 | 0 |
| Prompt size | 1,091 tokens | 1,157 tokens |
| Median / p90 time, greedy | 1.57 s / 2.25 s | 1.60 s / 1.99 s |

- Before, "ok put it on" after "how long is dune part two" sent the title
  "Dune" with the episode name "Dune Part Two", and nothing played. After,
  Dune: Part Two plays.
- With the old text and no director line, "who directed severance" got
  "Dan Erickson directed Severance." With the line, the reply says that
  Dan Erickson created it and each episode has its own director.
- Regression: "plya the fly frm breaking bad" now sends the whole phrase
  as the title. In 10 sampled runs, it passed 10 times with the old text
  and 2 times with the new text. Removing any one of the three instruction
  changes did not bring it back (0 to 4 of 10). The text was kept as
  Android ships it.
- Times vary with machine load. Other builds ran during part of these
  runs.
