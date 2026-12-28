"""Owner-side, one-time authorization. Never accepts an internet enrollment request."""
import argparse
import hashlib
import json
import os
from pathlib import Path
import secrets
import time
import fcntl

ROOT=Path(__file__).resolve().parents[1]
parser=argparse.ArgumentParser()
parser.add_argument('--replace',action='store_true',help='Allow replacing the current approved phone after a valid one-time code.')
args=parser.parse_args()
os.umask(0o077)
folder=ROOT/'.runtime'
with (folder/'approved-phone.lock').open('a+b') as lockfile:
    fcntl.flock(lockfile,fcntl.LOCK_EX)
    if (folder/'approved-phone.json').exists() and not args.replace:
        parser.error('A phone is already approved. Use --replace only to deliberately replace it.')
    if args.replace:
        (folder/'approved-phone.json').unlink(missing_ok=True)
    code=f'{secrets.randbelow(100000000):08d}'
    ticket={'codeHash':hashlib.sha256(code.encode()).hexdigest(),'expires':int(time.time())+1800,'replace':args.replace}
    path=folder/'phone-enrollment.json';tmp=path.with_suffix('.tmp');tmp.write_text(json.dumps(ticket));tmp.chmod(0o600);tmp.replace(path)
details=folder/'phone-approval.txt';details.write_text('One-time phone approval code: '+code+'\nExpires in 30 minutes. Enter it in Home Glow → Connection → Authorize this phone, while on home Wi-Fi.\n')
print('One-time approval code:',code,'(valid for 30 minutes)')
