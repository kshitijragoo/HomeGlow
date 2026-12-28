"""Home Glow: TLS + bearer token, bound to one home LAN address only."""
import argparse
import hmac
import ipaddress
import json
import logging
import re
import socket
import ssl
import subprocess
import threading
import time
from collections import defaultdict, deque
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
from pathlib import Path
from updates import UpdateCatalog, byte_range
from engine_snapshot import save_snapshot
from phone_auth import PhoneAllowlist, PhoneAuthError
from tailscale_node import activate_funnel, migration_after_phone_request

PRESETS = {'sleep': ('FF3500', 9.4), 'amber': ('FF9A40', 35),
           'blue': ('407BFF', 35), 'mint': ('70FFD0', 30)}


def validate(body):
    if not isinstance(body, dict) or set(body) - {'color', 'brightness', 'preset'}:
        raise ValueError('Use a colour and brightness, or a preset.')
    if 'preset' in body:
        if len(body) != 1 or body['preset'] not in PRESETS and body['preset'] not in ('off', 'original'):
            raise ValueError('Unknown preset.')
        if body['preset'] == 'original':
            return None, None, 'original', None
        if body['preset'] == 'off':
            return '000000', 0, 'off', '000000'
        color, brightness = PRESETS[body['preset']]
        name = body['preset']
    else:
        color, brightness, name = body.get('color'), body.get('brightness'), 'custom'
    if not isinstance(color, str) or not re.fullmatch(r'[0-9A-Fa-f]{6}', color):
        raise ValueError('Colour must contain six hexadecimal digits.')
    if type(brightness) not in (int, float) or not 0 <= brightness <= 100:
        raise ValueError('Brightness must be between 0 and 100.')
    scaled = ''.join(f'{int(int(color[i:i+2],16)*brightness/100+0.5):02X}' for i in (0,2,4))
    return color.upper(), brightness, name, scaled


class Lighting:
    def __init__(self, config):
        self.config = config
        self.lock = threading.Lock()
        self.state = {'known': False, 'message': 'No command sent since service started.'}

    def snapshot(self):
        with self.lock:
            return dict(self.state)

    def apply(self, body):
        color, brightness, name, scaled = validate(body)
        if not self.lock.acquire(blocking=False):
            raise BlockingIOError('A lighting change is in progress. Try again shortly.')
        try:
            profile = Path(self.config['openrgb_config']) / 'profiles/phone-current.json'
            profile.unlink(missing_ok=True)
            # --nodetect uses the existing localhost engine without scanning hardware.
            # Do not also use --client (duplicates the automatic connection), or
            # --noautoconnect (disables that connection and exposes no controllers).
            prefix = [self.config['openrgb'], '--nodetect', '--config', self.config['openrgb_config']]
            expected_mode = 'Rainbow' if name == 'original' else 'Static'
            cmd = prefix + ['--device', 'ASUS PRIME B550M-A', '--zone', '1', '--size', '1',
                            '--mode', expected_mode]
            if scaled is not None:
                cmd += ['--color', scaled]
            cmd += ['--device', 'ENE DRAM', '--mode', expected_mode]
            if scaled is not None:
                cmd += ['--color', scaled]
            self.state = {'known': False, 'message': 'Checking the last command.'}
            try:
                subprocess.run(cmd, check=True, capture_output=True, timeout=8)
                # A separate connection reads the engine state after the write;
                # never verify only the writing client's optimistic local cache.
                save_snapshot()
                data = json.loads(profile.read_text())['controllers']
                ram = [c for c in data if c['name'] == 'ENE DRAM']
                boards = [c for c in data if c['name'] == 'ASUS PRIME B550M-A']
                rgb = (int(scaled[0:2],16) | int(scaled[2:4],16)<<8 | int(scaled[4:6],16)<<16) if scaled is not None else None
                if len(ram) != 2 or len(boards) != 1:
                    raise ValueError('Missing lighting controller')
                for c in ram + boards:
                    mode = c['modes'][c['active_mode']]
                    if mode['name'] != expected_mode:
                        raise ValueError('Controller did not report requested mode')
                    if rgb is not None:
                        values = mode.get('colors', c['colors'])
                        if not values or any(v != rgb for v in values):
                            raise ValueError('Controller did not report requested colour')
                if boards[0]['zones'][1]['leds_count'] != 1:
                    raise ValueError('Fan header size did not match')
            except (subprocess.SubprocessError, OSError, ValueError, KeyError, IndexError) as exc:
                self.state = {'known': False, 'message': 'Hardware change could not be verified.'}
                logging.warning('OpenRGB command failed: %s', type(exc).__name__)
                if isinstance(exc, subprocess.CalledProcessError):
                    logging.warning('OpenRGB exit %s: %s', exc.returncode, (exc.stdout + exc.stderr).decode(errors='replace')[-4000:])
                raise RuntimeError('Could not verify all controllers. Check device permissions and service logs.') from exc
            self.state = {'known': True, 'color': color, 'brightness': brightness, 'preset': name,
                          'output': scaled, 'animated': name == 'original',
                          'message': 'Rainbow mode checked on all three controllers.' if name == 'original' else 'Command checked against all three controllers.',
                          'updated': int(time.time())}
            return dict(self.state)
        finally:
            self.lock.release()


class Server(ThreadingHTTPServer):
    daemon_threads = True
    def __init__(self, config, lighting):
        self.config, self.lighting = config, lighting
        self.phones = None
        self.updates = UpdateCatalog(Path(config['cert']).parent / 'updates')
        self.network = ipaddress.ip_network(config['subnet'])
        self.attempts = defaultdict(deque)
        self.rate_lock = threading.Lock()
        self.slots = threading.BoundedSemaphore(12)
        context = None
        if config.get('tls', True):
            context = ssl.SSLContext(ssl.PROTOCOL_TLS_SERVER)
            context.minimum_version = ssl.TLSVersion.TLSv1_2
            context.load_cert_chain(config['cert'], config['key'])
        elif not ipaddress.ip_address(config['host']).is_loopback:
            raise ValueError('Unencrypted proxy transport is only allowed on loopback')
        self.context = context
        super().__init__((config['host'], config['port']), Handler)
        try:
            self.phones = PhoneAllowlist(config['phone_allowlist']) if config.get('phone_allowlist') else None
        except Exception:
            self.server_close()
            raise

    def server_close(self):
        super().server_close()
        if self.phones is not None:
            with self.phones.lock:self.phones.db.close()

    def verify_request(self, request, address):
        return ipaddress.ip_address(address[0]) in self.network

    def process_request(self, request, address):
        if not self.slots.acquire(False):
            request.close()
            return
        try:
            super().process_request(request, address)
        except BaseException:
            self.slots.release()
            raise

    def process_request_thread(self, request, address):
        try:
            request.settimeout(8)
            if self.context is not None:
                request = self.context.wrap_socket(request, server_side=True)
            super().process_request_thread(request, address)
        except (ssl.SSLError, OSError):
            request.close()
        finally:
            self.slots.release()


class Handler(BaseHTTPRequestHandler):
    server_version = 'HomeGlow'
    def log_message(self, fmt, *args):
        # Deliberately omit paths and headers so credentials cannot enter logs.
        logging.info('Request from %s', self.client_address[0])

    def reply(self, status, body):
        data = json.dumps(body).encode()
        self.send_response(status)
        self.send_header('Content-Type', 'application/json')
        self.send_header('Content-Length', str(len(data)))
        self.send_header('Cache-Control', 'no-store')
        endpoint='legacy'
        if self.server.config.get('dedicated_node_listener'):
            marker=Path(self.server.config['phone_allowlist']).parent/'dedicated-node-live.json'
            endpoint='dedicated' if marker.exists() else 'dedicated-pending'
        self.send_header('X-Home-Glow-Endpoint',endpoint)
        self.end_headers()
        self.wfile.write(data)

    def rate_limit(self, bucket=None):
        now = time.monotonic()
        with self.server.rate_lock:
            q = self.server.attempts[bucket or self.client_address[0]]
            while q and q[0] < now - 60:
                q.popleft()
            if len(q) >= 40:
                self.reply(429, {'error': 'Too many requests. Wait one minute.'})
                return False
            q.append(now)
        return True

    def authorized(self, body=None):
        expected = 'Bearer ' + self.server.config['token']
        if not hmac.compare_digest(self.headers.get('Authorization', '').encode(), expected.encode()):
            self.reply(401, {'error': 'Pairing token required.'})
            return False
        return self.phone_authorized(body) if body is not None else True

    def phone_authorized(self, body):
        phones = self.server.phones
        if phones is None:
            return self.rate_limit()
        # Temporary upgrade path exists only on home Wi-Fi, only during the
        # owner's initial approval window, and never through the public proxy.
        address = ipaddress.ip_address(self.client_address[0])
        if (self.server.config.get('legacy_lan_pairing',False) and self.server.context is not None
                and not address.is_loopback and address in self.server.network
                and not phones.path.exists()):
            try:
                ticket=json.loads(phones.ticket.read_text())
                if ticket.get('expires',0)>time.time() and not ticket.get('replace',False):
                    return self.rate_limit()
            except (OSError,ValueError):pass
        try:
            phones.verify(self.command,self.path,body,self.headers)
            if not self.rate_limit():return False
            migration_after_phone_request(self.server.config)
            return True
        except PhoneAuthError as exc:
            self.reply(403,{'error':str(exc)})
            return False

    def do_GET(self):
        if not self.authorized(b''):
            return
        if self.path == '/HomeGlow.apk':
            self.send_installer()
            return
        if self.path == '/v1/state':
            self.reply(200, self.server.lighting.snapshot())
        elif self.path == '/v1/app/version':
            self.reply(200, self.server.updates.manifest())
        elif self.path.startswith('/v1/app/apk/'):
            self.send_apk(self.path[len('/v1/app/apk/'):])
        else:
            self.reply(404, {'error': 'Unknown endpoint.'})

    def send_installer(self):
        # Public installation asset only; pairing credentials and all API calls
        # remain protected. This path cannot select other filesystem content.
        apk = Path(__file__).resolve().parents[1] / 'dist/HomeGlow.apk'
        if not apk.is_file():
            self.reply(404, {'error': 'Installer unavailable.'})
            return
        data = apk.read_bytes()
        self.send_response(200)
        self.send_header('Content-Type', 'application/vnd.android.package-archive')
        self.send_header('Content-Disposition', 'attachment; filename="HomeGlow.apk"')
        self.send_header('Content-Length', str(len(data)))
        self.send_header('Cache-Control', 'no-store')
        self.end_headers()
        self.wfile.write(data)

    def send_apk(self, digest):
        path = self.server.updates.artifact(digest)
        if path is None:
            self.reply(404, {'error': 'Update not found.'})
            return
        with path.open('rb') as file:
            size = path.stat().st_size
            try:
                start, end, partial = byte_range(self.headers.get('Range'), size)
            except ValueError:
                self.send_response(416)
                self.send_header('Content-Range', f'bytes */{size}')
                self.send_header('Content-Length', '0')
                self.end_headers()
                return
            self.send_response(206 if partial else 200)
            self.send_header('Content-Type', 'application/vnd.android.package-archive')
            self.send_header('Content-Length', str(end - start + 1))
            self.send_header('Accept-Ranges', 'bytes')
            self.send_header('ETag', '"' + digest + '"')
            self.send_header('Cache-Control', 'no-store')
            if partial:
                self.send_header('Content-Range', f'bytes {start}-{end}/{size}')
            self.end_headers()
            file.seek(start)
            remaining = end - start + 1
            while remaining:
                chunk = file.read(min(65536, remaining))
                if not chunk:
                    break
                self.wfile.write(chunk)
                remaining -= len(chunk)

    def do_POST(self):
        if not self.authorized():
            return
        if self.path not in ('/v1/light','/v1/phone/enroll'):
            self.reply(404, {'error': 'Unknown endpoint.'})
            return
        try:
            if self.headers.get_content_type() != 'application/json' or self.headers.get('Transfer-Encoding'):
                raise ValueError('Send JSON with Content-Length.')
            length = int(self.headers.get('Content-Length', '0'))
            if not 0 < length <= 1024:
                raise ValueError('Invalid body size.')
            raw = self.rfile.read(length)
            body = json.loads(raw)
            if self.path == '/v1/phone/enroll':
                if not self.rate_limit('enrollment:'+self.client_address[0]):return
                if self.server.phones is None:
                    raise ValueError('Phone authorization is not configured')
                if not self.server.phones.path.exists():
                    address=ipaddress.ip_address(self.client_address[0])
                    if self.server.context is None or address.is_loopback or address not in self.server.network:
                        self.reply(403,{'error':'Initial phone approval must be made on home Wi-Fi.'})
                        return
                # Initial approval is made locally on home Wi-Fi. It can also
                # use an already reachable endpoint during an explicit replacement.
                result=self.server.phones.enroll(raw,self.headers,self.command,self.path)
                result['publicReady']=False
                if self.server.config.get('activate_funnel_after_phone_approval',False):
                    try:
                        activate_funnel(self.server.config)
                        result['publicReady']=True
                    except (OSError,ValueError,KeyError,RuntimeError,subprocess.SubprocessError):
                        logging.error('Approved phone, but Funnel could not be enabled; owner must enable it locally.')
                self.reply(200,result)
                return
            if not self.phone_authorized(raw):
                return
            self.reply(200, self.server.lighting.apply(body))
        except PhoneAuthError as exc:
            self.reply(403,{'error':str(exc)})
        except (ValueError, TypeError):
            self.reply(400, {'error': 'Invalid colour, brightness, or preset.'})
        except BlockingIOError as exc:
            self.reply(409, {'error': str(exc)})
        except RuntimeError as exc:
            self.reply(503, {'error': str(exc)})


def main():
    parser = argparse.ArgumentParser()
    parser.add_argument('--config', required=True)
    args = parser.parse_args()
    config = json.loads(Path(args.config).read_text())
    host = ipaddress.ip_address(config['host'])
    network = ipaddress.ip_network(config['subnet'])
    if not host.is_private or host.is_unspecified or host not in network or network.prefixlen < 24:
        raise ValueError('Bind to a specific home LAN address in a /24 or smaller subnet.')
    if len(config['token']) < 40:
        raise ValueError('Token is too short.')
    logging.basicConfig(level=logging.INFO, format='%(asctime)s %(message)s')
    lighting = Lighting(config)
    if config.get('loopback_port'):
        # Start independently of DHCP. Existing LAN clients remain supported by
        # a separate optional listener whose bind failures cannot stop Tailscale.
        local = dict(config, host='127.0.0.1', subnet='127.0.0.0/8',
                     port=config['loopback_port'], tls=False)
        proxy = Server(local, lighting)
        if config.get('dedicated_loopback_port'):
            dedicated=dict(local,port=config['dedicated_loopback_port'],dedicated_node_listener=True)
            dedicated_server=Server(dedicated,lighting)
            threading.Thread(target=dedicated_server.serve_forever,daemon=True).start()
        def legacy_lan():
            while True:
                try:
                    with Server(config, lighting) as server:
                        logging.info('LAN compatibility listener on %s:%s', host, config['port'])
                        server.serve_forever()
                except OSError:
                    logging.info('LAN compatibility address unavailable; stable proxy remains active')
                    time.sleep(10)
        threading.Thread(target=legacy_lan, daemon=True).start()
        logging.info('Stable Tailscale proxy listening on 127.0.0.1:%s', config['loopback_port'])
        proxy.serve_forever()
    else:
        logging.info('Listening on home LAN %s:%s', host, config['port'])
        Server(config, lighting).serve_forever()


if __name__ == '__main__':
    main()
