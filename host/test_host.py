import io
import struct
import unittest

import onescreen_host as host


class TestOneScreenHost(unittest.TestCase):
    def test_parse_client_hello(self):
        raw = struct.pack(">4sBHHH", b"OSCR", 1, 1920, 1080, 60)
        hello = host.parse_client_hello(raw)
        self.assertEqual(hello.screen_width, 1920)
        self.assertEqual(hello.screen_height, 1080)
        self.assertEqual(hello.refresh_rate, 60)

    def test_pack_stream_config(self):
        raw = host.pack_stream_config(1920, 1080, 60)
        self.assertEqual(len(raw), 12)
        magic, ver, codec, w, h, fps = struct.unpack(">4sBBHHH", raw)
        self.assertEqual(magic, b"OSCR")
        self.assertEqual(ver, 1)
        self.assertEqual(codec, 1)
        self.assertEqual((w, h, fps), (1920, 1080, 60))

    def test_pack_video_frame_and_flags(self):
        sps = b"\x00\x00\x00\x01\x67\x42\x00\x1e"
        idr = b"\x00\x00\x00\x01\x65\x88\x84"
        pframe = b"\x00\x00\x00\x01\x41\x9a\x01"
        self.assertEqual(host.classify_nal_flags(sps), host.FLAG_CODEC_CONFIG)
        self.assertEqual(host.classify_nal_flags(idr), host.FLAG_KEYFRAME)
        self.assertEqual(host.classify_nal_flags(pframe), 0)

        pkt = host.pack_video_frame(idr, 123456, host.FLAG_KEYFRAME)
        pkt_type, flags, pts, length = struct.unpack(">BBqI", pkt[:14])
        self.assertEqual(pkt_type, host.PKT_VIDEO_FRAME)
        self.assertEqual(flags, host.FLAG_KEYFRAME)
        self.assertEqual(pts, 123456)
        self.assertEqual(length, len(idr))
        self.assertEqual(pkt[14:], idr)

    def test_iter_annexb_nals(self):
        sps = b"\x00\x00\x00\x01\x67\x64\x00\x28"
        pps = b"\x00\x00\x00\x01\x68\xee\x3c\x80"
        idr = b"\x00\x00\x00\x01\x65\x88\x84\x21\x43"
        stream = io.BytesIO(sps + pps + idr)
        nals = list(host.iter_annexb_nals(stream, chunk_size=5))
        self.assertEqual(nals, [sps, pps, idr])

    def test_unpack_input_event(self):
        raw = struct.pack(">Bff", host.INPUT_LEFT_DOWN, 0.5, 0.25)
        ev_type, x, y = host.unpack_input_event(raw)
        self.assertEqual(ev_type, host.INPUT_LEFT_DOWN)
        self.assertAlmostEqual(x, 0.5, places=4)
        self.assertAlmostEqual(y, 0.25, places=4)

    def test_loopback_handshake_roundtrip(self):
        import socket
        import threading

        srv = socket.socket(socket.AF_INET, socket.SOCK_STREAM)
        srv.bind(("127.0.0.1", 0))
        port = srv.getsockname()[1]
        srv.listen(1)
        received = {}

        def mock_android():
            conn, _ = srv.accept()
            with conn:
                conn.sendall(struct.pack(">4sBHHH", b"OSCR", 1, 1920, 1080, 60))
                cfg = host.recv_exact_sock(conn, 12)
                received["cfg"] = struct.unpack(">4sBBHHH", cfg)
                hdr = host.recv_exact_sock(conn, 14)
                pkt_type, flags, pts, length = struct.unpack(">BBqI", hdr)
                payload = host.recv_exact_sock(conn, length)
                received["frame"] = (pkt_type, flags, pts, payload)
            srv.close()

        t = threading.Thread(target=mock_android, daemon=True)
        t.start()

        with socket.create_connection(("127.0.0.1", port), timeout=2.0) as cli:
            hello = host.parse_client_hello(host.recv_exact_sock(cli, 11))
            self.assertEqual((hello.screen_width, hello.screen_height, hello.refresh_rate), (1920, 1080, 60))
            cli.sendall(host.pack_stream_config(1920, 1080, 60))
            idr = b"\x00\x00\x00\x01\x65\x88\x84"
            cli.sendall(host.pack_video_frame(idr, 42000, host.FLAG_KEYFRAME))

        t.join(timeout=2.0)
        self.assertEqual(received["cfg"], (b"OSCR", 1, 1, 1920, 1080, 60))
        self.assertEqual(received["frame"], (host.PKT_VIDEO_FRAME, host.FLAG_KEYFRAME, 42000, b"\x00\x00\x00\x01\x65\x88\x84"))


if __name__ == "__main__":
    unittest.main()
