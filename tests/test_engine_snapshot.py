import io
from pathlib import Path
import struct
import sys
import unittest
from unittest.mock import patch

sys.path.insert(0,str(Path(__file__).resolve().parents[1]/'bridge'))
from engine_snapshot import save_snapshot


def packet(number, payload):
    return struct.pack('<4sIII',b'ORGB',0,number,len(payload))+payload


class SocketFixture:
    def __init__(self, data):self.input=io.BytesIO(data);self.sent=[]
    def __enter__(self):return self
    def __exit__(self,*args):pass
    def recv(self,n):return self.input.read(min(n,3))
    def sendall(self,data):self.sent.append(data)


class SnapshotProtocolTests(unittest.TestCase):
    def response(self,status):
        return (packet(40,struct.pack('<I',6)) + packet(10,struct.pack('<II',40,0))
                + packet(53,struct.pack('<I',1<<16)) + packet(10,struct.pack('<II',52,0))
                + packet(10,struct.pack('<II',151,status)))

    def test_waits_for_engine_to_acknowledge_the_saved_profile(self):
        fixture=SocketFixture(self.response(0))
        with patch('engine_snapshot.socket.create_connection',return_value=fixture):save_snapshot()
        self.assertEqual(fixture.input.read(),b'')
        self.assertTrue(fixture.sent[-1].endswith(b'phone-current\0'))

    def test_rejected_or_truncated_snapshots_fail(self):
        for data in (self.response(3),self.response(0)[:-2]):
            with self.subTest(data=data), patch('engine_snapshot.socket.create_connection',return_value=SocketFixture(data)):
                with self.assertRaises(OSError):save_snapshot()
