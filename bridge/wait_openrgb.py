"""Wait for the localhost engine to finish its one hardware detection pass."""
import socket
import struct
import time


def receive(sock, size):
    data = b''
    while len(data) < size:
        chunk = sock.recv(size - len(data))
        if not chunk:
            raise OSError('OpenRGB closed the connection')
        data += chunk
    return data


def wait_ready(timeout=30):
    deadline = time.monotonic() + timeout
    while time.monotonic() < deadline:
        try:
            with socket.create_connection(('127.0.0.1', 6742), timeout=1) as sock:
                sock.sendall(struct.pack('<4sIII', b'ORGB', 0, 0, 0))
                magic, device, packet, length = struct.unpack('<4sIII', receive(sock, 16))
                if magic == b'ORGB' and packet == 0 and length == 4:
                    count, = struct.unpack('<I', receive(sock, 4))
                    if count >= 3:
                        print('OpenRGB is ready with', count, 'controllers', flush=True)
                        return
        except OSError:
            pass
        time.sleep(.25)
    raise SystemExit('OpenRGB did not expose all three controllers within 30 seconds')


if __name__ == '__main__':
    wait_ready()
