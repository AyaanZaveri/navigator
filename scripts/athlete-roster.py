#!/usr/bin/env python3
"""Generate Navigator's offline individual sports roster from Wikidata (CC0).

Run with Python 3.9+ to update both apps, or --output PATH for one copy.
https://www.wikidata.org/wiki/Wikidata:Data_access
"""
import argparse
from collections import defaultdict
from datetime import datetime, timezone
import importlib.util
from pathlib import Path
import re
import time
from urllib.error import HTTPError, URLError

# Use the same query client, validity checks and name rules as tennis.
spec = importlib.util.spec_from_file_location("tennis", Path(__file__).with_name("tennis-roster.py"))
tennis = importlib.util.module_from_spec(spec)
spec.loader.exec_module(tennis)

BUNDLES = tuple(path.with_name("Athletes.tsv") for path in tennis.BUNDLES)
HEADER = "# navigator-athletes-v1"
# Candidate caps, sport IDs (P641), and occupation IDs (P106). Athletes can
# have multiple sports. Keep such identities in each relevant search scope.
SPORTS = {
    "MMA": (3000, "Q114466", "Q11607585"),
    "BOXING": (3900, "Q32112 Q2631720", "Q11338576 Q22269196"),
    "KICKBOXING": (700, "Q178678 Q120931", "Q11296761"),
    "WRESTLING": (1200, "Q42486 Q327223 Q389654 Q838089", "Q12369333"),
    "JUDO": (1200, "Q11420", "Q6665249"),
    "TAEKWONDO": (850, "Q36389", "Q13382533"),
    "KARATE": (600, "Q11419", "Q9017214"),
    "FENCING": (900, "Q12100", "Q13381863"),
    "BADMINTON": (1200, "Q7291", "Q13141064"),
    "TABLETENNIS": (1100, "Q3930", "Q13382519"),
    "SQUASH": (500, "Q133201", "Q16278103"),
    "DARTS": (500, "Q131471", "Q18574233"),
    "SNOOKER": (500, "Q11015", "Q17165321"),
    "POOL": (400, "Q11020 Q1063445 Q2060479 Q163853", "Q20540007"),
    "CHESS": (1500, "Q718", "Q10873124"),
    "GOLF": (1300, "Q5377 Q7248073", "Q11303721"),
    "SURFING": (500, "Q159992", "Q13561328"),
}

# Shortlisting separately avoids a large fan-out of names, country history
# and aliases before LIMIT. Include retired athletes for replay broadcasts.
CANDIDATES = """SELECT DISTINCT ?player ?n WHERE {
  SUBJECTS
  ?player wdt:P569 ?birth; wdt:P31 wd:Q5; wikibase:sitelinks ?n .
  FILTER (?birth >= "YEAR-01-01"^^xsd:dateTime && ?n >= 2)
  FILTER NOT EXISTS { ?player wdt:P570 ?death }
} ORDER BY DESC(?n) ?player LIMIT COUNT"""
DETAILS = """SELECT DISTINCT ?player (lang(?label) AS ?lang) ?label ?country ?start ?end ?alias ?wiki WHERE {
  VALUES ?player { IDS }
  ?player rdfs:label ?label. FILTER (lang(?label) IN ("en","mul"))
  OPTIONAL {
    ?player p:P1532 ?statement.
    ?statement ps:P1532 ?country; a wikibase:BestRank.
    OPTIONAL { ?statement pq:P580 ?start }
    OPTIONAL { ?statement pq:P582 ?end }
  }
  OPTIONAL { ?player skos:altLabel ?alias FILTER (lang(?alias) IN ("en","mul")) }
  OPTIONAL { ?article schema:about ?player; schema:isPartOf <https://en.wikipedia.org/>; schema:name ?wiki }
}"""


def query(sparql):
    # Requests are serial. Respect the service's backoff on transient failures.
    for attempt in range(4):
        try:
            return list(tennis.query(sparql))
        except (URLError, TimeoutError) as error:
            delay = 2 ** (attempt + 1)
            if isinstance(error, HTTPError):
                if error.code != 429 and error.code < 500:
                    raise
                retry = error.headers.get("Retry-After", "")
                if retry.isdigit():
                    delay = max(delay, int(retry))
            if attempt == 3:
                raise
            time.sleep(delay)


def candidates(sport, limit, sports, occupations):
    subjects = " UNION ".join(
        "{ ?player wdt:" + prop + " wd:" + qid + " }"
        for prop, group in (("P641", sports), ("P106", occupations)) for qid in group.split()
    )
    # Pool players can remain active well into their seventies.
    year = "1940" if sport == "POOL" else "1960"
    rows = query(CANDIDATES.replace("SUBJECTS", subjects).replace("COUNT", str(limit)).replace("YEAR", year))
    return {row["player"] for row in rows if re.fullmatch(r"Q[1-9][0-9]{0,11}", row["player"])}


def load():
    players = defaultdict(set)
    for sport, config in SPORTS.items():
        ids = candidates(sport, *config)
        print(f"{sport}: {len(ids)} candidates", flush=True)
        for qid in ids:
            players[qid].add(sport)
    ids = sorted(players)
    rows = []
    # Keep the encoded request comfortably below the endpoint's URL limit.
    for offset in range(0, len(ids), 350):
        batch = " ".join("wd:" + qid for qid in ids[offset:offset + 350])
        rows.extend(query(DETAILS.replace("IDS", batch)))
    return players, rows


def country_codes(countries, today):
    codes = defaultdict(set)
    for row in countries:
        if tennis.current(row, today):
            codes[row["country"]].add(row["code"])
    codes["Q756617"].update(codes["Q35"])  # Kingdom of Denmark
    codes["Q29999"].update(codes["Q55"])  # Kingdom of the Netherlands
    # Home nations compete separately in sports such as darts and snooker.
    # They have their own flags in SportsTeams, but no Olympic team code.
    for country, code in (("Q21", "ENG"), ("Q22", "SCO"), ("Q25", "WAL")):
        codes[country].add(code)
    return codes


def represented_country(codes, claims, today):
    # Compare all active P1532 claims before discarding any unmapped code.
    # Birthplace and citizenship cannot identify the represented country.
    options = set()
    for claim in claims:
        if tennis.current(claim, today):
            options.update(codes.get(claim.get("country"), ()) or {"---"})
    if len(options) != 1:
        return "---"
    code = options.pop()
    return code if re.fullmatch("[A-Z]{3}", code) and code != "GDR" else "---"


def roster(countries, players, rows, today):
    codes = country_codes(countries, today)
    grouped = defaultdict(list)
    for row in rows:
        grouped[row["player"]].append(row)
    lines = [HEADER]
    for qid in sorted(players):
        if not re.fullmatch(r"Q[1-9][0-9]{0,11}", qid):
            continue
        entries = grouped[qid]
        # Prefer the familiar name on the English sitelink. Wikidata labels
        # can have extra family names, e.g. Charles Oliveira da Silva.
        titles = {re.sub(r" \([^()]+\)$", "", row["wiki"]) for row in entries if "wiki" in row}
        labels = sorted({(row["lang"], row["label"]) for row in entries})
        choices = sorted(titles) + [label for _, label in labels]
        name = next(filter(None, map(tennis.clean_name, choices)), None)
        if not name:
            continue
        code = represented_country(codes, entries, today)
        # A matching first name alone is weak evidence, especially when a
        # label disagrees with the article. Keep surname and full-name variants.
        parts = tennis.words(name)
        family = parts[-2] if len(parts) > 2 and parts[-1] in ("jr", "sr", "ii", "iii", "iv") else parts[-1]
        other = [alias for alias in tennis.aliases(name, entries) if family in tennis.words(alias)]
        for sport in sorted(players[qid]):
            fields = [qid, sport, code, name]
            if other:
                fields.append("|".join(other))
            lines.append("\t".join(fields))
    return ("\n".join(lines) + "\n").encode("utf-8")


def validate(data):
    lines = data.decode().splitlines()
    if not lines or lines[0] != HEADER or not data.endswith(b"\n"):
        raise ValueError("Invalid roster format")
    if len(lines) > 20_001 or len(data) > 3 * 1024 * 1024:
        raise ValueError("Roster exceeds app limits")
    totals = defaultdict(int)
    for line in lines[1:]:
        totals[line.split("\t")[1]] += 1
    for sport, (limit, _, _) in SPORTS.items():
        if totals[sport] < limit // 4:
            raise ValueError(f"Incomplete {sport} roster")


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--output", type=Path, help="Write one feed file instead of updating both bundles")
    args = parser.parse_args()
    today = datetime.now(timezone.utc).date()
    data = roster(query(tennis.COUNTRIES), *load(), today)
    validate(data)
    for path in [args.output] if args.output else BUNDLES:
        path.parent.mkdir(parents=True, exist_ok=True)
        path.write_bytes(data)
    print(f"Generated {len(data.splitlines()) - 1} entries in {len(data)} bytes.")


if __name__ == "__main__":
    main()
