#!/usr/bin/env python3
"""Build the offline ATP/WTA singles name index from Wikidata (CC0).

Run with Python 3.9+ and no arguments to update both apps. Use --output PATH
to generate a single file for the update feed. No API key or guide is used.
Data and query service terms: https://www.wikidata.org/wiki/Wikidata:Data_access
"""
import argparse
from collections import defaultdict
from datetime import date, datetime, timezone
import gzip
import json
from pathlib import Path
import re
import unicodedata
from urllib.parse import urlencode
from urllib.request import Request, urlopen

ROOT = Path(__file__).resolve().parents[1]
BUNDLES = (
    ROOT / "apple/Packages/NavigatorKit/Sources/NavigatorKit/Resources/TennisPlayers.tsv",
    ROOT / "android/core/src/main/resources/TennisPlayers.tsv",
)
HEADER = "# navigator-tennis-v1"
TOURS = {"ATP": "P536", "WTA": "P597"}
# Tour profiles identify potential singles players. Restrict to recent
# generations and skip anyone with a reported death or end of career.
PLAYERS = """SELECT DISTINCT ?player (lang(?label) AS ?lang) ?label ?birth ?retired ?country ?start ?end ?alias WHERE {
  ?player wdt:TOUR_ID ?tour; wdt:P641 wd:Q847; wdt:P569 ?birth; p:P1532 ?statement; rdfs:label ?label.
  FILTER (?birth >= "1980-01-01"^^xsd:dateTime && lang(?label) IN ("en", "mul"))
  FILTER NOT EXISTS { ?player wdt:P570 ?death }
  ?statement ps:P1532 ?country; a wikibase:BestRank.
  OPTIONAL { ?statement pq:P580 ?start }
  OPTIONAL { ?statement pq:P582 ?end }
  OPTIONAL { ?player wdt:P2032 ?retired }
  OPTIONAL { ?player skos:altLabel ?alias FILTER(lang(?alias) IN ("en", "mul")) }
}
"""
# Resolve separately so a second, unmapped sport country cannot disappear
# in a join and leave an apparently unambiguous first country.
COUNTRIES = """SELECT ?country ?code ?start ?end WHERE {
  ?country p:P984 ?statement.
  ?statement ps:P984 ?code; a wikibase:BestRank.
  OPTIONAL { ?statement pq:P580 ?start }
  OPTIONAL { ?statement pq:P582 ?end }
}
"""


def query(sparql):
    url = "https://query.wikidata.org/sparql?" + urlencode({"query": sparql, "format": "json"})
    request = Request(url, headers={
        "User-Agent": "NavigatorRoster/1.0 (https://github.com/AyaanZaveri/navigator)",
        "Accept": "application/sparql-results+json",
        "Accept-Encoding": "gzip",
    })
    with urlopen(request, timeout=90) as response:
        stream = gzip.GzipFile(fileobj=response) if response.headers.get("Content-Encoding") == "gzip" else response
        rows = json.loads(stream.read(16 * 1024 * 1024))["results"]["bindings"]
    for row in rows:
        yield {k: v["value"].removeprefix("http://www.wikidata.org/entity/") if v["type"] == "uri"
               else v["value"] for k, v in row.items()}


def current(row, today):
    """Treat an end date as the first day the claim is no longer reliable."""
    def when(key, fallback):
        return date.fromisoformat(row[key].split("T")[0]) if key in row else fallback

    try:
        return when("start", date.min) <= today < min(when("end", date.max), when("retired", date.max))
    except ValueError:
        return False


def clean_name(value):
    name = unicodedata.normalize("NFC", " ".join(value.split()))
    if " " not in name or len(name.encode("utf-16-le")) > 240:
        return None
    for word in name.split():
        if not word[0].isalpha():
            return None
        if any(unicodedata.category(c)[0] not in "LM" and c not in "-‐‑'’ʻʼ" for c in word.removesuffix(".")):
            return None
    return name


def words(name):
    return tuple("".join(c for c in unicodedata.normalize("NFD", word.casefold()) if c.isalpha())
                 for word in name.split())


def aliases(name, rows):
    # Single names, nicknames and inverted names would create spurious surname
    # matches. The apps already handle case, accents and reversed names.
    full = words(name)
    seen = {full, full[::-1]}
    result = []
    candidates = {clean_name(row.get(field, "")) for row in rows for field in ("label", "alias")}
    for alias in sorted(candidates - {None}):
        parts = words(alias)
        if parts in seen or parts == full[1:] or (parts[0] != full[0] and parts[-1] != full[-1]):
            continue
        seen.add(parts)
        result.append(alias)
    return result[:8]


def roster(countries, tours, today):
    codes = defaultdict(set)
    for row in countries:
        if current(row, today):
            codes[row["country"]].add(row["code"])
    # Some P1532 statements point to the kingdom instead of the country.
    codes["Q756617"].update(codes["Q35"])  # Kingdom of Denmark
    codes["Q29999"].update(codes["Q55"])  # Kingdom of the Netherlands

    players = defaultdict(list)
    for tour, rows in tours.items():
        for row in rows:
            if current(row, today):
                players[row["player"]].append((tour, row))
    lines = [HEADER]
    for qid in sorted(players):
        entries = players[qid]
        identities = {(tour, row["country"]) for tour, row in entries}
        if len(identities) != 1 or not re.fullmatch(r"Q[1-9][0-9]{0,11}", qid):
            continue
        tour, country = identities.pop()
        # English labels often use the short name seen on a scoreboard. If
        # absent, look for the language-independent Wikidata default.
        labels = sorted({(row["lang"], row["label"]) for _, row in entries})
        name = next(filter(None, (clean_name(label) for _, label in labels)), None)
        if not name or len(codes[country]) != 1:
            continue
        code = next(iter(codes[country]))
        if not re.fullmatch("[A-Z]{3}", code) or code == "GDR":
            continue
        other = aliases(name, [row for _, row in entries])
        fields = [qid, tour, code, name]
        if other:
            fields.append("|".join(other))
        lines.append("\t".join(fields))
    return ("\n".join(lines) + "\n").encode("utf-8")


def validate(data):
    rows = data.decode().splitlines()[1:]
    if len(rows) > 30000 or len(data) > 4 * 1024 * 1024:
        raise ValueError("Roster exceeds app limits")
    for tour in TOURS:
        if sum(row.split("\t")[1] == tour for row in rows) < 500:
            raise ValueError(f"Incomplete {tour} roster")


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--output", type=Path, help="Write one feed file instead of updating both bundles")
    args = parser.parse_args()
    today = datetime.now(timezone.utc).date()
    tours = {tour: query(PLAYERS.replace("TOUR_ID", prop)) for tour, prop in TOURS.items()}
    data = roster(query(COUNTRIES), tours, today)
    validate(data)
    for path in [args.output] if args.output else BUNDLES:
        path.parent.mkdir(parents=True, exist_ok=True)
        path.write_bytes(data)
    print(f"Generated {len(data.splitlines()) - 1} players in {len(data)} bytes.")


if __name__ == "__main__":
    main()
