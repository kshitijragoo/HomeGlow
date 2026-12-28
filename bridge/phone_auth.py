"""One approved phone, non-exportable client key, signed requests and replay checks."""
import base64
import hashlib
import hmac
import json
import re
import sqlite3
import threading
import time
import fcntl
from pathlib import Path
from cryptography.exceptions import InvalidSignature
from cryptography.hazmat.primitives import hashes, serialization
from cryptography.hazmat.primitives.asymmetric import ec


class PhoneAuthError(ValueError):
    pass


class PhoneAllowlist:
    def __init__(self, path):
        self.path = Path(path)
        self.ticket = self.path.parent / 'phone-enrollment.json'
        self.lock = threading.RLock()
        self.db = sqlite3.connect(str(self.path.parent/'request-nonces.sqlite3'), check_same_thread=False, timeout=3)
        self.db.execute('CREATE TABLE IF NOT EXISTS nonces (device TEXT, nonce TEXT, expires INTEGER, PRIMARY KEY(device,nonce))')
        self.db.commit()

    def approved(self):
        try:
            data = json.loads(self.path.read_text())
            return data if data.get('deviceId') and data.get('publicKey') else None
        except (OSError, ValueError):
            return None

    @staticmethod
    def key(encoded):
        try:
            if not isinstance(encoded,str) or len(encoded)>512:raise ValueError()
            der = base64.b64decode(encoded,validate=True)
            key = serialization.load_der_public_key(der)
            if not isinstance(key,ec.EllipticCurvePublicKey) or not isinstance(key.curve,ec.SECP256R1):raise ValueError()
            return key, hashlib.sha256(der).hexdigest()
        except (ValueError,TypeError):
            raise PhoneAuthError('Invalid phone key.')

    def signature(self, public_key, device_id, method, path, body, headers):
        now = int(time.time())
        stamp = headers.get('X-Glow-Timestamp','')
        nonce = headers.get('X-Glow-Nonce','')
        supplied_id = headers.get('X-Glow-Device','')
        if not re.fullmatch(r'[0-9]{10,12}',stamp) or abs(now-int(stamp))>120:
            raise PhoneAuthError('Phone authentication failed. Check automatic date and time on your phone.')
        if not re.fullmatch(r'[0-9a-f]{32}',nonce) or not hmac.compare_digest(device_id,supplied_id):
            raise PhoneAuthError('Phone authentication failed.')
        canonical = '\n'.join(('HOME-GLOW-1',device_id,stamp,nonce,method,path,hashlib.sha256(body).hexdigest())).encode()
        try:
            encoded=headers.get('X-Glow-Signature','')
            if len(encoded)>160:raise ValueError()
            signature=base64.b64decode(encoded,validate=True)
            public_key.verify(signature,canonical,ec.ECDSA(hashes.SHA256()))
        except (ValueError,InvalidSignature):
            raise PhoneAuthError('Phone authentication failed.')
        with self.lock:
            try:
                with self.db:
                    self.db.execute('DELETE FROM nonces WHERE expires < ?', (now,))
                    self.db.execute('INSERT INTO nonces VALUES (?,?,?)',(device_id,nonce,now+300))
            except sqlite3.IntegrityError:
                raise PhoneAuthError('This request was already used. Try again.')

    def verify(self, method, path, body, headers):
        approved=self.approved()
        if approved is None:raise PhoneAuthError('This phone needs approval. Open Connection and authorize this phone.')
        key,device_id=self.key(approved['publicKey'])
        if not hmac.compare_digest(device_id,headers.get('X-Glow-Device','')):
            raise PhoneAuthError('This phone is not approved. Open Connection and authorize this phone.')
        self.signature(key,device_id,method,path,body,headers)

    def enroll(self, body, headers, method, path):
        try:
            data=json.loads(body)
            code=data['code']
            if not isinstance(code,str) or not re.fullmatch(r'[0-9]{8}',code):raise ValueError()
            key,device_id=self.key(data['publicKey'])
        except (ValueError,KeyError,TypeError):
            raise PhoneAuthError('Invalid phone authorization details.')
        with self.lock, self.path.with_suffix('.lock').open('a+b') as lockfile:
            fcntl.flock(lockfile,fcntl.LOCK_EX)
            try:ticket=json.loads(self.ticket.read_text())
            except (OSError,ValueError):raise PhoneAuthError('No approval code is active. Ask the PC owner for a new code.')
            if ticket.get('expires',0)<time.time() or not hmac.compare_digest(ticket.get('codeHash',''),hashlib.sha256(code.encode()).hexdigest()):
                raise PhoneAuthError('Approval code is incorrect or expired.')
            if self.approved() and not ticket.get('replace',False):
                raise PhoneAuthError('A phone is already approved. Replacement needs approval on the PC.')
            self.signature(key,device_id,method,path,body,headers)
            approved={'deviceId':device_id,'publicKey':data['publicKey'],'approvedAt':int(time.time())}
            temporary=self.path.with_suffix('.tmp')
            temporary.write_text(json.dumps(approved,indent=2));temporary.chmod(0o600);temporary.replace(self.path)
            self.ticket.unlink()
            return {'approved':True,'deviceId':device_id}
