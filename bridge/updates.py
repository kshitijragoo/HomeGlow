"""Published APKs are immutable; manifest is switched only after verification."""
import json
import re
from pathlib import Path


class UpdateCatalog:
    def __init__(self, root):
        self.root = Path(root)

    def manifest(self):
        try:
            data = json.loads((self.root / 'latest.json').read_text())
            digest = data['sha256']
            file = self.artifact(digest)
            if (type(data['buildNumber']) is not int or data['buildNumber'] <= 0
                    or not isinstance(data['version'], str) or not file
                    or file.stat().st_size != data['bytes']):
                return {'available': False}
            return {**data, 'available': True, 'url': '/v1/app/apk/' + digest}
        except (OSError, ValueError, KeyError, TypeError):
            return {'available': False}

    def artifact(self, digest):
        if not re.fullmatch(r'[0-9a-f]{64}', digest):
            return None
        path = self.root / (digest + '.apk')
        return path if path.is_file() else None


def byte_range(header, size):
    if header is None:
        return 0, size - 1, False
    match = re.fullmatch(r'bytes=(\d+)-(\d*)', header)
    if not match:
        raise ValueError('Invalid range')
    start = int(match[1])
    end = int(match[2]) if match[2] else size - 1
    if start >= size or end < start:
        raise ValueError('Unsatisfiable range')
    return start, min(end, size - 1), True
