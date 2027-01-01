#!/usr/bin/env python3
"""Offline tests for the Wikidata roster generator and both packaged copies."""
import importlib.util
from datetime import date
from pathlib import Path
import unittest

spec = importlib.util.spec_from_file_location("tennis", Path(__file__).with_name("tennis-roster.py"))
tennis = importlib.util.module_from_spec(spec)
spec.loader.exec_module(tennis)

TODAY = date(2026, 12, 31)
COUNTRIES = [{"country": "Q29", "code": "ESP"}, {"country": "Q38", "code": "ITA"}]
PLAYER = {"player": "Q85518537", "lang": "en", "label": "Carlos Alcaraz", "country": "Q29"}


def roster(*rows, countries=COUNTRIES, wta=()):
    return tennis.roster(countries, {"ATP": rows, "WTA": wta}, TODAY).decode().splitlines()[1:]


class TennisRosterTests(unittest.TestCase):
    def test_uses_active_country_and_current_ioc_code(self):
        # Historical country and historical code must both drop out.
        old = {"country": "Q29", "code": "SPA", "end": "1968-01-01T00:00:00Z"}
        rows = [dict(PLAYER, country="Q38", end="2026-12-31T00:00:00Z"),
                dict(PLAYER, start="2026-12-31T00:00:00Z"),
                dict(PLAYER, country="Q38", start="2027-01-01T00:00:00Z")]
        self.assertEqual(roster(*rows, countries=COUNTRIES + [old]), ["Q85518537\tATP\tESP\tCarlos Alcaraz"])

    def test_skips_unknown_expired_and_conflicting_claims(self):
        self.assertEqual(roster(PLAYER, dict(PLAYER, country="Q38")), [])
        self.assertEqual(roster(PLAYER, dict(PLAYER, country="Q999")), [])
        self.assertEqual(roster(PLAYER, wta=[PLAYER]), [])
        self.assertEqual(roster(PLAYER, countries=COUNTRIES + [{"country": "Q29", "code": "SPA"}]), [])
        for extra in [{"retired": "2000-01-01"}, {"end": "2026-01-02"}, {"start": "invalid"},
                      {"country": "Q999", "citizenship": "Q29"}, {"player": "not-an-id"}]:
            self.assertEqual(roster(dict(PLAYER, **extra)), [])

    def test_preserves_spelling_and_filters_aliases_deterministically(self):
        examples = ["Carlos Alcaraz Garfia", "Alcaraz Carlos", "Carlos Alcaráz", "Alcaraz",
                    "Carlos |Test", "C.ar Los", "Carlos Other", "The Champ"]
        rows = [dict(PLAYER, alias=alias) for alias in examples]
        rows.append(dict(PLAYER, lang="mul", label="Carlos Alcaraz Garfia"))
        expected = ["Q85518537\tATP\tESP\tCarlos Alcaraz\tCarlos Alcaraz Garfia|Carlos Other"]
        self.assertEqual(roster(*rows), expected)
        self.assertEqual(roster(*reversed(rows)), expected)
        name = dict(PLAYER, lang="mul", label="  Fe\u0301lix   Auger-Aliassime ")
        self.assertEqual(roster(name)[0].split("\t")[3], "Félix Auger-Aliassime")

    def test_invalid_download_does_not_pass_publication_check(self):
        with self.assertRaises(ValueError):
            tennis.validate(tennis.roster(COUNTRIES, {"ATP": [PLAYER]}, TODAY))

    def test_bundles_match_and_cover_known_players(self):
        apple, android = (p.read_bytes() for p in tennis.BUNDLES)
        self.assertEqual(apple, android)
        tennis.validate(apple)
        self.assertTrue(apple.endswith(b"\n"))
        self.assertNotIn(b"\r", apple)
        header, *lines = apple.decode().splitlines()
        self.assertEqual(header, "# navigator-tennis-v1")
        players = [line.split("\t") for line in lines]
        ids = [row[0] for row in players]
        self.assertEqual(ids, sorted(set(ids)))
        for row in players:
            self.assertIn(len(row), (4, 5))
            self.assertRegex(row[0], r"^Q[1-9][0-9]{0,11}$")
            self.assertIn(row[1], tennis.TOURS)
            self.assertRegex(row[2], r"^[A-Z]{3}$")
            names = [row[3]] + (row[4].split("|") if len(row) == 5 else [])
            self.assertLessEqual(len(names), 9)
            self.assertTrue(all(tennis.clean_name(name) == name for name in names))
        expected = {
            "Q54812588": ["ATP", "ITA", "Jannik Sinner"],
            "Q85518537": ["ATP", "ESP", "Carlos Alcaraz"],
            "Q28672411": ["WTA", "POL", "Maja Chwalińska"],
            "Q509903": ["WTA", "SUI", "Belinda Bencic"],
        }
        for qid, fields in expected.items():
            self.assertEqual(players[ids.index(qid)][1:4], fields)


if __name__ == "__main__":
    unittest.main()
