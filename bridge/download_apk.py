"""LAN installer download. Shares only the signed APK, never pairing credentials."""
import ipaddress
import json
from http.server import HTTPServer, BaseHTTPRequestHandler
from pathlib import Path

APK = Path(__file__).resolve().parents[1] / 'dist/HomeGlow.apk'
CONFIG = json.loads((APK.parents[1]/'.runtime/server.json').read_text())
NETWORK = ipaddress.ip_network(CONFIG['subnet'])


class DownloadServer(HTTPServer):
    def verify_request(self, request, address):
        request.settimeout(8)
        return ipaddress.ip_address(address[0]) in NETWORK


class Download(BaseHTTPRequestHandler):
    def do_GET(self):
        if self.path != '/HomeGlow.apk' or not APK.is_file():
            self.send_error(404)
            return
        data = APK.read_bytes()
        self.send_response(200)
        self.send_header('Content-Type', 'application/vnd.android.package-archive')
        self.send_header('Content-Disposition', 'attachment; filename="HomeGlow.apk"')
        self.send_header('Content-Length', str(len(data)))
        self.send_header('Cache-Control', 'no-store')
        self.end_headers()
        self.wfile.write(data)


if __name__ == '__main__':
    DownloadServer((CONFIG['host'], 8086), Download).serve_forever()
