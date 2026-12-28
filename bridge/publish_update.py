"""Publish a signed APK to the authenticated local update feed."""
import argparse
import hashlib
import json
import os
from pathlib import Path
import re
import subprocess
from datetime import datetime, timezone

ROOT = Path(__file__).resolve().parents[1]


def publish(apk):
    apk = Path(apk)
    sdk = Path(os.environ.get('ANDROID_HOME', os.environ.get('ANDROID_SDK_ROOT', str(Path.home()/'Android/Sdk'))))
    versions = sorted((sdk/'build-tools').glob('*'), key=lambda p:tuple(int(n) for n in re.findall(r'\d+',p.name)))
    if not versions: raise RuntimeError('Set ANDROID_HOME to an SDK with build-tools installed')
    tools = versions[-1]
    env = dict(os.environ)
    subprocess.run([str(tools / 'apksigner'), 'verify', str(apk)], check=True, capture_output=True, env=env)
    badging = subprocess.check_output([str(tools / 'aapt'), 'dump', 'badging', str(apk)], text=True)
    match = re.search(r"package: name='home.glow' versionCode='(\d+)' versionName='([^']+)'", badging)
    if not match:
        raise ValueError('APK must be the signed Home Glow app')
    blob = apk.read_bytes()
    digest = hashlib.sha256(blob).hexdigest()
    folder = ROOT / '.runtime/updates'
    folder.mkdir(mode=0o700, parents=True, exist_ok=True)
    manifest = {'buildNumber': int(match[1]), 'version': match[2], 'sha256': digest,
                'bytes': len(blob), 'builtAt': datetime.now(timezone.utc).isoformat()}
    latest = folder / 'latest.json'
    if latest.exists():
        previous = json.loads(latest.read_text())
        if previous['buildNumber'] > manifest['buildNumber']:
            raise ValueError('Refusing to publish an older build')
        if previous['buildNumber'] == manifest['buildNumber'] and previous['sha256'] != digest:
            raise ValueError('A changed APK needs a higher versionCode')
    temporary = folder / '.publishing-apk'
    temporary.write_bytes(blob)
    os.replace(temporary, folder / (digest + '.apk'))
    temp_manifest = folder / '.publishing-manifest'
    temp_manifest.write_text(json.dumps(manifest, indent=2))
    os.replace(temp_manifest, latest)
    print('Published Home Glow ' + manifest['version'] + ' (build ' + str(manifest['buildNumber']) + ')')


if __name__ == '__main__':
    parser = argparse.ArgumentParser()
    parser.add_argument('apk', nargs='?', default=str(ROOT/'dist/HomeGlow.apk'))
    publish(parser.parse_args().apk)
