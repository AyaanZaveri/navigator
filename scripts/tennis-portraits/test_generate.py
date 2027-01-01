"""Run offline with python3 -B scripts/tennis-portraits/test_generate.py."""
import hashlib
import json
from pathlib import Path
import tempfile
import unittest
from unittest.mock import patch

import generate


def page(**overrides):
    metadata = dict(Artist="<p>Alex <a href='https://example.org'>River</a></p>", Attribution="Alex's Studio",
                    License="cc-by-sa-4.0", LicenseShortName="CC BY-SA 4.0", Copyrighted="True",
                    LicenseUrl="https://creativecommons.org/licenses/by-sa/4.0/", Restrictions="")
    metadata.update(overrides)
    return {"title": "File:Sample (1).jpg", "imageinfo": [{
        "extmetadata": {k: {"value": v} for k, v in metadata.items()}, "sha1": "revision1",
        "thumburl": "https://thumb.wikimedia.org/wikipedia/commons/thumb/a/b/photo.jpg?tracking=1",
        "thumbwidth": 500, "thumbheight": 720, "mime": "image/jpeg",
    }]}


def entity(*claims):
    return {"claims": {"P18": [{"rank": rank, "mainsnak": {"datatype": "commonsMedia",
                                                 "datavalue": {"value": name}}} for rank, name in claims]}}


class PortraitTests(unittest.TestCase):
    def test_only_one_best_ranked_photo(self):
        a, b = ("normal", "one.jpg"), ("normal", "two.jpg")
        self.assertEqual(generate.image_name(entity(a, ("preferred", "three.jpg"))), "File:three.jpg")
        self.assertIsNone(generate.image_name(entity(a, b)))
        self.assertIsNone(generate.image_name(entity(("deprecated", "one.jpg"))))
        self.assertIsNone(generate.image_name(entity(("preferred", "one.jpg|File:two.jpg"))))
        self.assertIsNone(generate.image_name(entity(("preferred", "group.svg"), a)))

    def test_commons_normalizes_and_redirects_a_filename(self):
        response = {"query": {"normalized": [{"from": "File:one.jpg", "to": "File:One.jpg"}],
                              "redirects": [{"from": "File:One.jpg", "to": "File:Sample (1).jpg"}],
                              "pages": [page()]}}
        found = {"entities": {"Q1": entity(("normal", "one.jpg")), "Q2": entity()}}
        with patch.object(generate, "api", side_effect=[found, response]):
            self.assertEqual(generate.source_pages(["Q1", "Q2"]), {"Q1": page(), "Q2": None})

    def test_only_prior_photo_revisions_may_be_omitted(self):
        with patch.object(generate, "request", return_value=b'{"continue":{"iistart":"2021-07-13T03:11:55Z","continue":"||"}}'):
            generate.api("commons.wikimedia", prop="imageinfo")
            with self.assertRaises(ValueError):
                generate.api("www.wikidata", props="claims")
        with patch.object(generate, "request", return_value=b'{"continue":{"other":1}}'):
            with self.assertRaises(ValueError):
                generate.api("commons.wikimedia", prop="imageinfo")

    def test_verified_licenses_and_attribution(self):
        for tag, name, path in [("cc0", "CC0", "publicdomain/zero/1.0/deed.en"),
                                ("cc-by-3.0", "CC BY 3.0", "licenses/by/3.0"),
                                ("cc-by-sa-2.0", "CC BY-SA 2.0", "licenses/by-sa/2.0")]:
            thumb, row = generate.source(page(License=tag, LicenseShortName=name, LicenseUrl="http://creativecommons.org/" + path))
            self.assertNotIn("?", thumb)
            self.assertEqual(row["license"], name)
            self.assertTrue(row["link"].startswith("https://creativecommons.org/"))
            self.assertEqual(row["artist"], "Alex River")
            self.assertEqual(row["attribution"], "Alex's Studio")
        pd = page(License="pd", LicenseShortName="Public domain", LicenseUrl="", Copyrighted="False")
        self.assertEqual(generate.source(pd)[1]["license"], "Public domain")

    def test_polish_sharealike_license_keeps_jurisdiction_and_attribution(self):
        url = "https://creativecommons.org/licenses/by-sa/3.0/pl/"
        fields = dict(License="cc-by-sa-3.0-pl", LicenseShortName="CC BY-SA 3.0 pl", LicenseUrl=url)
        for supplied in (url, url + "deed.en"):
            _, row = generate.source(page(**dict(fields, LicenseUrl=supplied)))
            credits = generate.credits([dict(row, name="Sample", image="sample")])
            self.assertIn(f"Alex River (Alex's Studio) · [CC BY-SA 3.0 pl]({url})", credits)
        for mismatch in [dict(License="cc-by-sa-3.0"), dict(LicenseShortName="CC BY-SA 3.0"),
                         dict(LicenseUrl="https://creativecommons.org/licenses/by-sa/3.0/"),
                         dict(LicenseUrl="https://creativecommons.org/licenses/by-sa/3.0/de/")]:
            with self.subTest(mismatch=mismatch):
                self.assertIsNone(generate.source(page(**dict(fields, **mismatch))))

    def test_rejects_missing_inconsistent_or_restricted_rights(self):
        for item in [None, {}, page(Artist=""), page(Artist="Unknown author"), page(Restrictions="personality"),
                     page(LicenseUrl=""), page(License="cc-by-nc-4.0"), page(LicenseShortName="CC BY-ND 4.0"),
                     page(LicenseUrl="https://creativecommons.org/licenses/by/4.0/"),
                     page(LicenseUrl="https://creativecommons.org.example.org/licenses/by-sa/4.0/"),
                     page(License="pd", LicenseShortName="Public domain", LicenseUrl="", Copyrighted="True")]:
            self.assertIsNone(generate.source(item))
        external = page()
        external["imageinfo"][0]["thumburl"] = "https://example.org/wikipedia/commons/portrait.jpg"
        self.assertIsNone(generate.source(external))

    def test_png_sources_use_the_same_licensing_and_processor(self):
        self.assertEqual(generate.image_name(entity(("normal", "one.png"))), "File:one.png")
        item = page()
        item["imageinfo"][0]["mime"] = "image/png"
        self.assertIsNotNone(generate.source(item))
        with patch("subprocess.run") as process:
            process.return_value.returncode = 1
            self.assertIsNone(generate.encode("processor", b"\x89PNG\r\n\x1a\n"))
            self.assertEqual(process.call_args.args[0][1].suffix, ".png")

    def test_bad_crop_is_skipped(self):
        with patch("subprocess.run") as process:
            process.return_value.returncode = 1
            self.assertIsNone(generate.encode("processor", b"\xff\xd8\xff"))
            process.return_value.returncode = 0
            for invalid in (b"nan", b"inf", b"-1.8"):
                process.return_value.stdout = invalid
                self.assertIsNone(generate.encode("processor", b"\xff\xd8\xff"))

    def test_shared_photo_is_ambiguous_even_across_batches(self):
        with tempfile.TemporaryDirectory() as root, patch.object(generate, "request", return_value=b"jpeg"), \
                patch.object(generate, "encode", return_value=(b"photo", 0.0)):
            roster = Path(root) / "roster.tsv"
            roster.write_text("# navigator-tennis-v1\nQ1\tATP\tUSA\tEvan North\nQ2\tATP\tCAN\tJack North\n")
            output = Path(root) / "feed"
            with patch.object(generate, "source_pages", return_value={"Q1": page(), "Q2": page()}):
                generate.generate(roster, output, "processor", 1)
                self.assertIn("Q1", (output / "index.tsv").read_text())
                generate.generate(roster, output, "processor", 1)
                self.assertEqual((output / "index.tsv").read_text(), "# navigator-portraits-v1\n")

    def test_one_image_for_an_athlete_in_several_sports(self):
        with tempfile.TemporaryDirectory() as directory:
            root = Path(directory)
            tennis, athletes = root / "tennis.tsv", root / "athletes.tsv"
            tennis.write_text("# navigator-tennis-v1\nQ1\tATP\tESP\tAlex North\n")
            rows = "# navigator-athletes-v1\nQ2\tMMA\t---\tSam West\nQ2\tBOXING\tCAN\tSam West\n"
            athletes.write_text(rows)
            with patch.object(generate, "source_pages", return_value={}) as pages:
                generate.generate(tennis, root, "processor", 8, athletes)
                pages.assert_called_once_with(["Q1", "Q2"])
            athletes.write_text(rows + "Q2\tMMA\tUSA\tSam West\n")
            with self.assertRaises(ValueError):
                generate.generate(tennis, root, "processor", 8, athletes)

    def test_rotates_by_id_caches_derivatives_and_keeps_historical_credits(self):
        with tempfile.TemporaryDirectory() as root:
            root = Path(root)
            roster = root / "roster.tsv"
            roster.write_text("# navigator-tennis-v1\nQ1\tATP\tUSA\tEvan North\nQ2\tWTA\tITA\tEmma North\n")
            output = root / "feed"
            def run(when, expected, record):
                with patch.object(generate, "source_pages", return_value={expected: record}) as fetch, \
                        patch("time.time", return_value=when):
                    generate.generate(roster, output, "processor", 1)
                    fetch.assert_called_once_with([expected])
            with patch.object(generate, "request", return_value=b"jpeg") as get, \
                    patch.object(generate, "encode", return_value=(b"alpha", -0.3)):
                run(1, "Q1", page())
                run(2, "Q2", page(License="other"))
                run(3, "Q1", page())
                self.assertEqual(get.call_count, 1)
                blob = (output / "index.tsv").read_bytes()
                digest = hashlib.sha256(b"alpha").hexdigest()
                self.assertEqual(blob.decode(), f"# navigator-portraits-v1\nQ1\t{digest}\t-0.30000000\n")
                self.assertEqual((output / "index.sha256").read_text(), hashlib.sha256(blob).hexdigest() + "\n")
                self.assertEqual((output / f"portraits/{digest}.webp").read_bytes(), b"alpha")
                run(4, "Q2", None)
                run(5, "Q1", None)
                self.assertFalse(json.loads((output / "state.json").read_text())["current"])
                self.assertEqual((output / "index.tsv").read_text(), "# navigator-portraits-v1\n")
                credits = (output / "CREDITS.md").read_text()
                for needle in ["Alex River", "Alex's Studio", "mirror", "removes the background", "CC BY-SA 4.0",
                               "commons.wikimedia.org/wiki/File:Sample_%281%29.jpg", f"{digest}.webp"]:
                    self.assertIn(needle, credits)


if __name__ == "__main__":
    unittest.main()
