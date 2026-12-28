import base64
import hashlib
import json
from pathlib import Path
import sys
import tempfile
import unittest
from unittest.mock import patch
from cryptography.hazmat.primitives.asymmetric import ec

sys.path.insert(0,str(Path(__file__).resolve().parents[1]/'bridge'))
import tailscale_node
from test_phone_auth import public


class DedicatedNodeTests(unittest.TestCase):
    def setUp(self):
        tailscale_node._last_public_probe=float('-inf')
        self.temp=tempfile.TemporaryDirectory();self.root=Path(self.temp.name)
        key=ec.generate_private_key(ec.SECP256R1());der=public(key)
        approval=self.root/'approved-phone.json'
        approval.write_text(json.dumps({'deviceId':hashlib.sha256(der).hexdigest(),'publicKey':base64.b64encode(der).decode()}))
        self.config={'phone_allowlist':str(approval),'tailscale_socket':'/run/user/1000/home-glow-tailscale/tailscaled.sock',
            'tailscale_url':'https://home-glow.example.ts.net','dedicated_loopback_port':8446,
            'legacy_tailscale_url':'https://legacy-host.example.ts.net','loopback_port':8445}
        self.status={'BackendState':'Running','Self':{'DNSName':'home-glow.example.ts.net.','CapMap':{'funnel':None}}}
        self.legacy={'Web':{'legacy-host.example.ts.net:443':{'Handlers':{'/':{'Proxy':'http://127.0.0.1:8445'}}}},
                     'AllowFunnel':{'legacy-host.example.ts.net:443':True}}

    def tearDown(self):self.temp.cleanup()

    def test_publication_uses_only_the_dedicated_socket(self):
        with (patch.object(tailscale_node.subprocess,'check_output',side_effect=[json.dumps(self.status), '{}']) as read,
              patch.object(tailscale_node.subprocess,'run') as run):
            result=tailscale_node.activate_funnel(self.config)
        self.assertEqual(result,self.config['tailscale_url'])
        for call in read.call_args_list+[run.call_args]:
            self.assertIn('--socket='+self.config['tailscale_socket'],call.args[0])
        self.assertEqual(run.call_args.args[0][-1],'http://127.0.0.1:8446')

    def test_wrong_identity_or_unapproved_phone_cannot_publish(self):
        wrong=json.loads(json.dumps(self.status));wrong['Self']['DNSName']='other-app.example.ts.net.'
        with patch.object(tailscale_node.subprocess,'check_output',return_value=json.dumps(wrong)), patch.object(tailscale_node.subprocess,'run') as run:
            with self.assertRaises(RuntimeError):tailscale_node.activate_funnel(self.config)
            run.assert_not_called()
        Path(self.config['phone_allowlist']).unlink()
        with patch.object(tailscale_node.subprocess,'run') as run:
            with self.assertRaises(OSError):tailscale_node.activate_funnel(self.config)
            run.assert_not_called()

    def test_default_or_other_apps_sockets_are_refused(self):
        for socket in (None,'/var/run/tailscale/tailscaled.sock','/run/user/1000/autojobapply-tailscale/tailscaled.sock'):
            with self.assertRaises(RuntimeError):tailscale_node.client(dict(self.config,tailscale_socket=socket))

    def test_unrelated_publication_cannot_be_overwritten(self):
        unrelated={'Web':{'home-glow.example.ts.net:443':{'Handlers':{'/':{'Proxy':'http://127.0.0.1:8788'}}}}}
        with patch.object(tailscale_node.subprocess,'check_output',side_effect=[json.dumps(self.status),json.dumps(unrelated)]), patch.object(tailscale_node.subprocess,'run') as run:
            with self.assertRaises(RuntimeError):tailscale_node.activate_funnel(self.config)
            run.assert_not_called()

    def test_verified_migration_retires_only_the_old_app_route(self):
        with patch.object(tailscale_node,'public_endpoint_ready',return_value=True),patch.object(tailscale_node.subprocess,'check_output',return_value=json.dumps(self.legacy)),patch.object(tailscale_node.subprocess,'run') as run:
            tailscale_node.record_and_retire_legacy(self.config)
        self.assertEqual(run.call_args.args[0],['/usr/bin/tailscale','funnel','--https=443','off'])
        marker=json.loads((self.root/'dedicated-node-live.json').read_text())
        self.assertTrue(marker['legacyRouteRetired'])

    def test_cleanup_preserves_other_apps(self):
        self.legacy['Web']['legacy-host.example.ts.net:443']['Handlers']['/']['Proxy']='http://127.0.0.1:8788'
        with patch.object(tailscale_node,'public_endpoint_ready',return_value=True),patch.object(tailscale_node.subprocess,'check_output',return_value=json.dumps(self.legacy)),patch.object(tailscale_node.subprocess,'run') as run:
            tailscale_node.record_and_retire_legacy(self.config)
            run.assert_not_called()
        self.assertFalse((self.root/'dedicated-node-live.json').exists())

    def test_dns_not_ready_preserves_the_working_old_connection(self):
        with patch.object(tailscale_node,'public_endpoint_ready',return_value=False),patch.object(tailscale_node.subprocess,'run') as run:
            tailscale_node.record_and_retire_legacy(self.config)
            run.assert_not_called()
        self.assertFalse((self.root/'dedicated-node-live.json').exists())
