"""Create disposable TLS/API fixtures for tests; never reads a real deployment."""
import json
import secrets
import subprocess
from pathlib import Path
root=Path(__file__).resolve().parents[1];r=root/'.runtime';r.mkdir(mode=0o700,exist_ok=True)
if (r/'server.json').exists():raise SystemExit('Refusing to overwrite existing deployment; use a clean checkout for fixtures')
subprocess.run(['openssl','req','-x509','-newkey','rsa:2048','-nodes','-days','1','-keyout',str(r/'server.key'),'-out',str(r/'server.crt'),'-subj','/CN=Home Glow test','-addext','subjectAltName=IP:192.168.1.100'],check=True,capture_output=True)
(r/'server.json').write_text(json.dumps({'host':'192.168.1.100','subnet':'192.168.1.0/24','port':8443,'cert':str(r/'server.crt'),'key':str(r/'server.key'),'token':secrets.token_urlsafe(32)}))
(r/'BuildConfig.java').write_text('package home.glow; final class BuildConfig {static final String HOME_GLOW_HOST="home-glow.example.ts.net", LEGACY_HOME_GLOW_HOST="legacy-host.example.ts.net", HOME_GLOW_LAN_HOST="192.168.1.100";}')
