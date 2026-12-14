# Ask Navigator on Android: on-device model plan

Research date: 2026-12-13. Google's on-device AI APIs change often, so check the
sources at the end before you build on a detail here.

## Summary

- **Status (2026-12-13):** both engines are built on `android-port`. Gemini
  Nano (ML Kit Prompt API) comes first. Phones without a Nano that calls
  functions download an open model and run it with LiteRT-LM. Phones with
  too little memory for an open model do not show Ask Navigator.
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
- Function calling needs **Gemini Nano 4**. Today that is a small set of
  phones without a preview opt-in. The app never starts a preview model
  download, so most Nano 4 phones use the open model for now.
- The open model is **Gemma 4 E2B** on phones with 8 GB of memory and
  **LFM2.5 1.2B** on phones with 6 GB. Gemma passed 40 of the 49 eval cases,
  LFM2.5 1.2B passed 27. See "Open model results".
- Nano is not measured yet. The emulator cannot run AICore. Run the eval on a
  physical Nano 4 phone (see "Next steps").

## What is built

| Part | Where |
| --- | --- |
| Engine interface, availability order, conversation | `app/.../ask/AskEngine.kt`, `AskEngines.kt`, `AskNavigatorConversation.kt` |
| Gemini Nano engine | `app/.../ask/engine/MlKitAskEngine.kt`. Stable model first. A preview model counts only when it is already on the phone. |
| Open model engine | `app/.../ask/engine/LiteRtAskEngine.kt`. CPU, greedy decoding, our own tool loop, the weight cache in `cacheDir/litertlm`. |
| Open model list and memory rule | `app/.../ask/engine/AskOpenModel.kt` (`AskOpenModels.all`, `choose`) |
| Model download | `app/.../ask/engine/AskModelStore.kt`. Size and SHA-256 checks, resume, free space check. |
| Overlay, launcher, title page button, settings | `app/.../ui/ask/`, `MainTabView`, `TitleScreen`, `AskNavigatorSettingsSection` |
| Eval cases (49, from iOS) | `askeval/src/main/.../AskEvalCases.kt` |
| Eval on a phone or the emulator | `app/src/androidTest/.../ask/eval/AskEvalTest.kt` |
| Eval on the Mac (LiteRT-LM desktop build) | `askeval/src/test/.../host/HostAskEvalTest.kt` |
| Open model smoke test (load time, memory, speed) | `app/src/androidTest/.../ask/engine/LiteRtAskEngineSmokeTest.kt` |

Run the eval:

```sh
# on a phone or the emulator: the engine the app picks, or one named model
./gradlew :app:connectedDebugAndroidTest \
  -Pandroid.testInstrumentationRunnerArguments.class=app.navigator.ask.eval.AskEvalTest \
  -Pandroid.testInstrumentationRunnerArguments.askEngine=gemini-nano   # or askModel=lfm2.5-1.2b

# on the Mac, for a .litertlm file (needs JDK 25, which Gradle downloads)
./gradlew :askeval:test -PaskModelPath=/path/to/gemma-4-E2B-it.litertlm
```

`connectedDebugAndroidTest` uninstalls the app after the run, which deletes
its data. On a phone with data you want to keep, add
`-Pandroid.injected.androidTest.leaveApksInstalledAfterRun=true`, or install
the two APKs with `adb install -r` and start the test with `am instrument`.
AICore answers only the app in the foreground, so keep the phone unlocked.

## Open model results

The same 49 cases, greedy decoding, at most 300 output tokens, 4 tool rounds.
iOS (Apple's on-device model) passes 47.

| Model | Passed | Tuned | Held-out | Wrong actions | Median time | Ran on |
| --- | --- | --- | --- | --- | --- | --- |
| Gemma 4 E2B (2.6 GB) | **40** | 28 of 36 | 12 of 13 | 6 | 2.2 s | Mac CPU (LiteRT-LM desktop) |
| LFM2.5 1.2B int8 (1.25 GB) | 27 | 20 of 36 | 7 of 13 | 2 | 3.5 s | Emulator, 6 GB |
| LFM2.5 350M int8 (0.4 GB) | 17 | 14 of 36 | 3 of 13 | 7 | 1.2 s | Emulator |
| Qwen3 0.6B int4 | 0 of 15, stopped | | | | 7 to 12 s | Emulator |

- **Gemma 4 E2B** misses: it uses `playTitle` with the episode name as the
  title ("play the fly from breaking bad"), and it calls `openTitlePage` for
  some "play" requests. Tool description changes in `:core` could fix some of
  this, but the same text goes to Nano. Measure Nano first.
- **LFM2.5 1.2B** often refuses ("I can't play a series") and reads unusual
  names badly ("in a holidaze" became "holiday movie"). It rarely does a
  wrong action.
- **LFM2.5 350M** is not offered. It did the wrong thing in 7 cases and made
  up a cast. **Qwen3 0.6B** wrote tool calls in a format LiteRT-LM does not
  read and copied the example title from the instructions.
- Not tried: the Gemma 3 1B and 270M repositories are gated on Hugging Face
  (HTTP 401), so the app cannot download them without our own hosting.
  Granite 4.0 350M has a 1,280 token context, less than our 1,100 token
  prompt plus a reply. The Qwen3.5 0.8B card says its LiteRT-LM chat template
  has no tool section.
- **Gemma 4 on the emulator:** it stops with SIGILL in `libLiteRt.so` on an
  M4 Mac. The emulator reports SVE2, which the host cannot run. LFM models
  run. This is why the Mac harness exists. Real Arm phones are not affected.
- **Memory rule:** Gemma 4 E2B needs a phone that reports at least 6.5 GiB
  ("8 GB" phones). Google's AI Edge Gallery uses 8 GB for this model. LFM2.5
  1.2B needs 5 GiB ("6 GB" phones).
- **Weight cache:** LiteRT-LM writes a packed copy of the weights for the CPU
  in the cache folder: 1.18 GB for LFM2.5 1.2B, 358 MB for LFM2.5 350M.
  Never load without it. Without the cache, each of the model's graphs packs
  its own copy, and LFM2.5 1.2B grew to 4.5 GB and was killed on a 6 GB
  emulator. The engine reuses an existing cache and stops with a storage
  error when a new one does not fit.
- **Licenses:** Gemma 4 is Apache 2.0. LFM models use the LFM Open License
  v1.0, which allows commercial use below USD 10 million in yearly revenue.
  Gemini Nano is covered by the ML Kit GenAI API Additional Terms of Service.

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
| Availability | Available, needs Apple Intelligence, preparing (download), unsupported (hide the launcher). |
| Warm-up | `prewarm()` when the overlay opens. |
| Quality | 47 of 49 eval cases pass with greedy decoding. Median 1.5 s on a Mac. |

## Options checked

| Option | Tool calling | Can ship to users now | Size in app | Verdict |
| --- | --- | --- | --- | --- |
| ML Kit Prompt API + function calling (Gemini Nano) | Yes. Run-time `FunctionDeclaration` or AppFunctions. Nano 4 only. | Prompt API is stable (1.0.0). Function calling is a preview and is experimental in the SDK. | None | **Use** |
| ML Kit Agent API (`genai-agent`) | Yes, with an automatic loop. Tools must be AppFunctions. | No. The device account must be in the AICore Developer Preview. | None | Revisit when it leaves preview |
| LiteRT-LM + Gemma 4 E2B | Yes (`@Tool`, `ToolSet`, `OpenApiTool`) | Yes | 2.6 GB download, about 2.9 GB of memory | Possible second engine, later |
| LiteRT-LM + FunctionGemma 270M | Yes. Made for tool calls. | Yes | About 0.3 GB | No. It is not a chat model, so it cannot answer questions from fact sheets. |
| Firebase AI Logic hybrid | Not on device. Tool requests do not fall back to the cloud. | Experimental | None | No |

## Recommended design

### One engine interface

Put a small interface in `:app` so a second engine can come later without
changes to the UI:

- `availability(): AskAvailability` (available, preparing, unsupported)
- `prewarm()`
- `respond(prompt): Flow<AskEvent>` (text chunks, tool started, tool done)
- `reset(onScreen)` (a new session with new instructions)

The first implementation is `MlKitAskEngine`. Tool behavior stays in
`AskToolActions`, which is the port of `AskNavigatorActions.swift`.

### ML Kit engine

- **Client:** `Generation.getClient()` with the stable model. Read
  `getBaseModelName()` and log it, because different Nano versions answer
  differently.
- **Availability:** map `checkStatus()` and `getAvailableFeatures()`:
  - `AVAILABLE` and the features contain `Feature.FUNCTION_CALLING`: available.
  - `DOWNLOADABLE` or `DOWNLOADING`: preparing. Call `download()`.
  - `AVAILABLE` without `FUNCTION_CALLING`, or `UNAVAILABLE`: unsupported.
    Hide the launcher and the setting (`SettingsScreen.kt` has a TODO for it).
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
  Most Android users would not see Ask Navigator at first.
- **Preview API.** Function calling can change without notice. Keep it behind
  the engine interface and pin the SDK version.
- **Smaller context.** 4,000 tokens holds fewer turns than iOS. Fact sheets
  are about 200 to 300 tokens each.
- **Quality is unknown.** No one has run our cases on Nano 4. Our instructions
  and tool descriptions were tuned for Apple's model.

## LiteRT-LM notes from the first research

These notes came before the build. "Open model results" has the measured
numbers.

- `com.google.ai.edge.litertlm:litertlm-android`. Kotlin tools with `@Tool` and
  `@ToolParam`, or `OpenApiTool` with our JSON schema. Set
  `automaticToolCalling = false` to keep our own loop.
- Model card numbers on a Galaxy S26 Ultra (GPU): 0.3 s to the first token, 52
  tokens per second, 2,583 MB file. The model accepts up to 32K tokens of
  context.
- A Play AI pack can be at most 1.5 GB, so we would host the 2.6 GB file and
  download it in the app, after the user agrees.
- A public field report (LiteRT-LM 0.10.x, Pixel 10a, GPU) found tool-call
  failures that grow with the argument count (4 arguments: 0% pass) and
  numbers that the Mali GPU backend corrupted. `playEpisode` and
  `episodeFacts` have 4 arguments. Newer releases may fix some of this.
- The open weights need a RAM check: about 2.9 GB in use on the GPU backend.
  Phones with 8 GB or less are at risk.

## Next steps

1. Run the eval with `askEngine=gemini-nano` on a physical Nano 4 phone. The
   Pixel 10 Pro XL that is connected for testing has an AICore build from
   the third-party experimental channel, so Nano with function calling may
   be ready there.
   Record the pass count, the median and p90 time, and `baseModelName`.
2. Run the smoke test with Gemma 4 E2B on a real 8 GB phone: load time, time
   to the first token, peak memory and the cache size. The emulator cannot
   run it. The test phone had only 5 GB free, too little for the 2.6 GB file
   and its cache.
3. If Nano and Gemma miss the same cases, tune the tool descriptions in
   `:core` and run both evals again.
4. Decide whether the download prompt should warn on mobile data. The Gemma
   file is 2.6 GB.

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
