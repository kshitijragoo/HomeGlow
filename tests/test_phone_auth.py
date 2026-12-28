import base64
import hashlib
import json
from pathlib import Path
import secrets
import sys
import tempfile
import time
import unittest
from concurrent.futures import ThreadPoolExecutor
from cryptography.hazmat.primitives import hashes,serialization
from cryptography.hazmat.primitives.asymmetric import ec

sys.path.insert(0,str(Path(__file__).resolve().parents[1]/'bridge'))
from phone_auth import PhoneAllowlist,PhoneAuthError


def public(key):
    return key.public_key().public_bytes(serialization.Encoding.DER,serialization.PublicFormat.SubjectPublicKeyInfo)


def signed(key,method='GET',path='/v1/state',body=b'',stamp=None,nonce=None):
    device=hashlib.sha256(public(key)).hexdigest()
    stamp=str(int(time.time()) if stamp is None else stamp)
    nonce=nonce or secrets.token_hex(16)
    canonical='\n'.join(('HOME-GLOW-1',device,stamp,nonce,method,path,hashlib.sha256(body).hexdigest())).encode()
    signature=key.sign(canonical,ec.ECDSA(hashes.SHA256()))
    return {'X-Glow-Device':device,'X-Glow-Timestamp':stamp,'X-Glow-Nonce':nonce,
            'X-Glow-Signature':base64.b64encode(signature).decode()}


class PhoneSecurityTests(unittest.TestCase):
    def setUp(self):
        self.temp=tempfile.TemporaryDirectory()
        self.path=Path(self.temp.name)/'approved-phone.json'
        self.auth=PhoneAllowlist(self.path)
        self.key=ec.generate_private_key(ec.SECP256R1())
        self.other=ec.generate_private_key(ec.SECP256R1())

    def tearDown(self):self.auth.db.close();self.temp.cleanup()

    def ticket(self,replace=False,expires=None):
        self.auth.ticket.write_text(json.dumps({'codeHash':hashlib.sha256(b'12345678').hexdigest(),
            'expires':time.time()+600 if expires is None else expires,'replace':replace}))

    def enroll(self,key=None,code='12345678'):
        key=key or self.key
        body=json.dumps({'code':code,'publicKey':base64.b64encode(public(key)).decode()}).encode()
        return self.auth.enroll(body,signed(key,'POST','/v1/phone/enroll',body),'POST','/v1/phone/enroll')

    def approve(self):self.ticket();self.enroll()

    def test_owner_code_approves_one_phone_and_is_consumed(self):
        self.approve()
        self.assertFalse(self.auth.ticket.exists())
        self.auth.verify('GET','/v1/state',b'',signed(self.key))
        with self.assertRaises(PhoneAuthError):self.enroll(self.other)

    def test_missing_and_foreign_device_keys_are_rejected(self):
        self.approve()
        for headers in ({},signed(self.other)):
            with self.assertRaises(PhoneAuthError):self.auth.verify('GET','/v1/state',b'',headers)

    def test_claiming_approved_id_with_another_key_is_rejected(self):
        self.approve();headers=signed(self.other)
        headers['X-Glow-Device']=hashlib.sha256(public(self.key)).hexdigest()
        with self.assertRaises(PhoneAuthError):self.auth.verify('GET','/v1/state',b'',headers)

    def test_method_path_and_body_are_bound_to_the_signature(self):
        self.approve();body=b'{"preset":"sleep"}'
        for method,path,actual in (('GET','/v1/light',body),('POST','/v1/state',body),('POST','/v1/light',b'{"preset":"off"}')):
            with self.subTest(method=method,path=path),self.assertRaises(PhoneAuthError):
                self.auth.verify(method,path,actual,signed(self.key,'POST','/v1/light',body))

    def test_replay_is_rejected_even_after_server_restart(self):
        self.approve();headers=signed(self.key)
        self.auth.verify('GET','/v1/state',b'',headers)
        self.auth.db.close();self.auth=PhoneAllowlist(self.path)
        with self.assertRaises(PhoneAuthError):self.auth.verify('GET','/v1/state',b'',headers)

    def test_stale_or_future_requests_are_rejected(self):
        self.approve()
        for delta in (-121,121):
            with self.assertRaises(PhoneAuthError):self.auth.verify('GET','/v1/state',b'',signed(self.key,stamp=int(time.time())+delta))

    def test_wrong_or_expired_codes_do_not_approve_a_phone(self):
        self.ticket()
        with self.assertRaises(PhoneAuthError):self.enroll(code='00000000')
        self.assertIsNone(self.auth.approved())
        self.ticket(expires=time.time()-1)
        with self.assertRaises(PhoneAuthError):self.enroll()
        self.assertIsNone(self.auth.approved())

    def test_another_phone_requires_explicit_owner_replacement(self):
        self.approve();self.ticket()
        with self.assertRaises(PhoneAuthError):self.enroll(self.other)
        self.ticket(replace=True);self.enroll(self.other)
        with self.assertRaises(PhoneAuthError):self.auth.verify('GET','/v1/state',b'',signed(self.key))
        self.auth.verify('GET','/v1/state',b'',signed(self.other))

    def test_concurrent_enrollment_cannot_approve_two_phones(self):
        self.ticket();second=PhoneAllowlist(self.path)
        def attempt(auth,key):
            body=json.dumps({'code':'12345678','publicKey':base64.b64encode(public(key)).decode()}).encode()
            try:
                auth.enroll(body,signed(key,'POST','/v1/phone/enroll',body),'POST','/v1/phone/enroll')
                return True
            except PhoneAuthError:return False
        try:
            with ThreadPoolExecutor(max_workers=2) as pool:
                futures=[pool.submit(attempt,self.auth,self.key),pool.submit(attempt,second,self.other)]
                self.assertEqual(sum(f.result() for f in futures),1)
        finally:second.db.close()
