"""Only Home Glow's dedicated node may publish its new endpoint."""
import json
import logging
from pathlib import Path
import subprocess
import threading
import time
import urllib.request
from urllib.parse import urlparse
from phone_auth import PhoneAllowlist

_migration_lock = threading.Lock()
_last_public_probe = float('-inf')


def public_endpoint_ready(config):
    """Use public DNS, never the host's private MagicDNS shortcut."""
    host=urlparse(config['tailscale_url']).hostname
    addresses=set()
    for resolver in ('https://dns.google/resolve','https://cloudflare-dns.com/dns-query'):
        request=urllib.request.Request(resolver+'?name='+host+'&type=A',headers={'Accept':'application/dns-json'})
        with urllib.request.urlopen(request,timeout=6) as response:data=json.load(response)
        found={entry['data'] for entry in data.get('Answer',[]) if entry['type']==1}
        if not found:return False
        addresses.update(found)
    for address in addresses:
        args=['/usr/bin/curl','--silent','--show-error','--noproxy','*','--resolve',host+':443:'+address,
              '--connect-timeout','6','--max-time','10','--output','/dev/null','--write-out','%{http_code}']
        reply=subprocess.run(args+['https://'+host+'/v1/state'],capture_output=True,text=True,timeout=12)
        if reply.returncode or reply.stdout!='401':return False
        reply=subprocess.run(args+['--header','@-','https://'+host+'/v1/state'],
                             input='Authorization: Bearer '+config['token']+'\n',capture_output=True,text=True,timeout=12)
        if reply.returncode or reply.stdout!='403':return False
    return bool(addresses)


def client(config):
    socket = config.get('tailscale_socket')
    if not socket or not str(socket).endswith('/home-glow-tailscale/tailscaled.sock'):
        raise RuntimeError('Home Glow dedicated Tailscale socket is not configured')
    return ['/usr/bin/tailscale', '--socket=' + str(socket)]


def activate_funnel(config):
    approved = json.loads(Path(config['phone_allowlist']).read_text())
    _, fingerprint = PhoneAllowlist.key(approved['publicKey'])
    if approved['deviceId'] != fingerprint:
        raise RuntimeError('Approved phone identity is inconsistent')
    cli = client(config)
    status = json.loads(subprocess.check_output(cli + ['status', '--json'], timeout=10))
    host = status.get('Self', {}).get('DNSName', '').rstrip('.')
    if status.get('BackendState') != 'Running' or 'https://' + host != config['tailscale_url']:
        raise RuntimeError('Dedicated node is not authenticated with the expected hostname')
    caps = status['Self'].get('CapMap', status['Self'].get('Capabilities', []))
    if 'funnel' not in caps:
        raise RuntimeError('Dedicated node is not permitted to use Funnel')
    target = 'http://127.0.0.1:' + str(config['dedicated_loopback_port'])
    serving = json.loads(subprocess.check_output(cli + ['serve', 'status', '--json'], timeout=10))
    for domain, web in serving.get('Web', {}).items():
        if domain != host + ':443' or set(web.get('Handlers', {})) != {'/'} or web['Handlers']['/'].get('Proxy') != target:
            raise RuntimeError('Refusing to replace an unrelated dedicated-node route')
    subprocess.run(cli + ['funnel', '--bg', '--https=443', '--yes', target],
                   check=True, capture_output=True, timeout=20)
    return 'https://' + host


def record_and_retire_legacy(config):
    """Runs only after a valid approved-phone signature on the new listener."""
    global _last_public_probe
    marker = Path(config['phone_allowlist']).parent / 'dedicated-node-live.json'
    if marker.exists() or not _migration_lock.acquire(blocking=False):
        return
    try:
        if marker.exists():return
        if time.monotonic()-_last_public_probe<20:return
        _last_public_probe=time.monotonic()
        if not public_endpoint_ready(config):return
        old = urlparse(config['legacy_tailscale_url']).hostname
        status = json.loads(subprocess.check_output(['/usr/bin/tailscale','serve','status','--json'], timeout=10))
        web = status.get('Web',{})
        mapping = web.get(old + ':443')
        if mapping is not None:
            if set(mapping.get('Handlers',{})) != {'/'} or mapping['Handlers']['/'].get('Proxy') != 'http://127.0.0.1:' + str(config['loopback_port']):
                raise RuntimeError('Legacy host route changed; refusing to alter it')
            command = 'funnel' if status.get('AllowFunnel',{}).get(old+':443') else 'serve'
            subprocess.run(['/usr/bin/tailscale',command,'--https=443','off'],check=True,capture_output=True,timeout=15)
        data = {'verifiedAt':int(time.time()),'url':config['tailscale_url'],'legacyRouteRetired':True}
        temp = marker.with_suffix('.tmp');temp.write_text(json.dumps(data,indent=2));temp.chmod(0o600);temp.replace(marker)
        logging.info('Approved phone verified on dedicated endpoint; old host publication retired.')
    except (OSError,ValueError,KeyError,RuntimeError,subprocess.SubprocessError) as exc:
        logging.warning('Dedicated endpoint works, but legacy publication cleanup needs retry: %s',type(exc).__name__)
    finally:_migration_lock.release()


def migration_after_phone_request(config):
    if config.get('dedicated_node_listener') and config.get('legacy_tailscale_url'):
        marker = Path(config['phone_allowlist']).parent/'dedicated-node-live.json'
        if not marker.exists():
            threading.Thread(target=record_and_retire_legacy,args=(config,),daemon=True).start()
