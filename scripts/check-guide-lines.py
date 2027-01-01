#!/usr/bin/env python3
"""Finds lines that look copied from somebody's TV guide.

A provider's channel list is private, so tests, comments and docs use invented
channels and shows. This check reads text in quotes and stops at each word that
scripts/guide-names.txt does not have:

- in the live TV tests, and in quoted examples in the comments of the live TV
  sources: every text with a capital letter;
- everywhere else: text with the shape of a guide line, such as a country tag
  before a bar, a numbered feed or a coast in brackets.

It also stops at a real channel that is made of allowed words, because the app's
public logo list has its name. The list says which files may name a real channel,
and in how many texts.

    python3 scripts/check-guide-lines.py                        the files here
    python3 scripts/check-guide-lines.py --commits origin/main  each line that the commits since then add

Run both before a push: a push sends every commit, and not only the last state.

A pass says that no unknown name is there. A line made only of words from the
list, such as a game of two real teams, passes, so a reader still has to look.
"""
import argparse
import re
import subprocess
import sys
import unicodedata
from pathlib import Path

ROOT = Path(__file__).resolve().parent.parent
NAMES = "scripts/guide-names.txt"
# the list itself, and a long list of web crawlers.
SKIPPED = {NAMES, "vercel.json"}
KIT = "apple/Packages/NavigatorKit/Sources/NavigatorKit/"
FILES = re.compile(r"\.(m3u8?|txt|tsv|csv|swift|kt|kts|md|xml|py|mjs|cjs|js|ts|tsx|json|xcstrings)$")
LIVE = r"(Live\w*|EPG\w*|Channel\w*|SportsTeams|Matchup\w*|JellyfinService\+?LiveTV)"
LIVE_TESTS = re.compile(r"(^|/)(Live\w*Tests?|SearchLogicTest)\.(swift|kt)$")
LIVE_SOURCES = re.compile(rf"(^|/){LIVE}\.(swift|kt)$")
TEXT = re.compile(r'"((?:[^"\\\n]|\\.)*)"|`([^`\n]+)`')
# what a test puts into a text is checked where that is written.
INSERTED = re.compile(r";[\w-]+\.png$|\\\((?:[^()]|\([^()]*\))*\)|\$\{[^}]*\}|\$\w+")
ESCAPE = re.compile(r"\\u\{?[0-9A-Fa-f]{4,}\}?|\\.")
# a playlist and a guide file, also inside of a longer text.
FILE_LINE = re.compile(r"#EXTINF:[^,]*,([^\"\\\n]+)|<(?:title|display-name)[^>]*>([^<]+)<")
WORD = re.compile(r"[^\W_]*[^\W\d_][^\W_]*")
# addresses, base64, json, markup and names in code are no text of a guide.
CODE = re.compile(r"://|^[A-Z]+(?:_[A-Z]+)+$|^[A-Fa-f0-9]{6}, |, [A-F0-9]{6}$|^[\w+/=-]{60,}$|^[a-z]+[A-Z]\w*$|^[\w.-]+/[\w./-]+$|^\W*\{|^[\w-]+\.(png|svg|tsv|txt|json)$|^MM?dd|yyyy|^#\w+$")
TAGS = re.compile(r"\b(?:[FU]?HD|SD|[48]K|HDR|RAW|VIP|EAST|WEST|East|West)\b")
NAME_IN_CODE = re.compile(r"^\w*[a-z][A-Z]\w*(\.\w+)*(\(.*\))?$")

TAG = r"(?:[A-Z]{2,3}|USA|UHD|4K|8K|LAT|LATAM|PRIME|VIP|CARIB)(?:-[A-Z]{1,3})?"
SHAPES = [re.compile(shape) for shape in (
    rf"^\W?{TAG}\)? ?\|",                                        # US | NAME
    rf"^{TAG}: ?[A-Z0-9(]",                                      # US: NAME
    r"^\W*[A-Z][\w+ ]*[\w+] ?\d{1,3}\)? ?[|:] ?(?=\D)",           # NAME 07: event, (NAME 07) | event
    r"\([\w+ ]+ \d{2,3}\) ?\|",                                   # US (NAME+ 012) | event
    r"\((?:EAST|WEST|East|West|PACIFIC)(?: SD| HD)?\)",           # NAME (EAST)
    r"\b(?:NO EVENT|24/7 [A-Z|]|PPV \d)",
    r"^(?:Next|End|Upcoming) ?[|(]",
    r"//\s?(?:UK|ET|US) \w{3} \d",
    r"\(20\d\d-\d\d-\d\d \d\d:\d\d:\d\d\)",
    r"\b[KW][A-Z]{2,3}\)|\| [A-Z]+ - [KW][A-Z]{2,3}\b",           # a local station
)]


def git(*command):
    return subprocess.run(["git", *command], cwd=ROOT, capture_output=True, text=True, check=True).stdout


def plain(name):
    """The key of a name in ChannelLogos.tsv."""
    name = unicodedata.normalize("NFKD", name).lower().replace("&", "and").replace("+", "plus")
    return re.sub(r"[^a-z0-9]", "", name)


class Names:
    def __init__(self):
        self.words, self.real, self.limits = set(), {}, {}
        files = None
        for line in (ROOT / NAMES).read_text().splitlines():
            line = line.split("#")[0].strip()
            if line.startswith("[real "):
                files = dict(file.split("=") for file in line.strip("[]").split()[1:])
                self.limits |= {file: int(count) for file, count in files.items()}
            elif files and line:
                for file in files:
                    self.real.setdefault(file, []).extend(name.strip() for name in line.split(","))
            elif not files:
                self.words |= {word.lower() for word in WORD.findall(line)}
        # An Android build branch can have newer team names than the Apple app.
        for roster in (ROOT / KIT / "Resources/SportsTeams.tsv", ROOT / "android/core/src/main/resources/SportsTeams.tsv"):
            for row in roster.read_text().splitlines():
                if not row.startswith("#"):
                    league, code, name, short, _, others = row.split("\t")[:6]
                    self.words |= {word.lower() for text in (league, code, name, short, others) for word in WORD.findall(text)}
        self.logos = {row.split("\t")[0] for row in (ROOT / KIT / "Resources/ChannelLogos.tsv").read_text().splitlines()}

    def unknown(self, text, path):
        """What no list has in a text, and whether the text is fine only because of a real name for this file."""
        found = self.strange(text)
        names = self.real.get(path.split("/")[-1], [])
        if not found or not names:
            return found, False
        for name in sorted(names, key=len, reverse=True):
            text = re.sub(rf"(?<![^\W_]){re.escape(name)}(?![^\W\d_])", " ", text, flags=re.I)
        found = self.strange(text)
        return found, not found

    def strange(self, text):
        found = []
        for word in WORD.findall(text):
            letters = re.sub(r"\d", "", word).lower()
            if len(letters) > 1 and word.lower() not in self.words and letters not in self.words:
                found.append(word)
        return found or self.channels(text)

    def channels(self, text):
        """Real channels made of plain words, such as a number after "sports". The public logo list has them."""
        for part in re.split(r"[|:()\[\]]", TAGS.sub(" ", text)):
            words = re.findall(r"[^\W_][^\s]*", part)
            for count in range(len(words), 0, -1):
                name = " ".join(words[:count])
                # one plain word is no name, but a word with a number is.
                if (count > 1 or re.search(r"[A-Za-z]{2}\d|[&+]", name)) and re.search(r"[^\W\d_]", name) and plain(name) in self.logos:
                    return [f"the real channel {name}"]
        return []


def texts(line, path, state):
    """The texts of a line that the check reads."""
    is_test, is_source = LIVE_TESTS.search(path), LIVE_SOURCES.search(path) and "Tests" not in path
    for match in FILE_LINE.finditer(line):
        if is_test or match[1]:
            yield INSERTED.sub(" ", match[1] or match[2])
    if state == "text":
        if is_test and not CODE.search(line.strip()) and re.search(r"[^\W\d_a-z]", line):
            yield re.sub(r"<[^>]*>", " ", ESCAPE.sub(" ", INSERTED.sub(" ", line.replace('"""', ""))))
        return
    comment = re.search(r"(^|\s)//", re.sub(r'"(?:[^"\\]|\\.)*"', lambda text: "_" * len(text.group()), line))
    start = 0 if state == "comment" else comment.start() if comment else len(line)
    for match in TEXT.finditer(line):
        text = ESCAPE.sub(" ", INSERTED.sub(" ", match[1] or match[2] or ""))
        if CODE.search(text.strip()) or (match[2] and (is_test or NAME_IN_CODE.search(text))):
            continue
        strict = is_test or (is_source and match.start() >= start)
        if strict and re.search(r"[^\W\d_a-z]", text) or any(shape.search(text) for shape in SHAPES):
            yield text


def with_state(lines):
    """Each line with its number, and whether it is in a block comment or in a text of many lines."""
    comment, text = False, False
    for number, line in enumerate(lines, 1):
        opens = re.match(r"\s*(/\*|<!--)", line)
        quotes = line.count('"""')
        yield number, line, "comment" if comment or opens else "text" if text and quotes != 1 else ""
        if not text and (comment or opens):
            comment = "*/" not in line and "-->" not in line
        elif quotes % 2:
            text = not text


def working_tree():
    for path in git("ls-files", "--cached", "--others", "--exclude-standard").splitlines():
        if FILES.search(path) and path not in SKIPPED and (ROOT / path).is_file():
            for number, line, state in with_state((ROOT / path).read_text(errors="ignore").split("\n")):
                yield path, f"{path}:{number}", line, state


def added_lines(base):
    for commit in git("rev-list", "--reverse", "--no-merges", f"{base}..HEAD").split():
        added, path = {}, None
        for line in git("show", "--format=", "--unified=0", "--no-renames", "--no-ext-diff", "--no-color", commit).split("\n"):
            if line.startswith("+++ "):
                path = line[6:] if line.startswith("+++ b/") else None
            elif line.startswith("@@") and path and FILES.search(path) and path not in SKIPPED:
                first, count = re.search(r"\+(\d+)(?:,(\d+))?", line).groups()
                added.setdefault(path, set()).update(range(int(first), int(first) + int(count or 1)))
        for path, numbers in added.items():
            for number, line, state in with_state(git("show", f"{commit}:{path}").split("\n")):
                if number in numbers:
                    yield path, f"{commit[:8]} {path}:{number}", line, state


def main():
    parser = argparse.ArgumentParser(description="Finds lines that look copied from a TV guide.")
    parser.add_argument("--commits", metavar="BASE", help="check the lines that each commit after BASE adds")
    parser.add_argument("--quiet", action="store_true", help="name the places, and not the texts")
    arguments = parser.parse_args()
    names, found, read, real = Names(), 0, 0, {}
    lines = working_tree()
    if arguments.commits:
        # a real name is fine in an older commit only if its text is still in the files.
        kept = {(path, text) for path, _, line, state in lines for text in texts(line, path, state)}
        lines = added_lines(arguments.commits)
    for path, place, line, state in lines:
        for text in texts(line, path, state):
            read += 1
            unknown, is_real = names.unknown(text, path)
            if is_real and arguments.commits and (path, text) not in kept:
                unknown = ["a real channel that is not in the files now"]
            elif is_real:
                real[path.split("/")[-1]] = real.get(path.split("/")[-1], 0) + 1
            if unknown:
                found += 1
                print(place if arguments.quiet else f"{place}: \"{text}\" has {', '.join(dict.fromkeys(unknown))}")
    counts = [] if arguments.commits else [
        f"{file} has {real.get(file, 0)} texts with a real channel, and {NAMES} says {limit}."
        for file, limit in names.limits.items() if real.get(file, 0) != limit]
    if found:
        print(f"\n{found} of {read} texts have a name that is not in {NAMES}.\n"
              "Write an invented name there. Never add a name or a line of a real guide.")
    if counts:
        print("\n".join(counts) + "\nIf the number went up, use an invented name. If it went down, lower the number.")
    if found or counts:
        return 1
    print(f"No unknown channel or show names in {read} texts.")
    return 0


if __name__ == "__main__":
    sys.exit(main())
