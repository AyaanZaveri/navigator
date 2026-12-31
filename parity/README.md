# Keeping iOS and Android in step

Navigator has two native apps with no shared code: the Swift app in [`apple/`](../apple) and the Kotlin app in [`android/`](../android). This folder holds the record of what each app can do, and the rules that keep the record true.

## The three checks

| Check | What it catches | Source of truth |
| --- | --- | --- |
| Feature registry | A feature that one app has and the other does not | [FEATURES.md](FEATURES.md) and `// parity:` markers in the code |
| Core port | A NavigatorKit file or test with no Kotlin counterpart, or the other way round | The file and test names, with known gaps in [core-exceptions.txt](core-exceptions.txt) |
| Commit drift | A commit that changed one app and did not say what the other app needs | `Parity:` trailers in commit messages, from the commit in [reviewed-through](reviewed-through) |

Run them from the repository root. They need Python 3 only.

```sh
python3 scripts/parity.py check    # fails when the registry, the markers or the core port disagree
python3 scripts/parity.py gaps     # lists what each app lacks, and the core items still to port
python3 scripts/parity.py drift    # lists one-sided commits with no Parity trailer
```

The [parity workflow](../.github/workflows/parity.yml) runs all three on each pull request that changes `apple/`, `android/` or this folder. `check` fails the job. `gaps` and `drift` go to the job summary.

## Feature registry

[FEATURES.md](FEATURES.md) has one row per user-facing feature, with a status for each app: `yes`, `partial`, `no` (a gap to fill) or `skip` (left out on purpose, with the reason in Notes).

Each `yes` or `partial` cell needs a marker in that app's code, at the main type or function of the feature:

```swift
// parity: player.sleep-timer
struct PlayerSleepTimer: View {
```

```kotlin
// parity: player.sleep-timer
@Composable
fun PlayerSleepTimer(
```

`check` fails when:

- a marker names an ID that is not in FEATURES.md,
- an app is marked `yes` or `partial` but has no marker,
- an app has a marker but its status is `no` or `skip`.

So a new feature cannot land on one platform without a row, and a removed feature cannot leave a stale `yes`. Delete the marker with the code, and `check` asks you to update the row.

## Core port

NavigatorKit and NavigatorPlayerCore are ported file for file to `android/core` (see [porting conventions](../android/docs/porting-conventions.md)). `check` compares the two trees by name with no markers:

- `JellyfinService+Library.swift` must have `JellyfinServiceLibrary.kt`, and the other way round.
- Each Swift test case must have a Kotlin test with the same words: `playsOnceWhenTheValueReachesAnEnd` matches `` `plays once when the value reaches an end` ``.

[core-exceptions.txt](core-exceptions.txt) lists the known gaps. A `# todo` line is a port still to do. A `# skip: reason` line stays one-sided on purpose. `check` fails on a new gap that is not listed, and on a listed line that is no longer a gap, so the list only shrinks. After you port an item, delete its line. To list a gap you cannot fix now, run `python3 scripts/parity.py baseline`; it adds new gaps as `# todo` and keeps your notes.

## Commit trailers

A commit that changes only `apple/` or only `android/` ends with one `Parity:` trailer. It says what the other app needs:

| Trailer | Meaning |
| --- | --- |
| `Parity: both` | The other app already has this, or got it in another commit |
| `Parity: android-todo` | iOS changed. Android still needs the same change |
| `Parity: ios-todo` | Android changed. iOS still needs the same change |
| `Parity: ios-only` | iOS-specific on purpose, such as AirPlay or Liquid Glass |
| `Parity: android-only` | Android-specific on purpose, such as predictive back |
| `Parity: none` | No change in behavior: a refactor, comments, build or tests |

A commit that changes both apps needs no trailer. For a `-todo` change to a listed feature, also set the other app's status to `partial` or `no` in FEATURES.md in the same commit, so `gaps` shows it.

`drift` lists one-sided commits with no trailer, and the `-todo` commits, from the commit in [reviewed-through](reviewed-through). When you have handled them, run `python3 scripts/parity.py drift --mark` and commit the new [reviewed-through](reviewed-through).

## When you change one app

1. Make the change.
2. If it adds, removes or changes a user-facing feature, edit its row in FEATURES.md and add or remove the marker.
3. If it changes NavigatorKit or `android/core`, port it to the other core in the same change when you can. If you cannot, run `baseline` so the gap is listed.
4. Add the `Parity:` trailer to the commit.
5. Run `python3 scripts/parity.py check`.

## No lines of a real TV guide

A provider's channel list is private. Tests, comments and docs use invented channels and shows. Real teams and leagues can stay. A real channel name can stay only where the app has a rule for that name.

Before a push, run both:

```sh
python3 scripts/check-guide-lines.py
python3 scripts/check-guide-lines.py --commits origin/<branch>
```

The first checks the files. The second checks each line that the new commits add, because a push sends all of them. [scripts/guide-names.txt](../scripts/guide-names.txt) has the allowed names. If the check stops at a new name, invent a name and add it there. Never add a name from a real guide.

The check cannot see that a game of two real teams comes from a guide. Read those lines yourself.

## Weekly sync

1. Run `gaps` and `drift`.
2. Pick the gaps to fill. A port follows the porting rules in [android/README.md](../android/README.md): keep the Swift names and port the tests.
3. Mark the reviewed commits with `drift --mark` and commit the result.
