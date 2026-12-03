#!/usr/bin/env python3
"""Fail-closed OSV inventory scan; standard-library only, no new build dependency.
Default: locked registry crates + direct Maven declarations.
--maven-inventory adds resolved Gradle runtime/test transitive coordinates.
"""
import argparse
import json
from pathlib import Path
import re
import sys
import time
import tomllib
import urllib.request

ROOT = Path(__file__).resolve().parents[1]


def inventory(maven_inventory=None):
    packages = set()
    lock = tomllib.loads((ROOT / 'rustlib/Cargo.lock').read_text())
    for package in lock['package']:
        if package.get('source', '').startswith('registry+'):
            packages.add(('crates.io', package['name'], package['version']))
    gradle = (ROOT / 'app/build.gradle.kts').read_text()
    for group, name, version in re.findall(r'(?:implementation|testImplementation)\("([^:"]+):([^:"]+):([^"$]+)"\)', gradle):
        packages.add(('Maven', f'{group}:{name}', version))
    if maven_inventory:
        lines = Path(maven_inventory).read_text().splitlines()
        if not lines:
            raise ValueError('Resolved Maven inventory is empty')
        for line in lines:
            group, name, version = line.strip().split(':')
            packages.add(('Maven', f'{group}:{name}', version))
    return [{'package': {'ecosystem': eco, 'name': name}, 'version': version}
            for eco, name, version in sorted(packages)]


def scan(queries):
    results = []
    for offset in range(0, len(queries), 100):
        batch = queries[offset:offset + 100]
        request = urllib.request.Request('https://api.osv.dev/v1/querybatch',
            json.dumps({'queries': batch}).encode(), {'Content-Type': 'application/json'})
        for attempt in range(3):
            try:
                with urllib.request.urlopen(request, timeout=60) as response:
                    data = json.load(response)
                if len(data['results']) != len(batch):
                    raise ValueError('Incomplete OSV response')
                for result in data['results']:
                    if not isinstance(result, dict) or 'error' in result or result.get('next_page_token'):
                        raise ValueError('OSV returned an error or incomplete page')
                    if not isinstance(result.get('vulns', []), list):
                        raise ValueError('Malformed OSV advisory list')
                break
            except Exception:
                if attempt == 2:
                    raise
                time.sleep(2 ** attempt)
        results.extend(dict(query=q, advisories=r.get('vulns', [])) for q, r in zip(batch, data['results']))
    return results


def main():
    parser = argparse.ArgumentParser()
    parser.add_argument('--maven-inventory')
    parser.add_argument('--output', default='security-results.json')
    args = parser.parse_args()
    try:
        results = scan(inventory(args.maven_inventory))
        Path(args.output).write_text(json.dumps({'checked_at_utc': time.strftime('%Y-%m-%dT%H:%M:%SZ', time.gmtime()),
            'scope': 'Cargo.lock + resolved Maven' if args.maven_inventory else 'Cargo.lock + direct Maven',
            'results': results}, indent=2) + '\n')
        affected = [r for r in results if r['advisories']]
        print(f"OSV: {len(results)} coordinates scanned; {len(affected)} affected")
        for row in affected:
            print(json.dumps(row))
        return 1 if affected else 0
    except Exception as error:
        print(f'Security scan incomplete: {error}', file=sys.stderr)
        return 2


if __name__ == '__main__':
    sys.exit(main())
