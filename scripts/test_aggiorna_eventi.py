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


class SkyCupsTest(unittest.TestCase):
    def test_sky_guides_enrich_only_matching_live_fixtures_and_survive_outage(self):
        events = []
        for comp, match in [('Champions', 'Napoli-Bruges'), ('Europa', 'Milan-Sunderland'),
                            ('Conference', 'Riga-Atalanta'), ('Champions', 'AEK Atene-Galatasaray'),
                            ('Champions', 'Bruges-Napoli'), ('Youth', 'Napoli-Bruges')]:
            cup = f'UEFA {comp} League'
            events.append(dict(t=cup + ': ' + match, c='Calcio', s=cup, i=feed.iso_ms('2026-12-08T21:00:00+01:00'), tv=['Sky', 'TV8']))
        root = 'https://sport.sky.it/calcio/'
        url = root + 'champions-league/2026/12/08/champions-league-partite-oggi-8-dicembre'
        mixed = root + 'champions-league/2026/12/07/avversarie-italiane-champions-europa-conference-league-giornata-6'
        stale = url.replace('/12/08/', '/11/08/')
        html = '''<ul><li>alle 21.00: <strong>NAPOLI-CLUB BRUGGE</strong> su Sky Sport Arena e Sky Sport 253. Telecronaca…</li>
        <li>alle 21.00: Diretta Gol su Sky Sport 251<br>AEK ATENE-GALATASARAY</li></ul>'''
        preview = '''<p><b>Milan-Sunderland è in programma giovedì 10 dicembre alle 21</b> in diretta su Sky Sport Uno, Sky Sport 252 e Sky Sport 4K.</p>
        <p><b>Riga-Atalanta è in programma giovedì 10 dicembre alle 18.45 e s</b>arà visibile su Sky Sport Arena, Sky Sport 254 e in streaming su NOW.</p>'''
        with patch.object(feed, 'http', side_effect=lambda u: {url: html, mixed: preview}.get(u)) as get:
            feed.enrich_cup_tv(events, [], '\n'.join([url, mixed, stale]))
            self.assertNotIn(unittest.mock.call(stale), get.call_args_list)
        self.assertEqual(events[0]['tv'], ['Sky Sport Arena', 'Sky Sport 253', 'TV8'])
        self.assertIn('Sky Sport 252', events[1]['tv'])
        self.assertIn('Sky Sport 254', events[2]['tv'])
        for e in events[3:]:
            self.assertEqual(e['tv'], ['Sky', 'TV8'])
        fresh = [dict(events[0], tv=['Sky'])]; fresh[0].pop('sky_tv')
        with patch.object(feed, 'http', return_value=None):
            feed.enrich_cup_tv(fresh, events, None)
        self.assertEqual(fresh[0]['tv'], ['Sky Sport Arena', 'Sky Sport 253'])
