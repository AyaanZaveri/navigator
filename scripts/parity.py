#!/usr/bin/env python3
"""Keep the Swift app (apple/) and the Kotlin app (android/) in step.

Commands:
  check   Fail when the feature registry, the code markers or the core
          port disagree. CI runs this on every pull request.
  gaps    List features that one app has and the other does not.
  drift   List commits that changed only one app and carry no Parity trailer.
  baseline  Rewrite parity/core-exceptions.txt from the current core gaps.

The process is in parity/README.md. Python standard library only.
"""

from __future__ import annotations

import argparse
import re
import subprocess
import sys
from dataclasses import dataclass, field
from pathlib import Path

ROOT = Path(__file__).resolve().parent.parent
REGISTRY = ROOT / "parity" / "FEATURES.md"
CORE_EXCEPTIONS = ROOT / "parity" / "core-exceptions.txt"
REVIEWED_THROUGH = ROOT / "parity" / "reviewed-through"

SIDES = ("ios", "android")
STATUSES = ("yes", "partial", "no", "skip")
# where each app's code lives, and the folders the marker scan skips.
APP_ROOTS = {"ios": ROOT / "apple", "android": ROOT / "android"}
APP_EXTENSIONS = {"ios": (".swift",), "android": (".kt", ".kts")}
SKIP_DIRS = {".build", "build", "DerivedData", ".gradle", ".swiftpm", "node_modules", ".idea"}
MARKER = re.compile(r"//\s*parity:\s*([a-z0-9][a-z0-9.,\s-]*)")
FEATURE_ID = re.compile(r"^[a-z0-9]+(?:[.-][a-z0-9]+)+$")
TRAILER = re.compile(r"^Parity:\s*(\S.*)$", re.MULTILINE)
TRAILER_VALUES = ("both", "ios-only", "android-only", "ios-todo", "android-todo", "none")

# the core port is file for file, so its shape can be checked without markers.
# each pair is (swift folder, kotlin folder), relative to the repo root.
CORE_PAIRS = (
    ("apple/Packages/NavigatorKit/Sources/NavigatorKit", "android/core/src/main/kotlin/app/navigator/core"),
    ("apple/Packages/NavigatorPlayer/Sources/NavigatorPlayerCore", "android/core/src/main/kotlin/app/navigator/core/player"),
)
TEST_PAIRS = (
    ("apple/Packages/NavigatorKit/Tests/NavigatorKitTests", "android/core/src/test/kotlin/app/navigator/core"),
    ("apple/Packages/NavigatorPlayer/Tests/NavigatorPlayerCoreTests", "android/core/src/test/kotlin/app/navigator/core/player"),
)


@dataclass
class Feature:
    id: str
    area: str
    name: str
    status: dict[str, str]
    notes: str
    line: int


@dataclass
class Report:
    errors: list[str] = field(default_factory=list)
    warnings: list[str] = field(default_factory=list)


# ---------------------------------------------------------------- registry


def read_registry(report: Report) -> dict[str, Feature]:
    features: dict[str, Feature] = {}
    area = ""
    for number, raw in enumerate(REGISTRY.read_text().splitlines(), start=1):
        line = raw.strip()
        if line.startswith("## "):
            area = line[3:].strip()
            continue
        if not line.startswith("|"):
            continue
        cells = [cell.strip() for cell in line.strip("|").split("|")]
        if len(cells) < 4 or cells[0].lower() in ("id", "") or set(cells[0]) <= set("-: "):
            continue
        fid = cells[0].strip("`")
        where = f"{REGISTRY.relative_to(ROOT)}:{number}"
        if not FEATURE_ID.match(fid):
            report.errors.append(f"{where}: '{fid}' is not a valid id (lowercase words joined by '.' or '-').")
            continue
        if fid in features:
            report.errors.append(f"{where}: '{fid}' is listed twice.")
            continue
        status = {"ios": cells[2].lower(), "android": cells[3].lower()}
        for side, value in status.items():
            if value not in STATUSES:
                report.errors.append(f"{where}: {side} status '{value}' must be one of {', '.join(STATUSES)}.")
        notes = cells[4] if len(cells) > 4 else ""
        features[fid] = Feature(fid, area, cells[1], status, notes, number)
    return features


# ---------------------------------------------------------------- markers


def source_files(side: str):
    for path in APP_ROOTS[side].rglob("*"):
        if path.suffix not in APP_EXTENSIONS[side] or not path.is_file():
            continue
        if SKIP_DIRS.intersection(path.relative_to(ROOT).parts):
            continue
        yield path


def read_markers() -> dict[str, dict[str, list[str]]]:
    """feature id -> side -> list of 'file:line' places that carry its marker."""
    markers: dict[str, dict[str, list[str]]] = {}
    for side in SIDES:
        for path in source_files(side):
            try:
                text = path.read_text()
            except UnicodeDecodeError:
                continue
            if "parity:" not in text:
                continue
            for number, line in enumerate(text.splitlines(), start=1):
                match = MARKER.search(line)
                if not match:
                    continue
                for fid in re.split(r"[,\s]+", match.group(1).strip()):
                    if fid:
                        place = f"{path.relative_to(ROOT)}:{number}"
                        markers.setdefault(fid, {}).setdefault(side, []).append(place)
    return markers


def check_markers(features: dict[str, Feature], markers, report: Report) -> None:
    for fid, sides in sorted(markers.items()):
        feature = features.get(fid)
        if feature is None:
            place = next(iter(sides.values()))[0]
            report.errors.append(f"{place}: marker '{fid}' is not in parity/FEATURES.md. Add a row for it.")
            continue
        for side, places in sides.items():
            if feature.status[side] in ("no", "skip"):
                report.errors.append(
                    f"{places[0]}: '{fid}' is marked in the {side} code, but FEATURES.md says "
                    f"{side} is '{feature.status[side]}'. Update the row."
                )
    for fid, feature in features.items():
        for side in SIDES:
            if feature.status[side] in ("yes", "partial") and side not in markers.get(fid, {}):
                report.errors.append(
                    f"parity/FEATURES.md:{feature.line}: '{fid}' is '{feature.status[side]}' on {side}, "
                    f"but no {side} file has the marker '// parity: {fid}'."
                )


# ---------------------------------------------------------------- core port


def read_exceptions() -> dict[str, str]:
    """key -> tag. A tag is 'todo' (port pending) or 'skip' (stays one-sided on purpose)."""
    if not CORE_EXCEPTIONS.exists():
        return {}
    entries = {}
    for line in CORE_EXCEPTIONS.read_text().splitlines():
        key, _, comment = line.partition("#")
        key = key.strip()
        if key:
            entries[key] = "skip" if comment.strip().startswith("skip") else "todo"
    return entries


def kotlin_name(swift_name: str) -> str:
    return swift_name.replace("+", "").removesuffix(".swift") + ".kt"


def core_file_gaps():
    """yield (key, message) for core files that have no counterpart."""
    for swift_dir, kotlin_dir in CORE_PAIRS:
        swift_root, kotlin_root = ROOT / swift_dir, ROOT / kotlin_dir
        expected: dict[str, str] = {}
        for path in sorted(swift_root.rglob("*.swift")):
            rel = path.relative_to(swift_root)
            target = Path(*[part.lower() for part in rel.parts[:-1]], kotlin_name(rel.name))
            expected[target.as_posix()] = path.relative_to(ROOT).as_posix()
        actual = set()
        for path in kotlin_root.rglob("*.kt"):
            rel = path.relative_to(kotlin_root)
            # the player folder is its own pair, so leave it out of the NavigatorKit pair.
            if kotlin_dir.endswith("/core") and rel.parts[0] == "player":
                continue
            actual.add(rel.as_posix())
        for target, swift_path in expected.items():
            if target not in actual:
                yield swift_path, f"{swift_path}: no Kotlin counterpart at {kotlin_dir}/{target}."
        for target in sorted(actual - set(expected)):
            kotlin_path = f"{kotlin_dir}/{target}"
            yield kotlin_path, f"{kotlin_path}: no Swift counterpart in {swift_dir}."


SWIFT_TEST = re.compile(r"@Test\b")
KOTLIN_TEST = re.compile(r"@(?:Parameterized)?Test\b")
SWIFT_FUNC = re.compile(r"(?:(?:private|fileprivate|internal|public|nonisolated|static)\s+)*func\s+(\w+)")
KOTLIN_FUN = re.compile(r"(?:(?:private|internal|public|open|override|suspend)\s+)*fun\s+(?:`([^`]+)`|(\w+))")
ATTRIBUTE = re.compile(r"@[\w.]+")


def skip_group(text: str, i: int) -> int:
    """return the index after the balanced (...) group that starts at i.

    test arguments can hold tuples and calls, so a regex cannot find the end.
    """
    depth = 0
    while i < len(text):
        char = text[i]
        if char == '"':
            i += 1
            while i < len(text) and text[i] != '"':
                i += 2 if text[i] == "\\" else 1
        elif char == "(":
            depth += 1
        elif char == ")":
            depth -= 1
            if depth == 0:
                return i + 1
        i += 1
    return i


def skip_space(text: str, i: int) -> int:
    while i < len(text) and text[i].isspace():
        i += 1
    return i


def test_names(text: str, swift: bool) -> list[str]:
    """the test cases in one file: a Swift display name or function name, or
    a Kotlin backtick name or plain name.
    """
    names = []
    for match in (SWIFT_TEST if swift else KOTLIN_TEST).finditer(text):
        i = skip_space(text, match.end())
        display = None
        if i < len(text) and text[i] == "(":
            end = skip_group(text, i)
            literal = re.match(r'\(\s*"([^"]+)"', text[i:end])
            if swift and literal:
                display = literal.group(1)
            i = end
        # other attributes, such as @MainActor or @MethodSource("cases").
        while True:
            i = skip_space(text, i)
            attribute = ATTRIBUTE.match(text, i)
            if not attribute:
                break
            i = skip_space(text, attribute.end())
            if i < len(text) and text[i] == "(":
                i = skip_group(text, i)
        found = (SWIFT_FUNC if swift else KOTLIN_FUN).match(text, i)
        if not found:
            continue
        names.append(display or next(group for group in found.groups() if group))
    return names


def normalize_test(name: str) -> str:
    return re.sub(r"[^a-z0-9]", "", name.lower())


def core_test_gaps():
    """yield (key, message) for core test cases that have no counterpart.

    Swift `camelCaseName` and Kotlin `spaced name` match when they spell the
    same words, so a ported test keeps the Swift name.
    """
    for swift_dir, kotlin_dir in TEST_PAIRS:
        swift_root, kotlin_root = ROOT / swift_dir, ROOT / kotlin_dir
        for swift_path in sorted(swift_root.glob("*.swift")):
            swift_rel = swift_path.relative_to(ROOT).as_posix()
            kotlin_path = kotlin_root / kotlin_name(swift_path.name)
            kotlin_rel = kotlin_path.relative_to(ROOT).as_posix()
            if not kotlin_path.exists():
                yield swift_rel, f"{swift_rel}: no Kotlin test file at {kotlin_rel}."
                continue
            swift_tests = {normalize_test(name): name for name in test_names(swift_path.read_text(), swift=True)}
            kotlin_tests = {normalize_test(name): name for name in test_names(kotlin_path.read_text(), swift=False)}
            for key in sorted(set(swift_tests) - set(kotlin_tests)):
                name = swift_tests[key]
                yield f"{swift_rel}::{name}", f"{swift_rel}: test '{name}' has no Kotlin counterpart in {kotlin_rel}."
            for key in sorted(set(kotlin_tests) - set(swift_tests)):
                name = kotlin_tests[key]
                yield f"{kotlin_rel}::{name}", f"{kotlin_rel}: test '{name}' has no Swift counterpart in {swift_rel}."
        # kotlin test files with no swift file at all.
        swift_names = {kotlin_name(path.name) for path in swift_root.glob("*.swift")}
        for kotlin_path in sorted(kotlin_root.glob("*Tests.kt")):
            if kotlin_path.name not in swift_names:
                kotlin_rel = kotlin_path.relative_to(ROOT).as_posix()
                yield kotlin_rel, f"{kotlin_rel}: no Swift test file in {swift_dir}."


def core_gaps():
    return [*core_file_gaps(), *core_test_gaps()]


def check_core(report: Report, exceptions: dict[str, str]) -> None:
    found = set()
    for key, message in core_gaps():
        found.add(key)
        if key not in exceptions:
            report.errors.append(
                message + " Port it, or list it in parity/core-exceptions.txt with '# todo' or '# skip: reason'."
            )
    for key, tag in exceptions.items():
        if key not in found:
            report.errors.append(f"parity/core-exceptions.txt: '{key}' is no longer a gap. Remove the line.")


# ---------------------------------------------------------------- git drift


def git(*args: str) -> str:
    return subprocess.run(["git", *args], cwd=ROOT, check=True, capture_output=True, text=True).stdout


def one_sided_commits(since: str):
    """yield (sha, subject, side, trailer) for commits that touch one app only."""
    log = git("log", "--no-merges", "--format=%H%x1f%s%x1f%B%x1e", f"{since}..HEAD", "--", "apple", "android")
    for entry in filter(None, (chunk.strip() for chunk in log.split("\x1e"))):
        sha, subject, body = entry.split("\x1f", 2)
        files = git("show", "--name-only", "--format=", sha).split()
        ios = any(name.startswith("apple/") for name in files)
        android = any(name.startswith("android/") for name in files)
        if ios == android:
            continue
        trailer = TRAILER.search(body)
        yield sha, subject, "ios" if ios else "android", trailer.group(1).strip() if trailer else None


# ---------------------------------------------------------------- commands


def print_report(report: Report, markdown: bool) -> None:
    if markdown:
        print("### Parity check\n")
        if not report.errors:
            print("No parity errors.\n")
        for line in report.errors:
            print(f"- ❌ {line}")
        for line in report.warnings:
            print(f"- ⚠️ {line}")
        print()
        return
    for line in report.errors:
        print(f"error: {line}")
    for line in report.warnings:
        print(f"warning: {line}")
    if not report.errors:
        print("parity check passed.")


def cmd_check(args) -> int:
    report = Report()
    features = read_registry(report)
    check_markers(features, read_markers(), report)
    check_core(report, read_exceptions())
    print_report(report, args.markdown)
    return 1 if report.errors else 0


def cmd_gaps(args) -> int:
    report = Report()
    features = read_registry(report)
    labels = {"ios": "iOS", "android": "Android"}
    groups: dict[str, list[Feature]] = {"android": [], "ios": [], "partial": [], "neither": []}
    for feature in features.values():
        status = feature.status
        if status["ios"] == "yes" and status["android"] == "no":
            groups["android"].append(feature)
        elif status["android"] == "yes" and status["ios"] == "no":
            groups["ios"].append(feature)
        elif "partial" in status.values():
            groups["partial"].append(feature)
        elif status["ios"] == status["android"] == "no":
            groups["neither"].append(feature)
    titles = {
        "android": "iOS has, Android lacks",
        "ios": "Android has, iOS lacks",
        "partial": "Partial on one or both",
        "neither": "Neither app has (ideas, not drift)",
    }
    for key, items in groups.items():
        print(f"### {titles[key]} ({len(items)})\n" if args.markdown else f"{titles[key]} ({len(items)})")
        for feature in items:
            state = ", ".join(f"{labels[side]} {feature.status[side]}" for side in SIDES)
            note = f": {feature.notes}" if feature.notes else ""
            prefix = "- " if args.markdown else "  "
            print(f"{prefix}`{feature.id}` {feature.name} ({state}){note}")
        print()
    todo = [key for key, tag in read_exceptions().items() if tag == "todo"]
    title = f"Core port items still to do ({len(todo)}), from parity/core-exceptions.txt"
    print(f"### {title}\n" if args.markdown else title)
    for key in todo:
        print(f"- `{key}`" if args.markdown else f"  {key}")
    return 0


def cmd_baseline(args) -> int:
    """rewrite parity/core-exceptions.txt: keep notes, add new gaps as todo, drop fixed ones."""
    notes = {}
    if CORE_EXCEPTIONS.exists():
        for line in CORE_EXCEPTIONS.read_text().splitlines():
            key, sep, comment = line.partition("#")
            if key.strip():
                notes[key.strip()] = comment.strip()
    lines = [
        "# Known gaps in the core port (NavigatorKit and NavigatorPlayerCore to android/core).",
        "# '# todo' means the port is pending. '# skip: reason' means it stays one-sided on purpose.",
        "# scripts/parity.py check fails on a gap that is not listed here, and on a listed line",
        "# that is no longer a gap. Regenerate with: python3 scripts/parity.py baseline",
        "",
    ]
    added = 0
    for key, _ in core_gaps():
        note = notes.get(key)
        if note is None:
            added += 1
            note = "todo"
        lines.append(f"{key}  # {note}")
    CORE_EXCEPTIONS.write_text("\n".join(lines) + "\n")
    print(f"wrote {len(lines) - 5} entries ({added} new) to {CORE_EXCEPTIONS.relative_to(ROOT)}.")
    return 0


def cmd_drift(args) -> int:
    since = args.since or (REVIEWED_THROUGH.read_text().strip() if REVIEWED_THROUGH.exists() else "")
    if not since:
        print("error: pass --since <ref> or write a commit to parity/reviewed-through.", file=sys.stderr)
        return 2
    unreviewed, todo = [], []
    for sha, subject, side, trailer in one_sided_commits(since):
        if trailer is None:
            unreviewed.append((sha, subject, side))
        elif trailer.split()[0] not in TRAILER_VALUES:
            unreviewed.append((sha, f"{subject} (unknown trailer '{trailer}')", side))
        elif trailer.endswith("-todo"):
            todo.append((sha, subject, side, trailer))
    head, item = ("### ", "- ") if args.markdown else ("", "  ")
    print(f"{head}One-sided commits since {since[:10]} with no Parity trailer ({len(unreviewed)})\n")
    for sha, subject, side in unreviewed:
        print(f"{item}{sha[:10]} [{side} only] {subject}")
    print(f"\n{head}Commits that left work for the other app ({len(todo)})\n")
    for sha, subject, side, trailer in todo:
        print(f"{item}{sha[:10]} [{trailer}] {subject}")
    if args.mark:
        REVIEWED_THROUGH.write_text(git("rev-parse", "HEAD").strip() + "\n")
        print(f"\nwrote HEAD to {REVIEWED_THROUGH.relative_to(ROOT)}.")
    return 1 if args.strict and unreviewed else 0


def main() -> int:
    parser = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    sub = parser.add_subparsers(dest="command", required=True)
    for name in ("check", "gaps", "drift", "baseline"):
        command = sub.add_parser(name)
        command.add_argument("--markdown", action="store_true", help="print Markdown for a CI job summary")
    drift = sub.choices["drift"]
    drift.add_argument("--since", help="start after this ref (default: parity/reviewed-through)")
    drift.add_argument("--mark", action="store_true", help="write HEAD to parity/reviewed-through after the review")
    drift.add_argument("--strict", action="store_true", help="exit 1 when a one-sided commit has no trailer")
    args = parser.parse_args()
    commands = {"check": cmd_check, "gaps": cmd_gaps, "drift": cmd_drift, "baseline": cmd_baseline}
    return commands[args.command](args)


if __name__ == "__main__":
    sys.exit(main())
