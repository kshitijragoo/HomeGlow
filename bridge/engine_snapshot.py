"""Ask the localhost OpenRGB engine to save its own controller state."""
import socket
import struct
import time
from wait_openrgb import receive


def save_snapshot():
    with socket.create_connection(('127.0.0.1', 6742), timeout=2) as sock:
        def send(packet, data):
            sock.sendall(struct.pack('<4sIII', b'ORGB', 0, packet, len(data)) + data)

        def next_packet():
            magic, device, packet, size = struct.unpack('<4sIII', receive(sock, 16))
            if magic != b'ORGB' or size > 1024 * 1024:
                raise OSError('Invalid OpenRGB response')
            return packet, receive(sock, size)

        def wait_for(packet_id, acknowledged=False):
            deadline = time.monotonic() + 3
            while time.monotonic() < deadline:
                packet, data = next_packet()
                if acknowledged and packet == 10 and len(data) == 8:
                    original, status = struct.unpack('<II', data)
                    if original == packet_id:
                        if status:
                            raise OSError('OpenRGB rejected snapshot request: ' + str(status))
                        return data
                elif not acknowledged and packet == packet_id:
                    return data
            raise OSError('OpenRGB snapshot request timed out')

        send(40, struct.pack('<I', 6))
        version = wait_for(40)
        if len(version) != 4 or struct.unpack('<I', version)[0] < 6:
            raise OSError('OpenRGB SDK version 6 is required')
        # Request local-only ProfileManager access; the engine verifies loopback.
        send(52, struct.pack('<I', (1 << 16) | (1 << 2)))
        wait_for(52, acknowledged=True)
        send(151, b'phone-current\0')
        wait_for(151, acknowledged=True)
