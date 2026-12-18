# Ask Navigator on Android: on-device model plan

Research date: 2026-12-13. Google's on-device AI APIs change often, so check the
sources at the end before you build on a detail here.

## Summary

- **Status (2026-12-13):** Ask Navigator on Android runs on **Gemini Nano
  only**, through the ML Kit GenAI Prompt API. This matches iOS, which runs
  only on Apple Intelligence (iPhone 15 Pro and later, iOS 26). Phones
  without Gemini Nano and function calling do not show Ask Navigator or its
  setting.
- **Result:** Gemini Nano passes **43 of the 49** shared eval cases on a
  Pixel 10 Pro XL (Tuned 31 of 36, Held-out 12 of 13), and 6 of 6
  follow-up cases. Median time 1.3 s, p90 1.7 s. iOS passes 47 of 49. See
  "Gemini Nano results".
- Use **ML Kit GenAI Prompt API** (`com.google.mlkit:genai-prompt`), which runs
  Gemini Nano through the AICore system service. It is the Android match for
  Apple's `SystemLanguageModel`: the system supplies the model, so the app
  ships no weights.
- Use the Prompt API's **function calling** with tools that the app builds at
  run time (`FunctionDeclaration`). Run the tool loop in our own code. The
  shared tools in `:core` (`AskNavigatorTools.kt`) already describe each tool
  as a name, a description and a JSON schema, so they map one to one.
- Do not use the ML Kit **Agent API** yet. It is a preview that works only when
  the phone's Google account is enrolled in the AICore Developer Preview, and
  it accepts only AppFunctions tools.
- Function calling needs **Gemini Nano 4**. The app never starts a preview
  model download.
- Open models with LiteRT-LM (Gemma 4 E2B, LFM2.5) were built, measured and
  then removed. They added a 2.6 GB download, a memory rule and about 58 MB
  to the APK, for phones that iOS would not support either. See "Open
  models: tried and removed".

## What is built

| Part | Where |
| --- | --- |
| Engine interface, availability, conversation | `app/.../ask/AskEngine.kt`, `AskEngines.kt`, `AskNavigatorConversation.kt` |
| Gemini Nano engine | `app/.../ask/engine/MlKitAskEngine.kt`. Stable model first. A preview model counts only when it is already on the phone. |
| Tool calls, context budget, tool actions | `app/.../ask/engine/AskToolCalls.kt`, `AskContextBudget.kt`, `app/.../ask/AskNavigatorActions.kt` |
| Overlay, account pill button, title page button, settings | `app/.../ui/ask/`, `AccountPill` in `ui/components/AccountButton.kt`, `TitleScreen`, `AskNavigatorSettingsSection` |
| Eval cases (49 from iOS, plus 6 follow-up cases) | `app/src/androidTest/.../ask/eval/AskEvalCases.kt` |
| Eval on a phone | `app/src/androidTest/.../ask/eval/AskEvalTest.kt` |

`AskEngines` maps the engine check to four states: checking, available,
preparing (AICore downloads Nano) and unsupported. The Ask button in the
account pill (top trailing edge of Home, Library and Downloads) and the
setting show only when the state is available or preparing.

Run the eval on a physical phone (the emulator has no AICore):

```sh
./gradlew :app:assembleDebug :app:assembleDebugAndroidTest
adb install -r app/build/outputs/apk/debug/app-debug.apk
adb install -r app/build/outputs/apk/androidTest/debug/app-debug-androidTest.apk
adb shell "am instrument -w -e class app.navigator.ask.eval.AskEvalTest \
  app.navigator.android.debug.test/androidx.test.runner.AndroidJUnitRunner"
adb pull /sdcard/Android/data/app.navigator.android.debug/files/ask-eval/
```

Do not use `connectedDebugAndroidTest` on a phone with data you want to keep.
It uninstalls the app after the run, which deletes its data. AICore answers
only the app in the foreground (`BACKGROUND_USE_BLOCKED`, error 30), so the
test opens the main screen. Keep the phone unlocked during the run.

## Gemini Nano results

The same 49 cases as iOS, greedy decoding, at most 300 output tokens, 4 tool
rounds. The follow-up cases run one or two earlier requests in the same
conversation and score only the last one. Device: Pixel 10 Pro XL, Android
17, AICore 26.11.12.6 (third-party experimental), model `nano-v4-fast`.

| Run | Passed (of 49) | Tuned | Held-out | Follow-up | Wrong actions | Median | p90 |
| --- | --- | --- | --- | --- | --- | --- | --- |
| First run | 41 | 30 of 36 | 11 of 13 | 4 of 5 (no director case yet) | 3 | 1.3 s | 1.7 s |
| After the play and director fix | **43** | 31 of 36 | 12 of 13 | 6 of 6 | 1 | 1.3 s | 1.7 s |
| iOS reference (Mac, first run) | 47 | | | | | 1.5 s | |

The play and director fix (2026-12-13) changed the shared instructions and
the show fact sheet:

- After a question, "play the third episode" called `episodeFacts` and the
  model said "Playing season 1, episode 3" without playing anything. The
  instructions now say to call `playTitle` or `playEpisode` for play, watch,
  start or put on, even right after a question, and to say a title is
  playing only when a play tool reports it. An example shows a play request
  after a question.
- A show's fact sheet lists its creators, so "who directed severance" got
  "Dan Erickson directed severance". The sheet now says that a show has no
  director for the whole show and that its creators are not its directors.
  Nano now answers "The show has no single director; each episode has its
  own director."

The 6 misses after the fix:

| Case | Group | What Nano did | Wrong action |
| --- | --- | --- | --- |
| episode from show | Tuned | `playTitle` with the episode name ("The Fly") as the title, then offered the title page | No |
| episode from show, typos | Tuned | The same | No |
| episode of on-screen show | Tuned | The same | No |
| start named episode | Tuned | Played the show (Breaking Bad), not the named episode | Yes |
| episode question words | Tuned | Sent "b99" as the title and found nothing | No |
| H named episode question | Held-out | Called no tool and said it had no information | No |

- Named episodes are the main weakness: 4 of the 6 misses. Nano treats the
  episode name as a title. Gemma 4 E2B made the same mistake, so the tool
  descriptions in `:core` are the place to fix it.
- The two "play" requests with a typo that opened the title page in the
  first run now play.
- The phone reports Nano 4 with features 1, 2, 4 and 5 (function calling is
  in the list) through an AICore build from the third-party experimental
  channel. A phone on the stable channel can report a different model.

## What the iOS feature needs

From `apple/Navigator/Ask/AskNavigatorConversation.swift` and
`apple/Evals/AskNavigatorOnDevice/README.md`:

| Need | iOS today |
| --- | --- |
| Tools | 6 tools: `playTitle`, `playEpisode`, `openTitlePage`, `titleFacts`, `episodeFacts`, `setAppearance`. Up to 4 optional arguments. |
| Prompt | Instructions plus tools: 1,091 tokens (Apple tokenizer). |
| Session | Multi-turn. On a context overflow, start a new session with the same screen and retry once. |
| Decoding | Greedy, at most 300 output tokens. |
| Output | Streamed reply text. Tools report activity, picked titles and the destination. |
| Availability | Available, needs Apple Intelligence, preparing (download), unsupported (hide the Ask button). |
| Warm-up | `prewarm()` when the overlay opens. |
| Quality | 47 of 49 eval cases pass with greedy decoding. Median 1.5 s on a Mac. |

## Options checked

| Option | Tool calling | Can ship to users now | Size in app | Verdict |
| --- | --- | --- | --- | --- |
| ML Kit Prompt API + function calling (Gemini Nano) | Yes. Run-time `FunctionDeclaration` or AppFunctions. Nano 4 only. | Prompt API is stable (1.0.0). Function calling is a preview and is experimental in the SDK. | None | **Use** |
| ML Kit Agent API (`genai-agent`) | Yes, with an automatic loop. Tools must be AppFunctions. | No. The device account must be in the AICore Developer Preview. | None | Revisit when it leaves preview |
| LiteRT-LM + Gemma 4 E2B | Yes (`@Tool`, `ToolSet`, `OpenApiTool`) | Yes | 2.6 GB download, about 2.9 GB of memory | Built and removed (see below) |
| LiteRT-LM + FunctionGemma 270M | Yes. Made for tool calls. | Yes | About 0.3 GB | No. It is not a chat model, so it cannot answer questions from fact sheets. |
| Firebase AI Logic hybrid | Not on device. Tool requests do not fall back to the cloud. | Experimental | None | No |

## Recommended design

### One engine interface

A small interface in `:app` keeps the UI apart from the engine:

- `AskEngine.prewarm()` when the overlay opens.
- `AskEngine.openSession(instructions, tools)` returns an `AskSession`.
- `AskSession.respond(prompt, options): Flow<String>` streams the reply.
  `close()` ends the session.
- `MlKitAskEngine.check()` reports usable, preparing or not usable, and
  `AskEngines` turns that into the availability the UI reads.

The only implementation is `MlKitAskEngine`. Tool behavior stays in
`AskNavigatorActions`, which is the port of `AskNavigatorActions.swift`.

### ML Kit engine

- **Client:** `Generation.getClient()` with the stable model. Read
  `getBaseModelName()` and log it, because different Nano versions answer
  differently.
- **Availability:** map `checkStatus()` and `getAvailableFeatures()`:
  - `AVAILABLE` and the features contain `Feature.FUNCTION_CALLING`: available.
  - `DOWNLOADABLE` or `DOWNLOADING`: preparing. Call `download()`.
  - `AVAILABLE` without `FUNCTION_CALLING`, or `UNAVAILABLE`: unsupported.
    Hide the Ask button and the setting.
- **Tools:** convert each `AskTool` to a `FunctionDeclaration` from
  `AskTool.arguments`: type `OBJECT`, one property per argument, and
  `required` from the required arguments. Check whether `FunctionSchema` takes
  enum values for `setAppearance`. If not, put "light, dark or system" in the
  description.
- **Loop:** keep the history as `List<Content>`. Send it with the tools. When
  the candidate has `functionCalls`, run each call through `AskTool.call` and
  add a `MODEL` turn with the calls and a `USER` turn with the
  `FunctionResponsePart`s. Then send again. Stop after 4 rounds. When a call
  names an unknown tool, reply with an error that lists the tool names, so the
  model can correct itself. Gemini Nano does not constrain tool names, so a
  near-miss name can occur.
- **Streaming:** use `generateContentStream`. Text streams as it is written,
  but a tool call arrives whole at the end of the stream.
- **Decoding:** temperature 0 (or `topK = 1`) and `maxOutputTokens = 300`, to
  match the iOS greedy setting.
- **Instructions:** send `AskNavigatorModel.instructions(onScreen)` as the
  system instruction (Nano 3 and later). Google suggests less than 150 words.
  Ours is about 250 words, so measure the latency before you shorten it. Do
  not combine system instructions with prefix caching.
- **Context:** the limit is about 4,000 tokens (read `getTokenLimit()`). iOS has
  8,192. Before each request, count the tokens with `countTokens()`. When the
  history is too long, drop the oldest turns. If the request still fails,
  start a new session and retry once, as iOS does.
- **Errors:** `GenAiException.ErrorCode.BUSY`: wait for `retryDelay`, then
  retry. `PER_APP_BATTERY_USE_QUOTA_EXCEEDED`: show a "busy, try later"
  message and do not retry. `BACKGROUND_USE_BLOCKED`: AICore allows requests
  only while the app is in the foreground.
- **Warm-up:** call `warmup()` when the overlay opens.
- **Lifecycle:** hold the client in a `ViewModel` and call `close()` in
  `onCleared()`.

## Device coverage

Function calling needs Gemini Nano 4. The function calling guide says Nano 4
is in production on the Galaxy Z Flip 8 and Z Fold 8. On other Nano 4 phones,
it is available through the preview model, which the user must opt in to in
Developer options. The ML Kit device list puts these phones in the Nano 4
group:

- Google Pixel 10 and 11 series
- Samsung Galaxy S25 and S26 series, Z Flip 7 and 8, Z Fold 7 and 8, Tab S12
- OnePlus 13, 13s, 15, 15R. OPPO Find X8, X9, X10, N5, N6. vivo X200 and X300
  series. Honor Magic 7 and 8. Motorola Razr Ultra and Edge 70 Pro. Others.

Pixel 9 (Nano 3) and the listed Xiaomi, POCO and realme phones (Nano 2) can run
the Prompt API but not function calling. Do not hard-code a device list. Check
`Feature.FUNCTION_CALLING` at run time, because Google moves phones to Nano 4
through AICore updates.

## Risks

- **Coverage.** Without a preview opt-in, few phones can use the feature today.
  Most Android users will not see Ask Navigator at first. This is a product
  decision: iOS also hides the feature on phones without Apple Intelligence.
- **Preview API.** Function calling can change without notice. Keep it behind
  the engine interface and pin the SDK version.
- **Smaller context.** 4,000 tokens holds fewer turns than iOS. Fact sheets
  are about 200 to 300 tokens each.
- **Quality.** Nano 4 passes 41 of 49 cases, 6 fewer than iOS. Our
  instructions and tool descriptions were tuned for Apple's model. A
  different Nano build (stable channel, other phones) can score differently.

## Open models: tried and removed

LiteRT-LM ran open models for phones without Nano. The engine, the model
download, the memory rule, a Mac eval harness and the OpenCL manifest
entries were removed on 2026-12-13. The results stay here in case the
decision changes.

| Model | Passed | Tuned | Held-out | Wrong actions | Median time | Ran on |
| --- | --- | --- | --- | --- | --- | --- |
| Gemma 4 E2B (2.6 GB) | 40 | 28 of 36 | 12 of 13 | 6 | 2.2 s | Mac CPU (LiteRT-LM desktop) |
| LFM2.5 1.2B int8 (1.25 GB) | 27 | 20 of 36 | 7 of 13 | 2 | 3.5 s | Emulator, 6 GB |
| LFM2.5 350M int8 (0.4 GB) | 17 | 14 of 36 | 3 of 13 | 7 | 1.2 s | Emulator |
| Qwen3 0.6B int4 | 0 of 15, stopped | | | | 7 to 12 s | Emulator |

- **Gemma 4 E2B** used `playTitle` with the episode name as the title, as
  Nano does, and called `openTitlePage` for some "play" requests.
- **LFM2.5 1.2B** often refused ("I can't play a series") and read unusual
  names badly. **LFM2.5 350M** did the wrong thing in 7 cases and made up a
  cast. **Qwen3 0.6B** wrote tool calls in a format LiteRT-LM does not read.
- **Not tried:** the Gemma 3 1B and 270M repositories are gated on Hugging
  Face. Granite 4.0 350M has a 1,280 token context, less than our prompt
  plus a reply. The Qwen3.5 0.8B LiteRT-LM chat template has no tool
  section.
- **Gemma 4 on the emulator** stopped with SIGILL in `libLiteRt.so` on an M4
  Mac, because the emulator reports SVE2, which the host cannot run.
- **Memory:** Gemma 4 E2B needs a phone that reports at least 6.5 GiB
  ("8 GB" phones). LFM2.5 1.2B needs 5 GiB ("6 GB" phones).
- **Weight cache:** LiteRT-LM writes a packed copy of the weights for the CPU
  in the cache folder (1.18 GB for LFM2.5 1.2B). Never load without it.
  Without the cache, each graph packs its own copy, and LFM2.5 1.2B grew to
  4.5 GB and was killed on a 6 GB emulator.
- **Cost in the app:** the LiteRT-LM library added about 58 MB to the debug
  APK (131 MB before the removal, 73 MB after).
- **Licenses:** Gemma 4 is Apache 2.0. LFM models use the LFM Open License
  v1.0.

## Next steps

1. Tune the `:core` tool descriptions for named episodes ("play the fly from
   breaking bad" must call `playEpisode` with the show and the episode
   name). Run the eval again and check that the held-out cases do not drop.
2. Run the eval on a phone with the stable Nano 4 model (Galaxy Z Flip 8 or
   Z Fold 8) when one is available, and record `baseModelName`.
3. Check the full Ask flow by hand on the Pixel: the Ask button shows in the account pill, a
   question gets an answer, and a "play" request starts playback.

## Sources

- ML Kit GenAI overview and device list: https://developers.google.com/ml-kit/genai
- Prompt API get started: https://developers.google.com/ml-kit/genai/prompt/android/get-started
- Function calling: https://developers.google.com/ml-kit/genai/prompt/android/function-calling
- Select a model: https://developers.google.com/ml-kit/genai/prompt/android/select-model
- Agent API: https://developers.google.com/ml-kit/genai/agent/android
- AICore Developer Preview: https://developers.google.com/ml-kit/genai/aicore-dev-preview
- Firebase AI Logic hybrid on Android: https://firebase.google.com/docs/ai-logic/hybrid/android/get-started
- LiteRT-LM on Android (tools): https://ai.google.dev/edge/litert-lm/android
- Gemma 4 E2B for LiteRT-LM: https://huggingface.co/litert-community/gemma-4-E2B-it-litert-lm
- FunctionGemma model card: https://gemma.ai/models/functiongemma/model-card
- Play for On-device AI: https://developer.android.com/google/play/on-device-ai
- Gemma 4 E2B tool-calling field report: https://github.com/google-ai-edge/LiteRT-LM/issues/2202
- AI Edge Gallery model list (memory per model): https://github.com/google-ai-edge/gallery/blob/main/model_allowlists/1_0_11.json
- LFM2.5 1.2B for LiteRT-LM: https://huggingface.co/litert-community/LFM2.5-1.2B-Instruct
- LFM Open License: https://www.liquid.ai/lfm-license
