import hashlib
import json
from pathlib import Path
import sys
import tempfile
import unittest

sys.path.insert(0, str(Path(__file__).resolve().parents[1]/'bridge'))
from updates import UpdateCatalog, byte_range


class CatalogTests(unittest.TestCase):
    def test_only_a_complete_published_artifact_is_offered(self):
        with tempfile.TemporaryDirectory() as directory:
            root = Path(directory)
            catalog = UpdateCatalog(root)
            self.assertEqual(catalog.manifest(), {'available': False})
            blob = b'apk-bytes'
            digest = hashlib.sha256(blob).hexdigest()
            meta = {'buildNumber': 2, 'version': '1.1', 'bytes': len(blob), 'sha256': digest}
            (root/'latest.json').write_text(json.dumps(meta))
            self.assertFalse(catalog.manifest()['available'])
            (root/(digest+'.apk')).write_bytes(blob[:-1])
            self.assertFalse(catalog.manifest()['available'])
            (root/(digest+'.apk')).write_bytes(blob)
            self.assertTrue(catalog.manifest()['available'])
            self.assertEqual(catalog.manifest()['url'], '/v1/app/apk/'+digest)

    def test_traversal_cannot_read_any_local_file(self):
        catalog = UpdateCatalog('/tmp')
        for digest in ('../../etc/passwd', '', 'A'*64, 'a'*64+'?token=bad'):
            self.assertIsNone(catalog.artifact(digest))

    def test_resumable_download_ranges(self):
        self.assertEqual(byte_range(None, 100), (0, 99, False))
        self.assertEqual(byte_range('bytes=40-', 100), (40, 99, True))
        self.assertEqual(byte_range('bytes=40-50', 100), (40, 50, True))
        self.assertEqual(byte_range('bytes=40-999', 100), (40, 99, True))
        for value in ('bytes=100-', 'bytes=-1', 'bytes=50-40', 'bytes=0-1,3-4', 'garbage'):
            with self.subTest(value=value), self.assertRaises(ValueError):
                byte_range(value, 100)


if __name__ == '__main__': unittest.main()
