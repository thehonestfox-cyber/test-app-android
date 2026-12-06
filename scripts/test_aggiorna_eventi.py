import json
import tempfile
import unittest
from datetime import datetime
from pathlib import Path
from unittest.mock import patch

import aggiorna_eventi as feed


def matchday(slug, home, away, kickoff="16:15"):
    return (
        "<h3>Domenica 6 Dic 2026</h3>"
        f'<a href="/calcio/{slug}/partite/2026/giornata-15/{home.lower()}-{away.lower()}"></a>'
        f"<span>{home}</span><span>{kickoff}</span><span>{away}</span>"
    )


class LaLigaTest(unittest.TestCase):
    def test_shared_sky_parser_with_real_kickoff_and_no_placeholder(self):
        html = matchday("liga", "Athletic", "Madrid") + matchday("liga", "Osasuna", "Elche", "—")
        fixtures = feed.parse_laliga(html)
        expected = int(datetime.fromisoformat("2026-12-06T15:15:00+00:00").timestamp() * 1000)
        self.assertEqual(fixtures, [feed.Fixture("ES", 15, "Athletic", "Madrid", expected)])
        self.assertEqual(feed.parse_serie_a(html), [])
        self.assertEqual(feed.parse_serie_a(matchday("serie-a", "Roma", "Lazio"))[0].league, "A")

    def test_writes_es_in_eventi_and_keeps_cached_matches_when_source_fails(self):
        with tempfile.TemporaryDirectory() as directory:
            out = Path(directory) / "eventi.json"
            with patch.object(feed, "OUT", out), patch.object(feed, "datetime", wraps=datetime) as clock:
                clock.now.return_value = datetime(2026, 12, 5, 12, tzinfo=feed.ROME)
                with patch.object(feed, "http", side_effect=lambda url: matchday("liga", "Osasuna", "Elche")
                                  if url == feed.URL_LALIGA else None), patch.object(feed, "fetch_sport", return_value=None):
                    feed.main()
                data = json.loads(out.read_text())
                self.assertEqual(set(data["fixtures"]), {"A", "B", "C", "ES"})
                self.assertEqual(data["stato"]["ES"], "ok")
                self.assertEqual(data["fixtures"]["ES"][0]["h"], "Osasuna")
                with patch.object(feed, "http", return_value=None), patch.object(feed, "fetch_sport", return_value=None):
                    feed.main()
                updated = json.loads(out.read_text())
                self.assertEqual(updated["stato"]["ES"], "errore di rete")
                self.assertEqual(updated["fixtures"]["ES"], data["fixtures"]["ES"])
