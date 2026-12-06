#!/usr/bin/env python3
"""Genera una tabella offline dai colori delle squadre in pez8-images/index.json."""
import argparse
import json
from pathlib import Path
import re
import time
from urllib.error import HTTPError
from urllib.request import Request, urlopen

INDEX = 'https://raw.githubusercontent.com/fp-pez8/pez8-images/main/index.json'
API = 'https://www.thesportsdb.com/api/v1/json/123/lookupteam.php?id={}'
HEX = re.compile(r'#[0-9a-fA-F]{6}\Z')


def palette(team):
    result = []
    for field in ('strColour1', 'strColour2', 'strColour3'):
        value = (team.get(field) or '').strip().upper()
        if HEX.fullmatch(value) and value not in result:
            result.append(value)
    return result


def read_json(url):
    for attempt in range(3):
        try:
            with urlopen(Request(url, headers={'User-Agent': 'PEZ8 colour table generator',
                                               'Accept': 'application/json'}), timeout=20) as response:
                return json.load(response)
        except HTTPError as error:
            if error.code == 404:
                return {}
            if error.code != 429 and error.code < 500:
                raise
            if attempt == 2:
                raise
            time.sleep(65 if error.code == 429 else 5)
        except (OSError, ValueError):
            if attempt == 2:
                raise
            time.sleep(5)


def kotlin_string(value):
    return json.dumps(value, ensure_ascii=False).replace('$', r'\$')


def generate(index, lookup, output):
    lines = ['package it.pez8', '',
             '// Generato da scripts/aggiorna_colori_squadre.py. Fonte: TheSportsDB (strColour1–3).',
             'internal object SportsDbTeamColors {',
             '    val entries: Map<String, List<Int>> = mapOf(']
    missing = []
    valid, records, total = 0, 0, 0
    seen_names = set()
    for league in index:
        lines.append(f'        // {league["serie"]}')
        for team in league['squadre']:
            name, team_id = team['nome'], team['id']
            if not re.fullmatch(r'[0-9]+', team_id):
                raise ValueError(f'ID non valido per {name}: {team_id}')
            total += 1
            data = lookup(team_id)
            colors = palette(data) if data else []
            if not colors:
                missing.append((name, team_id, 'nessun colore' if data else 'scheda non trovata'))
            if not data:
                continue
            records += 1
            if not colors:
                continue
            valid += 1
            official = data.get('strTeam') or name
            names = [name] if official.casefold() == name.casefold() else [name, official]
            values = ', '.join('0x' + v[1:] for v in colors)
            for label in names:
                if label.casefold() not in seen_names:
                    seen_names.add(label.casefold())
                    lines.append(f'        {kotlin_string(label)} to listOf({values}), // {team_id}')
    for name, team_id, reason in missing:
        print(f'{name} ({team_id}): {reason}', flush=True)
    # Non sostituire una tabella valida con la risposta dimostrativa o un download quasi vuoto.
    if total == 0 or records / total < 0.75:
        raise RuntimeError(f'Risposte TheSportsDB valide per {records}/{total} squadre: tabella non scritta')
    lines.extend(['    )', '}', ''])
    output.parent.mkdir(parents=True, exist_ok=True)
    output.write_text('\n'.join(lines), encoding='utf-8')
    print(f'TheSportsDB: colori presenti per {valid}/{total} squadre.', flush=True)


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--output', type=Path, default=Path('app/src/main/java/it/pez8/SportsDbTeamColors.kt'))
    args = parser.parse_args()
    last_request = 0

    def lookup(team_id):
        nonlocal last_request
        time.sleep(max(0, 2.2 - (time.monotonic() - last_request)))  # limite pubblico: 30 richieste al minuto
        last_request = time.monotonic()
        rows = read_json(API.format(team_id)).get('teams') or []
        return next((row for row in rows if str(row.get('idTeam')) == team_id), None)

    generate(read_json(INDEX), lookup, args.output)


if __name__ == '__main__':
    main()
