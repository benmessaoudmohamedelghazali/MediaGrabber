"""String-resource guards.

v3.9.2 shipped French strings with raw apostrophes (`d'accent`, `l'application`). XML accepts them,
AAPT2 does not: `mergeDebugResources` failed with "Invalid unicode escape sequence in string" and the
android-build job stayed red. This suite catches the class of mistake at review time instead:

  * every ASCII apostrophe inside a string body must be escaped (`\\'`);
  * no resource name may be defined twice in the default config;
  * EN / FR / AR must carry the same keys in every shared strings file.
"""
from pathlib import Path
import collections
import re
import unittest
import xml.etree.ElementTree as ET

ROOT = Path(__file__).resolve().parents[1]
RES = ROOT / 'app/src/main/res'
STRING_FILE = 'strings.xml'


def string_lines(path):
    """Yield (line number, name, body) for every <string> in a file, keeping raw escapes."""
    for number, line in enumerate(path.read_text(encoding='utf-8').splitlines(), start=1):
        match = re.search(r'<string name="([^"]+)"[^>]*>(.*)</string>', line)
        if match:
            yield number, match.group(1), match.group(2)


def names(path):
    return {element.get('name') for element in ET.parse(path).getroot() if element.get('name')}

def string_names(folder):
    found = set()
    for path in (RES / folder).glob('*.xml'):
        found.update(
            element.get('name')
            for element in ET.parse(path).getroot()
            if element.tag == 'string' and element.get('name')
        )
    return found


class StringResourceTest(unittest.TestCase):
    def test_apostrophes_are_escaped(self):
        offenders = []
        for path in sorted(RES.glob('values*/strings.xml')):
            for number, name, body in string_lines(path):
                for index, char in enumerate(body):
                    if char == "'" and (index == 0 or body[index - 1] != '\\'):
                        offenders.append(f'{path.parent.name}/{STRING_FILE}:{number} {name}')
        self.assertEqual([], offenders, 'escape the apostrophe as \\\' in: ' + ', '.join(offenders))

    def test_no_duplicate_names_in_the_default_config(self):
        found = []
        for path in sorted(RES.glob('values/*.xml')):
            try:
                found += [element.get('name') for element in ET.parse(path).getroot()
                          if element.tag.endswith('string') and element.get('name')]
            except ET.ParseError as error:  # pragma: no cover - parse failure is its own bug
                self.fail(f'{path} does not parse: {error}')
        duplicates = sorted(name for name, count in collections.Counter(found).items() if count > 1)
        self.assertEqual([], duplicates, f'duplicate string resources in values/: {duplicates}')

    def test_locales_keep_key_parity(self):
        base = names(RES / 'values' / STRING_FILE)
        for locale in ('fr', 'ar'):
            localised = names(RES / f'values-{locale}' / STRING_FILE)
            self.assertEqual(set(), base - localised,
                             f'{locale} is missing: {sorted(base - localised)}')
            self.assertEqual(set(), localised - base,
                             f'{locale} has keys with no English default: {sorted(localised - base)}')

    def test_kotlin_string_references_exist_in_all_locales(self):
        names_by_locale = {
            locale: string_names(folder)
            for locale, folder in (('en', 'values'), ('fr', 'values-fr'), ('ar', 'values-ar'))
        }
        used = set()
        for path in (ROOT / 'app/src/main/java').rglob('*.kt'):
            used.update(re.findall(r'(?<!android\.)R\.string\.([A-Za-z0-9_]+)', path.read_text(encoding='utf-8')))
        for locale, defined in names_by_locale.items():
            self.assertEqual(set(), used - defined,
                             f'{locale} is missing referenced keys: {sorted(used - defined)}')


if __name__ == '__main__':
    unittest.main()
