#!/usr/bin/env python3
"""Genera una tabella offline dai colori delle squadre in pez8-images/index.json."""
import argparse
from concurrent.futures import ThreadPoolExecutor, as_completed
import json
from pathlib import Path
import re
import time
from threading import Lock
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


def read_json(url, wait_for_slot=lambda: None):
    for attempt in range(3):
        try:
            wait_for_slot()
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
    index = read_json(INDEX)
    ids = list(dict.fromkeys(team['id'] for league in index for team in league['squadre']))
    if not all(isinstance(team_id, str) and re.fullmatch(r'[0-9]+', team_id) for team_id in ids):
        raise ValueError('L’indice contiene ID squadra non validi')
    last_request = 0.0
    rate_lock = Lock()

    def wait_for_slot():
        nonlocal last_request
        with rate_lock:
            time.sleep(max(0, 2.2 - (time.monotonic() - last_request)))  # massimo 30 richieste/minuto
            last_request = time.monotonic()

    def lookup(team_id):
        rows = read_json(API.format(team_id), wait_for_slot).get('teams') or []
        return next((row for row in rows if str(row.get('idTeam')) == team_id), None)

    results = {}
    print(f'Leggo i record TheSportsDB di {len(ids)} squadre…', flush=True)
    # Le partenze sono spaziate anche con più richieste in volo, così una risposta lenta non blocca le altre.
    failures = []
    with ThreadPoolExecutor(max_workers=6) as pool:
        pending = {pool.submit(lookup, team_id): team_id for team_id in ids}
        for number, future in enumerate(as_completed(pending), 1):
            team_id = pending[future]
            try:
                results[team_id] = future.result()
            except (OSError, ValueError) as error:
                failures.append(f'{team_id}: {error}')
            if number % 20 == 0:
                print(f'{number}/{len(ids)} risposte elaborate.', flush=True)
    if failures:
        print(f'Errori di rete: {len(failures)}. Primi casi: {"; ".join(failures[:4])}', flush=True)
    generate(index, results.get, args.output)


if __name__ == '__main__':
    main()
