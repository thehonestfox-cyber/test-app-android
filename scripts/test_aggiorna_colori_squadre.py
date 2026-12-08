import tempfile
import unittest
from pathlib import Path

from aggiorna_colori_squadre import generate, palette


class TeamColorGeneratorTest(unittest.TestCase):
    def test_uses_only_unique_six_digit_colors_in_source_order(self):
        self.assertEqual(palette({'strColour1': '#010e80', 'strColour2': '#010E80', 'strColour3': '#fff'}), ['#010E80'])
        self.assertEqual(palette({'strColour1': None, 'strColour2': '#000000', 'strColour3': '#FFFFFF'}), ['#000000', '#FFFFFF'])

    def test_generates_index_names_and_provider_aliases(self):
        index = [{'serie': 'Serie A', 'squadre': [{'nome': 'Inter', 'id': '133681'}]}]
        response = {'strTeam': 'Inter Milan', 'strColour1': '#010E80', 'strColour2': '#000000'}
        with tempfile.TemporaryDirectory() as temp:
            output = Path(temp) / 'table.kt'
            generate(index, lambda _: response, output)
            source = output.read_text()
            self.assertIn('"Inter" to listOf(0x010E80, 0x000000)', source)
            self.assertIn('"Inter Milan" to listOf(0x010E80, 0x000000)', source)
            with self.assertRaises(RuntimeError):
                generate(index, lambda _: None, output)
            self.assertEqual(output.read_text(), source)
