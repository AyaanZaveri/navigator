# Athlete flags and portraits

Both apps match singles players on the device. They use the same UTF-8 roster
and the country colors and flag addresses in `SportsTeams.tsv`. A match keeps
the player names from the guide. The countries affect only the artwork.
Uncertain matches keep the tennis racket in Search. The flag image needs an
initial download. Its country code and colors work offline.

## Regenerate the bundled data

Run `python3 scripts/tennis-roster.py` with Python 3.9 or later. Run
`python3 -B scripts/test-tennis-roster.py` and both apps' tennis tests
before committing the two copies. The tests check flag coverage. For a new
country, add its colors and flag to both sports files. A dash in the alias
column of an INT record limits it to artwork.

The generator uses [Wikidata structured data](https://www.wikidata.org/wiki/Wikidata:Data_access)
(CC0) through the public query service. It selects tennis players with an
ATP or WTA profile, born since 1980, and excludes reported deaths and ended
careers. A tour profile does not guarantee current participation. Only a
single current best-ranked [country for sport](https://www.wikidata.org/wiki/Property:P1532)
with an IOC code qualifies. Citizenship and birthplace do not enter the lookup.
The file starts with `# navigator-tennis-v1`. Each row contains a Wikidata ID,
tour, IOC code, name and an optional list of aliases separated by vertical bars.
Fields use tabs. The last row ends with a newline.

The apps compare full names, initials and surnames, with accents folded.
Full names are required for records with inconsistent name order in China,
Hong Kong, South Korea and Chinese Taipei. An explicit tour can resolve a
surname shared across tours. Both players must be distinct and on the same
tour. A missing country, a collision or a doubles listing leaves the racket.

## Other individual sports

Run `python3 -B scripts/athlete-roster.py` to update the two copies of
`Athletes.tsv`. Run `python3 -B scripts/test-athlete-roster.py` to test the
generator. The header is `# navigator-athletes-v1`. Each row uses a sport
code in place of the tour. A person can appear in several sports. The
matcher keeps their aliases and surname collisions separate by sport.
A country of `---` means there is no confirmed flag. A pair of approved
photos can still use a neutral background on either side. Without a
complete pair, the apps use known flags or the competition or sport mark.

## Automatic updates

[GitHub Actions](https://github.com/AyaanZaveri/navigator/actions/workflows/tennis-roster.yml)
runs at 05:37 UTC each day. It queries Wikidata and publishes the roster
and its SHA-256 checksum together on the `tennis-roster` branch. It skips
unchanged data and stops if either tour loses more than 10% of its records.
Use the manual workflow on `main` to retry a failed run. The publisher
checks that the branch descends from the original feed commit.

When live TV is available, the apps load the local roster first. Launching
the app, returning to the foreground or opening Search checks whether
24 hours have passed since the last attempt. On an unmetered connection,
the app then requests the same [65-byte checksum](https://raw.githubusercontent.com/AyaanZaveri/navigator/tennis-roster/TennisPlayers.sha256)
for everyone. If it differs from the local copy, the app downloads the
[roster](https://raw.githubusercontent.com/AyaanZaveri/navigator/tennis-roster/TennisPlayers.tsv)
in the background. No player, guide, account or query goes into either request.

The downloaded bytes must match the checksum. The apps validate the records
before replacing the saved copy atomically and updating visible artwork.
Missing, inconsistent or invalid files leave the last good data in place.
A new player needs a qualifying Wikidata record, a successful publication
and the next successful check on the device.

## Player portraits

The separate `Prepare athlete portraits` workflow runs on macOS. It reads
the public roster and uses the best-ranked Wikidata P18 image only when
there is one clear choice. The generator checks the file metadata on
[Wikimedia Commons](https://commons.wikimedia.org/wiki/Commons:Reusing_content_outside_Wikimedia).
It skips incomplete, restricted or conflicting records, including photos
that multiple players share. Each accepted file keeps its source, creator,
attribution, license, revision and adaptation details. The apps link to
`CREDITS.md` from the Wikimedia Commons entry in Licenses.

Vision uses eye landmarks and face width to align each person. It rejects
a second face at least 65% as wide as the largest face. A 9 by 9 grid checks
how much of the face falls inside one person mask. The winning mask must
cover at least 54 points, including 21 of the central 25. Other people may
cover at most 18 points. The crop uses the intersection of the selected
person and the accurate segmentation mask. The processor leaves room for
hair and caps, softens the shoulders and preserves the transparent margins.

A 252 by 252 WebP holds a 63 by 63 area on the reference tile. The target
face width is 41% of each half. The center positions are 33.6 and 78.4 on
a 112 by 63 tile. The flag centers are (16, 42) and (96, 42). Only a left
portrait below −0.2 radians or a right portrait above 0.2 radians of yaw
is mirrored. Text or logos in a photo can appear reversed. The flags and
names always stay in their original order.

### Generate and review a batch

Run the manual workflow with 1 to 500 players per batch. It starts with
the reference players, then checks players without records and the oldest
records first. Each run reads the last published batch. It has read-only
permissions and produces a review artifact. Running it does not publish
photos or change the apps.

To verify the processor and generator locally, use macOS 14 or later,
Swift, Python 3.9 or later and `cwebp`. Keep the output outside the app
checkout.

```
cd scripts/tennis-portraits
python3 -B test_generate.py
work=$(mktemp -d)
swiftc -O -D PORTRAIT_TESTS portrait.swift -o "$work/test-portrait"
"$work/test-portrait"
swiftc -O portrait.swift -o "$work/portrait"
python3 -B generate.py --roster ../../android/core/src/main/resources/TennisPlayers.tsv \
  --athletes ../../android/core/src/main/resources/Athletes.tsv \
  --processor "$work/portrait" --output "$work/feed" --limit 40
```

Before any separately approved publication, review the crops, source
identity, licenses and credits. Keep the previous `state.json` and images
for cached versions. Publish the reviewed `portraits/` directory,
`state.json`, `CREDITS.md`, `index.tsv` and `index.sha256` together at the
root of the separate `athlete-portraits` branch. Keep `Athletes.tsv`
and its hexadecimal SHA-256 digest followed by a newline in `Athletes.sha256`
on that branch. The apps check all three digests daily. The tennis roster
is the only feed that publishes automatically. Never publish source photos.
The app requests the index only when its checksum changes, then loads
individual images through the artwork cache. A missing index or a failed
photo leaves known flags in place.
