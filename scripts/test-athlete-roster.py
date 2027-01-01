#!/usr/bin/env python3
"""Offline coverage of Wikidata athlete resolution and both app bundles."""
from datetime import date
import importlib.util
from pathlib import Path
import unittest

spec = importlib.util.spec_from_file_location("athletes", Path(__file__).with_name("athlete-roster.py"))
athletes = importlib.util.module_from_spec(spec)
spec.loader.exec_module(athletes)

TODAY = date(2027, 1, 1)
COUNTRIES = [{"country": "Q27", "code": "IRL"}, {"country": "Q30", "code": "USA"}]
PLAYER = {"player": "Q5162259", "lang": "en", "label": "Conor McGregor", "country": "Q27"}


def roster(*rows, countries=COUNTRIES, sports=("MMA",)):
    players = {PLAYER["player"]: set(sports)}
    return athletes.roster(countries, players, rows, TODAY).decode().splitlines()[1:]


class AthleteRosterTests(unittest.TestCase):
    def test_active_sport_country_only(self):
        old = dict(PLAYER, country="Q30", end="2026-12-31T00:00:00Z")
        future = dict(PLAYER, country="Q30", start="2027-01-02T00:00:00Z")
        self.assertEqual(roster(PLAYER, old, future), ["Q5162259\tMMA\tIRL\tConor McGregor"])
        for rows in ([old, future], [PLAYER, dict(PLAYER, country="Q30")],
                     [PLAYER, dict(PLAYER, country="Q999")], [dict(PLAYER, start="invalid")],
                     [dict(PLAYER, country=None, citizenship="Q27", birthplace="Q30")]):
            self.assertEqual(roster(*rows), ["Q5162259\tMMA\t---\tConor McGregor"])
        duplicate = COUNTRIES + [{"country": "Q27", "code": "XYZ"}]
        self.assertEqual(roster(PLAYER, countries=duplicate), ["Q5162259\tMMA\t---\tConor McGregor"])

    def test_home_nations_and_equivalent_sport_countries(self):
        for qid, code in (("Q21", "ENG"), ("Q22", "SCO"), ("Q25", "WAL")):
            self.assertEqual(roster(dict(PLAYER, country=qid))[0].split("\t")[2], code)
        countries = [{"country": "Q35", "code": "DEN"}]
        rows = [dict(PLAYER, country="Q35"), dict(PLAYER, country="Q756617")]
        self.assertEqual(roster(*rows, countries=countries)[0].split("\t")[2], "DEN")

    def test_uses_familiar_sitelink_and_ignores_unreliable_names(self):
        row = dict(PLAYER, wiki="Conor McGregor (fighter)", label="Conor Another")
        aliases = ["Conor McGregor", "Conor Anthony McGregor", "Connor McGregor", "McGregor Conor",
                   "Conor Other", "The Notorious", "Conor |McGregor", "McGregor"]
        rows = [dict(row, alias=alias) for alias in aliases]
        expected = ["Q5162259\tMMA\tIRL\tConor McGregor\tConnor McGregor|Conor Anthony McGregor"]
        self.assertEqual(roster(*rows), expected)
        self.assertEqual(roster(*reversed(rows)), expected)
        self.assertEqual(roster(dict(PLAYER, label="McGregor")), [])
        junior = dict(PLAYER, wiki="Floyd Mayweather Jr.", label="Floyd Mayweather")
        self.assertEqual(roster(junior)[0].split("\t")[3:], ["Floyd Mayweather Jr.", "Floyd Mayweather"])

    def test_sport_scoped_ids_and_publication_limits(self):
        self.assertEqual(roster(PLAYER, PLAYER, sports=["MMA", "BOXING"]),
                         ["Q5162259\tBOXING\tIRL\tConor McGregor", "Q5162259\tMMA\tIRL\tConor McGregor"])
        for data in (b"", b"other\n", (athletes.HEADER + "\n").encode()):
            with self.assertRaises(ValueError):
                athletes.validate(data)
        self.assertLessEqual(sum(c[0] for c in athletes.SPORTS.values()), 20_000)

    def test_bundle_format_and_real_athletes(self):
        apple, android = (path.read_bytes() for path in athletes.BUNDLES)
        self.assertEqual(apple, android)
        athletes.validate(apple)
        self.assertNotIn(b"\r", apple)
        header, *lines = apple.decode().splitlines()
        self.assertEqual(header, "# navigator-athletes-v1")
        records = {}
        for line in lines:
            qid, sport, country, name, *aliases = line.split("\t")
            self.assertRegex(qid, r"^Q[1-9][0-9]{0,11}$")
            self.assertIn(sport, athletes.SPORTS)
            self.assertRegex(country, r"^(?:[A-Z]{3}|---)$")
            self.assertLessEqual(len(aliases), 1)
            names = [name] + (aliases[0].split("|") if aliases else [])
            self.assertLessEqual(len(names), 9)
            self.assertTrue(all(athletes.tennis.clean_name(n) == n for n in names))
            self.assertNotIn((qid, sport), records)
            records[qid, sport] = (country, name)
        self.assertEqual(list(records), sorted(records))
        self.assertEqual(records["Q5162259", "MMA"], ("IRL", "Conor McGregor"))
        self.assertEqual(records["Q285450", "MMA"], ("USA", "Jon Jones"))
        self.assertEqual(records["Q2117769", "BOXING"], ("MEX", "Canelo Álvarez"))
        self.assertEqual(records["Q573463", "BOXING"], ("GBR", "Anthony Joshua"))
        self.assertEqual(records["Q106807", "CHESS"], ("NOR", "Magnus Carlsen"))
        self.assertEqual(records["Q586422", "BADMINTON"], ("DEN", "Viktor Axelsen"))


if __name__ == "__main__":
    unittest.main()
