import io
import json
import unittest
from unittest.mock import patch
import security_scan


class ScanTest(unittest.TestCase):
    queries = [{'package': {'ecosystem': 'Maven', 'name': 'example:component'}, 'version': '1'}]

    def reply(self, data):
        return io.BytesIO(json.dumps(data).encode())

    @patch('security_scan.urllib.request.urlopen')
    def test_clean_result(self, urlopen):
        urlopen.return_value = self.reply({'results': [{}]})
        self.assertEqual([], security_scan.scan(self.queries)[0]['advisories'])

    @patch('security_scan.urllib.request.urlopen')
    def test_advisory_is_not_dropped(self, urlopen):
        urlopen.return_value = self.reply({'results': [{'vulns': [{'id': 'TEST-ADVISORY'}]}]})
        self.assertEqual('TEST-ADVISORY', security_scan.scan(self.queries)[0]['advisories'][0]['id'])

    @patch('security_scan.time.sleep')
    @patch('security_scan.urllib.request.urlopen')
    def test_errors_missing_results_and_incomplete_pages_fail_closed(self, urlopen, sleep):
        for data in [{'results': []}, {'results': [{'error': 'unavailable'}]},
                     {'results': [{'next_page_token': 'more'}]}, {'results': [{'vulns': None}]}]:
            urlopen.side_effect = lambda *a, **kw: self.reply(data)
            with self.assertRaises(ValueError):
                security_scan.scan(self.queries)

    def test_inventory_has_patched_runtime_and_test_coordinates(self):
        items = security_scan.inventory()
        self.assertTrue(any(x['package']['name'] == 'url' and x['version'] == '2.5.9' for x in items))
        self.assertTrue(any(x['package']['name'] == 'org.json:json' and x['version'] == '20260719' for x in items))


if __name__ == '__main__':
    unittest.main()
