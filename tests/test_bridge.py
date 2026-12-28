import importlib.util
import sys
import json
from pathlib import Path
import ssl
import threading
import unittest
import urllib.request
import urllib.error
import tempfile
import hashlib
from unittest.mock import patch
import copy
import base64
from cryptography.hazmat.primitives.asymmetric import ec
from test_phone_auth import signed,public

ROOT = Path(__file__).resolve().parents[1]
sys.path.insert(0, str(ROOT/'bridge'))
spec = importlib.util.spec_from_file_location('bridge', ROOT/'bridge/server.py')
bridge = importlib.util.module_from_spec(spec)
spec.loader.exec_module(bridge)


class ValidationTests(unittest.TestCase):
    def test_confirmed_sleep_colour(self):
        self.assertEqual(bridge.validate({'preset':'sleep'})[3], '180500')

    def test_original_is_a_native_effect_without_fake_brightness(self):
        self.assertEqual(bridge.validate({'preset':'original'}), (None, None, 'original', None))

    def test_malformed_and_command_injection_rejected(self):
        for value in ({'color':'$(id)', 'brightness':100}, {'color':'FFFFFF','brightness':True},
                      {'color':'FFFFFF','brightness':float('nan')}, {'color':'FFFFFF','brightness':101},
                      {'preset':'before-test'}, {'preset':'sleep','color':'000000'},
                      {'command':'reboot'}, [], None):
            with self.subTest(value=value), self.assertRaises((ValueError,TypeError)):
                bridge.validate(value)

    def test_busy_hardware_does_not_queue_another_command(self):
        lighting = bridge.Lighting({})
        with lighting.lock, self.assertRaises(BlockingIOError):
            lighting.apply({'preset':'sleep'})

    def test_failed_hardware_does_not_report_success(self):
        lighting = bridge.Lighting({'openrgb':'/missing','openrgb_config':'/tmp/no-such-home-glow'})
        with self.assertRaises(RuntimeError):
            lighting.apply({'preset':'sleep'})
        self.assertFalse(lighting.snapshot()['known'])


class EngineReadbackTests(unittest.TestCase):
    def setUp(self):
        self.temp = tempfile.TemporaryDirectory()
        self.folder = Path(self.temp.name)
        (self.folder/'profiles').mkdir()
        self.lighting = bridge.Lighting({'openrgb':'/fake/openrgb','openrgb_config':str(self.folder)})
        self.report = {'controllers': [
            {'name':'ENE DRAM','active_mode':0,'modes':[{'name':'Static'}],'colors':[1304]*8},
            {'name':'ENE DRAM','active_mode':0,'modes':[{'name':'Static'}],'colors':[1304]*8},
            {'name':'ASUS PRIME B550M-A','active_mode':0,'modes':[{'name':'Static','colors':[1304]}],
             'colors':[0,0,0], 'zones':[{'leds_count':2},{'leds_count':1}]}
        ]}

    def tearDown(self): self.temp.cleanup()

    def save_snapshot(self):
        (self.folder/'profiles/phone-current.json').write_text(json.dumps(self.report))

    def test_write_is_checked_against_a_separate_engine_snapshot(self):
        with patch.object(bridge.subprocess,'run') as run, patch.object(bridge,'save_snapshot',side_effect=self.save_snapshot) as snapshot:
            result = self.lighting.apply({'preset':'sleep'})
        self.assertTrue(result['known'])
        self.assertEqual(result['output'],'180500')
        self.assertIn('--nodetect',run.call_args.args[0])
        self.assertNotIn('--server',run.call_args.args[0])
        snapshot.assert_called_once()

    def test_missing_controller_wrong_colour_and_zero_fan_size_are_rejected(self):
        original = copy.deepcopy(self.report)
        for failure in ('missing','wrong-colour','zero-header'):
            self.report = copy.deepcopy(original)
            if failure == 'missing':self.report['controllers'].pop(0)
            elif failure == 'wrong-colour':self.report['controllers'][0]['colors'][3]=0
            else:self.report['controllers'][2]['zones'][1]['leds_count']=0
            with self.subTest(failure=failure), patch.object(bridge.subprocess,'run'), patch.object(bridge,'save_snapshot',side_effect=self.save_snapshot):
                with self.assertRaises(RuntimeError):self.lighting.apply({'preset':'sleep'})
                self.assertFalse(self.lighting.snapshot()['known'])

    def test_original_checks_rainbow_on_every_controller(self):
        for c in self.report['controllers']:c['modes'][0]['name']='Rainbow'
        with patch.object(bridge.subprocess,'run'), patch.object(bridge,'save_snapshot',side_effect=self.save_snapshot):
            result=self.lighting.apply({'preset':'original'})
        self.assertTrue(result['animated'])
        self.assertIsNone(result['brightness'])
        self.assertIsNone(result['color'])

    def test_engine_unavailable_does_not_claim_success(self):
        with patch.object(bridge.subprocess,'run'), patch.object(bridge,'save_snapshot',side_effect=OSError('offline')):
            with self.assertRaises(RuntimeError):self.lighting.apply({'preset':'sleep'})
        self.assertFalse(self.lighting.snapshot()['known'])


class HTTPSecurityTests(unittest.TestCase):
    @classmethod
    def setUpClass(cls):
        config=json.loads((ROOT/'.runtime/server.json').read_text())
        config.update(host='127.0.0.1', subnet='127.0.0.0/24', port=0)
        cls.update_dir=tempfile.TemporaryDirectory()
        folder=Path(cls.update_dir.name)
        cls.phone_key=ec.generate_private_key(ec.SECP256R1())
        phone_path=folder/'approved-phone.json'
        phone_path.write_text(json.dumps({'deviceId':hashlib.sha256(public(cls.phone_key)).hexdigest(),
                                         'publicKey':base64.b64encode(public(cls.phone_key)).decode()}))
        config.update(phone_allowlist=str(phone_path),legacy_lan_pairing=False,activate_funnel_after_phone_approval=False)
        cls.lighting=bridge.Lighting(config)
        cls.server=bridge.Server(config,cls.lighting)
        blob=b'verified-publication-fixture'
        cls.digest=hashlib.sha256(blob).hexdigest()
        folder=Path(cls.update_dir.name)
        (folder/(cls.digest+'.apk')).write_bytes(blob)
        (folder/'latest.json').write_text(json.dumps({'buildNumber':2,'version':'1.1','bytes':len(blob),'sha256':cls.digest}))
        cls.server.updates=bridge.UpdateCatalog(folder)
        cls.thread=threading.Thread(target=cls.server.serve_forever,daemon=True);cls.thread.start()
        # Test listener uses loopback, whereas its certificate correctly names the LAN IP.
        cls.context=ssl.create_default_context(cafile=config['cert']);cls.context.check_hostname=False
        cls.url='https://127.0.0.1:'+str(cls.server.server_port)
        cls.token=config['token']

    @classmethod
    def tearDownClass(cls):
        cls.server.shutdown();cls.server.server_close();cls.thread.join()
        cls.update_dir.cleanup()

    def request(self, path='/v1/state', token=None, body=None, headers=None, sign_request=True):
        headers=dict(headers or {})
        if token is not None:headers['Authorization']='Bearer '+token
        if body is not None:headers['Content-Type']='application/json'
        if sign_request:headers.update(signed(self.phone_key,'GET' if body is None else 'POST',path,body or b''))
        req=urllib.request.Request(self.url+path, data=body, headers=headers)
        return urllib.request.urlopen(req,context=self.context,timeout=3)

    def test_no_or_incorrect_token_is_rejected(self):
        for token in (None,'incorrect'):
            with self.assertRaises(urllib.error.HTTPError) as ctx:
                self.request(token=token)
            self.assertEqual(ctx.exception.code,401)

    def test_token_without_the_approved_phone_key_is_rejected(self):
        for path in ('/v1/state','/v1/app/version','/HomeGlow.apk'):
            with self.assertRaises(urllib.error.HTTPError) as ctx:
                self.request(path,self.token,sign_request=False)
            self.assertEqual(ctx.exception.code,403)

    def test_a_different_phone_with_the_correct_token_is_rejected(self):
        other=ec.generate_private_key(ec.SECP256R1())
        with self.assertRaises(urllib.error.HTTPError) as ctx:
            self.request(token=self.token,headers=signed(other),sign_request=False)
        self.assertEqual(ctx.exception.code,403)

    def test_anonymous_requests_cannot_use_up_the_owners_request_budget(self):
        for _ in range(42):
            with self.assertRaises(urllib.error.HTTPError) as ctx:self.request(sign_request=False)
            self.assertEqual(ctx.exception.code,401)
        with self.request(token=self.token) as response:self.assertEqual(response.status,200)

    def test_endpoint_migration_requires_an_approved_phone_signature(self):
        before=self.server.config.get('dedicated_node_listener')
        self.server.config['dedicated_node_listener']=True
        try:
            with patch.object(bridge,'migration_after_phone_request') as migrate:
                with self.assertRaises(urllib.error.HTTPError):self.request(token=self.token,sign_request=False)
                migrate.assert_not_called()
                with self.request(token=self.token) as response:self.assertEqual(response.status,200)
                migrate.assert_called_once()
        finally:self.server.config['dedicated_node_listener']=before

    def test_unsigned_control_request_never_touches_hardware(self):
        with patch.object(self.lighting,'apply') as apply:
            with self.assertRaises(urllib.error.HTTPError) as ctx:
                self.request('/v1/light',self.token,b'{"preset":"off"}',sign_request=False)
            self.assertEqual(ctx.exception.code,403)
            apply.assert_not_called()

    def test_first_phone_cannot_be_enrolled_through_the_public_proxy(self):
        phone=self.server.phones.path;backup=phone.read_bytes();phone.unlink()
        body=json.dumps({'code':'12345678','publicKey':base64.b64encode(public(self.phone_key)).decode()}).encode()
        try:
            with patch.object(bridge.subprocess,'run') as run:
                with self.assertRaises(urllib.error.HTTPError) as ctx:
                    self.request('/v1/phone/enroll',self.token,body)
                self.assertEqual(ctx.exception.code,403)
                run.assert_not_called()
        finally:phone.write_bytes(backup)

    def test_update_feed_and_apk_require_authentication(self):
        for path in ('/v1/app/version', '/v1/app/apk/'+'a'*64):
            with self.assertRaises(urllib.error.HTTPError) as ctx:
                self.request(path=path)
            self.assertEqual(ctx.exception.code,401)

    def test_authenticated_update_manifest_and_resumable_apk(self):
        with self.request('/v1/app/version', self.token) as response:
            data=json.load(response)
            self.assertEqual(data['sha256'], self.digest)
        with self.request('/v1/app/apk/'+self.digest, self.token, headers={'Range':'bytes=9-'}) as response:
            self.assertEqual(response.status,206)
            self.assertEqual(response.read(),b'publication-fixture')

    def test_unsatisfiable_update_range(self):
        with self.assertRaises(urllib.error.HTTPError) as ctx:
            self.request('/v1/app/apk/'+self.digest,self.token,headers={'Range':'bytes=9999-'})
        self.assertEqual(ctx.exception.code,416)

    def test_valid_token_reads_state_without_touching_hardware(self):
        with patch.object(self.lighting,'apply') as apply:
            with self.request(token=self.token) as response:
                self.assertEqual(response.status,200)
                self.assertFalse(json.load(response)['known'])
            apply.assert_not_called()

    def test_invalid_input_does_not_invoke_subprocess(self):
        with patch.object(bridge.subprocess,'run') as run:
            with self.assertRaises(urllib.error.HTTPError) as ctx:
                self.request('/v1/light',self.token,b'{"color":";reboot","brightness":100}')
            self.assertEqual(ctx.exception.code,400)
            run.assert_not_called()

    def test_untrusted_certificate_is_rejected(self):
        req=urllib.request.Request(self.url+'/v1/state')
        with self.assertRaises(urllib.error.URLError):
            urllib.request.urlopen(req,timeout=3)

    def test_unencrypted_proxy_cannot_bind_a_network_address(self):
        config=dict(self.server.config,host='192.168.1.100',subnet='192.168.1.0/24',port=0,tls=False)
        with self.assertRaises(ValueError):bridge.Server(config,self.lighting)

    def test_other_networks_are_rejected_before_tls_or_auth(self):
        self.assertFalse(self.server.verify_request(None, ('100.64.0.10', 1234)))
        self.assertFalse(self.server.verify_request(None, ('192.168.1.20', 1234)))
        self.assertFalse(self.server.verify_request(None, ('8.8.8.8', 1234)))
        self.assertTrue(self.server.verify_request(None, ('127.0.0.1', 1234)))

    def test_rate_limit(self):
        with self.server.rate_lock:
            import time
            self.server.attempts['127.0.0.1'].extend([time.monotonic()]*40)
        try:
            with self.assertRaises(urllib.error.HTTPError) as ctx:
                self.request(token=self.token)
            self.assertEqual(ctx.exception.code,429)
        finally:
            with self.server.rate_lock:self.server.attempts.clear()


if __name__=='__main__':unittest.main()
