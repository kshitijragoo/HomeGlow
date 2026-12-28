"""Generate a private deployment configuration; never commit its outputs."""
import argparse
import ipaddress
import json
import os
from pathlib import Path
import secrets
import shutil
import subprocess
from urllib.parse import urlparse
from xml.sax.saxutils import escape

ROOT=Path(__file__).resolve().parents[1]
p=argparse.ArgumentParser()
p.add_argument('--host',help='PC home-LAN IPv4 address, required on first setup')
p.add_argument('--subnet',help='Home subnet, /24 or smaller')
p.add_argument('--source-config',type=Path,help='Existing tested OpenRGB configuration directory')
p.add_argument('--endpoint',help='Dedicated Tailscale HTTPS URL, required on first setup')
p.add_argument('--legacy-endpoint',help='Optional previous endpoint during a migration')
a=p.parse_args();os.umask(0o077);runtime=ROOT/'.runtime';runtime.mkdir(mode=0o700,exist_ok=True)
path=runtime/'server.json'
if path.exists():
 c=json.loads(path.read_text())
else:
 if not a.host or not a.endpoint or not a.source_config:p.error('First setup requires --host, --endpoint and --source-config')
 host=ipaddress.ip_address(a.host);subnet=ipaddress.ip_network(a.subnet or str(host)+'/24',strict=False)
 if not host.is_private or host.is_unspecified or host not in subnet or subnet.prefixlen<24:p.error('Use a specific private LAN address and /24 or smaller subnet')
 endpoint=urlparse(a.endpoint)
 if endpoint.scheme!='https' or not endpoint.hostname or not endpoint.hostname.endswith('.ts.net') or endpoint.port not in (None,443) or endpoint.username or endpoint.path not in ('','/'):p.error('Use the dedicated node HTTPS hostname')
 subprocess.run(['openssl','req','-x509','-newkey','rsa:3072','-sha256','-nodes','-days','3650','-keyout',str(runtime/'server.key'),'-out',str(runtime/'server.crt'),'-subj','/CN=Home Glow','-addext',f'subjectAltName=IP:{host}','-addext','basicConstraints=critical,CA:TRUE'],check=True,capture_output=True)
 shutil.copytree(a.source_config,runtime/'openrgb',ignore=shutil.ignore_patterns('logs','restore.sh'))
 c={'host':str(host),'port':8443,'subnet':str(subnet),'loopback_port':8445,'dedicated_loopback_port':8446,'tailscale_url':'https://'+endpoint.hostname,
    'legacy_tailscale_url':a.legacy_endpoint or '', 'tailscale_socket':f'/run/user/{os.getuid()}/home-glow-tailscale/tailscaled.sock',
    'phone_allowlist':str(runtime/'approved-phone.json'),'legacy_lan_pairing':True,'activate_funnel_after_phone_approval':True,
    'token':secrets.token_urlsafe(32),'cert':str(runtime/'server.crt'),'key':str(runtime/'server.key'),
    'openrgb':shutil.which('openrgb') or 'openrgb','openrgb_config':str(runtime/'openrgb')}
 path.write_text(json.dumps(c,indent=2))
host=urlparse(c['tailscale_url']).hostname;legacy=urlparse(c.get('legacy_tailscale_url') or c['tailscale_url']).hostname
(runtime/'client.properties').write_text(f'host={host}\nlegacyHost={legacy}\nlanHost={c["host"]}\n')
raw=ROOT/'android/app/src/main/res/raw';raw.mkdir(parents=True,exist_ok=True);shutil.copyfile(c['cert'],raw/'home_glow.crt')
domains=''.join('<domain includeSubdomains="false">'+escape(h)+'</domain>' for h in sorted({host,legacy}))
(ROOT/'android/app/src/main/res/xml/network_security_config.xml').write_text('<network-security-config><base-config cleartextTrafficPermitted="false"><trust-anchors><certificates src="@raw/home_glow"/></trust-anchors></base-config><domain-config cleartextTrafficPermitted="false">'+domains+'<trust-anchors><certificates src="system"/></trust-anchors></domain-config></network-security-config>')
(runtime/'pairing.txt').write_text('Server: '+c['tailscale_url']+'\nToken: '+c['token']+'\nKeep this file private.\n')
if not (runtime/'release.jks').exists():
 password=secrets.token_urlsafe(32);env=dict(os.environ,HOME_GLOW_KEY_PASSWORD=password)
 subprocess.run(['keytool','-genkeypair','-keystore',str(runtime/'release.jks'),'-alias','home-glow','-keyalg','RSA','-keysize','3072','-validity','10000','-storepass:env','HOME_GLOW_KEY_PASSWORD','-keypass:env','HOME_GLOW_KEY_PASSWORD','-dname','CN=Home Glow'],check=True,capture_output=True,env=env)
 (runtime/'signing.properties').write_text('storePassword='+password+'\nkeyPassword='+password+'\n')
print('Private deployment files generated in .runtime; Android endpoints and certificate configured.')
