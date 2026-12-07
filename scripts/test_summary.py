#!/usr/bin/env python3
"""Print actual JUnit XML counts after Gradle, without exposing test contents."""
from pathlib import Path
import sys
import xml.etree.ElementTree as ET

files = sorted(Path(sys.argv[1]).glob('TEST-*.xml'))
if not files:
    raise SystemExit('No JVM test reports found')
roots = [ET.parse(p).getroot() for p in files]
counts = {key: sum(int(x.attrib.get(key, '0')) for x in roots)
          for key in ('tests', 'failures', 'errors', 'skipped')}
print('JVM XML totals: ' + ', '.join(f'{k}={v}' for k, v in counts.items()))
if not counts['tests'] or counts['failures'] or counts['errors']:
    raise SystemExit('JVM tests failed or were empty')
