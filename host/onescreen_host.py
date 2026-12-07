#!/usr/bin/env python3
"""
OneScreen Desktop Host (Windows & macOS)
Streams a physical or virtual desktop display over USB (via ADB) to the
OneScreen Android app running on a OnePlus 3T, and receives touch-to-mouse input.
"""

from __future__ import annotations

import argparse
import ctypes
import platform
import re
import shutil
import socket
import struct
import subprocess
import sys
import threading
import time
from dataclasses import dataclass
from typing import Iterator, List, Optional, Tuple

MAGIC = b"OSCR"
VERSION = 1
CODEC_H264 = 1
DEFAULT_PORT = 27183

# Host -> Android packet types & flags
PKT_VIDEO_FRAME = 0x01
PKT_HEARTBEAT = 0x02
FLAG_CODEC_CONFIG = 0x01
FLAG_KEYFRAME = 0x02

# Android -> Host input packet types
INPUT_MOUSE_MOVE = 0x10
INPUT_LEFT_DOWN = 0x11
INPUT_LEFT_UP = 0x12
INPUT_RIGHT_CLICK = 0x13
INPUT_SCROLL = 0x14


@dataclass
class DisplayInfo:
    index: int
    name: str
    x: int
    y: int
    width: int
    height: int
    avfoundation_index: Optional[int] = None


@dataclass
class ClientHello:
    screen_width: int
    screen_height: int
    refresh_rate: int


def parse_client_hello(data: bytes) -> ClientHello:
    if len(data) != 11:
        raise ValueError(f"Expected 11-byte ClientHello, got {len(data)}")
    magic, version, w, h, hz = struct.unpack(">4sBHHH", data)
    if magic != MAGIC:
        raise ValueError(f"Invalid ClientHello magic: {magic!r}")
    if version != VERSION:
        raise ValueError(f"Unsupported protocol version: {version}")
    return ClientHello(screen_width=w, screen_height=h, refresh_rate=hz)


def pack_stream_config(width: int, height: int, fps: int, codec: int = CODEC_H264) -> bytes:
    return struct.pack(">4sBBHHH", MAGIC, VERSION, codec, width, height, fps)


def pack_video_frame(payload: bytes, pts_us: int, flags: int = 0) -> bytes:
    return struct.pack(">BBqI", PKT_VIDEO_FRAME, flags, pts_us, len(payload)) + payload


def unpack_input_event(data: bytes) -> Tuple[int, float, float]:
    if len(data) != 9:
        raise ValueError(f"Expected 9-byte InputEvent, got {len(data)}")
    return struct.unpack(">Bff", data)


def classify_nal_flags(nal_unit: bytes) -> int:
    """Inspect Annex-B NAL unit header and return OneScreen frame flags."""
    offset = 4 if nal_unit.startswith(b"\x00\x00\x00\x01") else 3
    if len(nal_unit) <= offset:
        return 0
    nal_type = nal_unit[offset] & 0x1F
    if nal_type in (7, 8):  # SPS / PPS
        return FLAG_CODEC_CONFIG
    if nal_type == 5:  # IDR Keyframe
        return FLAG_KEYFRAME
    return 0


def iter_annexb_nals(stream, chunk_size: int = 65536) -> Iterator[bytes]:
    """
    Incrementally split an Annex-B H.264 byte stream into individual NAL units,
    each prefixed with its 4-byte start code (00 00 00 01).
    """
    buf = bytearray()
    start_code = b"\x00\x00\x00\x01"

    while True:
        chunk = stream.read(chunk_size)
        if not chunk:
            break
        buf.extend(chunk)

        # Find first start code
        first = buf.find(start_code)
        if first == -1:
            if len(buf) > 3:
                del buf[:-3]
            continue
        if first > 0:
            del buf[:first]

        # Emit all complete NAL units currently buffered
        while True:
            nxt = buf.find(start_code, 4)
            if nxt == -1:
                break
            nal = bytes(buf[:nxt])
            del buf[:nxt]
            yield nal

    if len(buf) >= 5 and buf.startswith(start_code):
        yield bytes(buf)


def list_displays_windows() -> List[DisplayInfo]:
    """Enumerate all physical and virtual monitors on Windows via Win32 API."""
    user32 = ctypes.windll.user32
    try:
        # Ensure per-monitor DPI awareness so coordinates are physical pixels
        ctypes.windll.shcore.SetProcessDpiAwareness(2)
    except Exception:
        try:
            user32.SetProcessDPIAware()
        except Exception:
            pass

    class RECT(ctypes.Structure):
        _fields_ = [("left", ctypes.c_long), ("top", ctypes.c_long),
                    ("right", ctypes.c_long), ("bottom", ctypes.c_long)]

    class MONITORINFOEXW(ctypes.Structure):
        _fields_ = [
            ("cbSize", ctypes.c_ulong),
            ("rcMonitor", RECT),
            ("rcWork", RECT),
            ("dwFlags", ctypes.c_ulong),
            ("szDevice", ctypes.c_wchar * 32),
        ]

    displays: List[DisplayInfo] = []
    MONITORENUMPROC = ctypes.WINFUNCTYPE(
        ctypes.c_int, ctypes.c_void_p, ctypes.c_void_p, ctypes.POINTER(RECT), ctypes.c_double
    )

    def callback(hMonitor, hdcMonitor, lprcMonitor, dwData):
        info = MONITORINFOEXW()
        info.cbSize = ctypes.sizeof(MONITORINFOEXW)
        if user32.GetMonitorInfoW(hMonitor, ctypes.byref(info)):
            r = info.rcMonitor
            primary = " (Primary)" if (info.dwFlags & 1) else ""
            displays.append(
                DisplayInfo(
                    index=len(displays) + 1,
                    name=f"{info.szDevice}{primary}",
                    x=r.left,
                    y=r.top,
                    width=r.right - r.left,
                    height=r.bottom - r.top,
                )
            )
        return 1

    user32.EnumDisplayMonitors(0, 0, MONITORENUMPROC(callback), 0)
    return displays


def list_displays_macos(ffmpeg_bin: str) -> List[DisplayInfo]:
    """Enumerate capture screens on macOS via FFmpeg avfoundation."""
    proc = subprocess.run(
        [ffmpeg_bin, "-f", "avfoundation", "-list_devices", "true", "-i", ""],
        stdout=subprocess.PIPE,
        stderr=subprocess.PIPE,
        text=True,
    )
    displays: List[DisplayInfo] = []
    pattern = re.compile(r"\[(\d+)\]\s+(Capture screen\s+\d+)")
    for line in proc.stderr.splitlines():
        m = pattern.search(line)
        if m:
            av_idx = int(m.group(1))
            label = m.group(2)
            displays.append(
                DisplayInfo(
                    index=len(displays) + 1,
                    name=label,
                    x=0,
                    y=0,
                    width=1920,
                    height=1080,
                    avfoundation_index=av_idx,
                )
            )
    return displays


def get_displays(ffmpeg_bin: str) -> List[DisplayInfo]:
    sys_name = platform.system()
    if sys_name == "Windows":
        return list_displays_windows()
    if sys_name == "Darwin":
        return list_displays_macos(ffmpeg_bin)
    # Linux fallback (for testing / X11)
    return [DisplayInfo(index=1, name=":0.0", x=0, y=0, width=1920, height=1080)]


def setup_adb_tunnel(adb_bin: str, port: int, serial: Optional[str]) -> None:
    cmd = [adb_bin]
    if serial:
        cmd.extend(["-s", serial])
    devices_out = subprocess.check_output([adb_bin, "devices"], text=True)
    connected = [
        line.split()[0]
        for line in devices_out.splitlines()[1:]
        if "\tdevice" in line
    ]
    if not connected:
        raise RuntimeError(
            "No authorized Android device found over USB.\n"
            "Make sure USB Debugging is enabled on your OnePlus 3T and tap 'Allow' on the prompt."
        )
    if serial and serial not in connected:
        raise RuntimeError(f"Device '{serial}' not found. Connected: {', '.join(connected)}")

    target = serial or connected[0]
    print(f"[OneScreen] Found USB device: {target}")
    subprocess.check_call(
        [adb_bin, "-s", target, "forward", f"tcp:{port}", f"tcp:{port}"],
        stdout=subprocess.DEVNULL,
    )
    print(f"[OneScreen] USB ADB tunnel ready: localhost:{port} -> phone:{port}")


def build_ffmpeg_command(
    ffmpeg_bin: str,
    display: DisplayInfo,
    out_w: int,
    out_h: int,
    fps: int,
    bitrate: str,
    encoder: str,
) -> List[str]:
    sys_name = platform.system()
    cmd = [ffmpeg_bin, "-hide_banner", "-loglevel", "warning"]

    if sys_name == "Windows":
        cmd.extend([
            "-f", "gdigrab",
            "-probesize", "32M",
            "-framerate", str(fps),
            "-offset_x", str(display.x),
            "-offset_y", str(display.y),
            "-video_size", f"{display.width}x{display.height}",
            "-draw_mouse", "1",
            "-i", "desktop",
        ])
    elif sys_name == "Darwin":
        av_idx = display.avfoundation_index if display.avfoundation_index is not None else 0
        cmd.extend([
            "-f", "avfoundation",
            "-capture_cursor", "1",
            "-framerate", str(fps),
            "-i", f"{av_idx}:none",
        ])
    else:
        cmd.extend([
            "-f", "x11grab",
            "-framerate", str(fps),
            "-video_size", f"{display.width}x{display.height}",
            "-i", f":0.0+{display.x},{display.y}",
        ])

    # Scale to match OnePlus 3T aspect/resolution while preserving even dimensions for H.264
    out_w -= out_w % 2
    out_h -= out_h % 2
    cmd.extend(["-vf", f"scale={out_w}:{out_h}:flags=lanczos", "-pix_fmt", "yuv420p"])

    # Choose encoder
    chosen_enc = encoder
    if chosen_enc == "auto":
        chosen_enc = "h264_videotoolbox" if sys_name == "Darwin" else "libx264"

    cmd.extend(["-c:v", chosen_enc])
    if chosen_enc == "libx264":
        cmd.extend([
            "-profile:v", "high",
            "-level:v", "4.2",
            "-preset", "superfast",
            "-tune", "zerolatency",
            "-crf", "18",
            "-x264-params", "repeat-headers=1",
        ])
    elif chosen_enc == "h264_videotoolbox":
        cmd.extend(["-realtime", "true", "-allow_sw", "1", "-b:v", bitrate])
    elif chosen_enc == "h264_nvenc":
        cmd.extend(["-preset", "p2", "-tune", "ull", "-zerolatency", "1", "-b:v", bitrate])

    cmd.extend([
        "-g", str(fps * 2),
        "-bf", "0",
        "-maxrate", bitrate,
        "-bufsize", bitrate,
        "-flush_packets", "1",
        "-f", "h264",
        "pipe:1",
    ])
    return cmd


def input_receiver_loop(sock: socket.socket, display: DisplayInfo, enabled: bool) -> None:
    if not enabled:
        return
    try:
        from pynput.mouse import Button, Controller  # type: ignore
        mouse = Controller()
    except ImportError:
        print("[OneScreen] Tip: Install 'pynput' (pip install pynput) to enable touchscreen mouse control.")
        return

    def recv_exact(n: int) -> Optional[bytes]:
        buf = bytearray()
        while len(buf) < n:
            chunk = sock.recv(n - len(buf))
            if not chunk:
                return None
            buf.extend(chunk)
        return bytes(buf)

    while True:
        try:
            raw = recv_exact(9)
            if raw is None:
                break
            ev_type, x, y = unpack_input_event(raw)
            if ev_type == INPUT_SCROLL:
                mouse.scroll(x, -y)
                continue

            px = int(display.x + x * display.width)
            py = int(display.y + y * display.height)
            mouse.position = (px, py)

            if ev_type == INPUT_LEFT_DOWN:
                mouse.press(Button.left)
            elif ev_type == INPUT_LEFT_UP:
                mouse.release(Button.left)
            elif ev_type == INPUT_RIGHT_CLICK:
                mouse.click(Button.right, 1)
        except OSError:
            break
        except Exception as exc:
            print(f"[OneScreen] Input injection error: {exc}")


def recv_exact_sock(sock: socket.socket, n: int) -> bytes:
    buf = bytearray()
    while len(buf) < n:
        chunk = sock.recv(n - len(buf))
        if not chunk:
            raise ConnectionError("Connection closed by Android app")
        buf.extend(chunk)
    return bytes(buf)


def run_stream_session(args: argparse.Namespace, display: DisplayInfo, ffmpeg_bin: str) -> None:
    sock = socket.create_connection(("127.0.0.1", args.port), timeout=5.0)
    sock.settimeout(None)
    sock.setsockopt(socket.IPPROTO_TCP, socket.TCP_NODELAY, 1)

    try:
        hello = parse_client_hello(recv_exact_sock(sock, 11))
        print(
            f"[OneScreen] Connected to OnePlus 3T / Android "
            f"({hello.screen_width}x{hello.screen_height} @ {hello.refresh_rate} Hz)"
        )

        if args.resolution:
            out_w, out_h = (int(v) for v in args.resolution.lower().split("x"))
        else:
            out_w = max(hello.screen_width, hello.screen_height)
            out_h = min(hello.screen_width, hello.screen_height)

        sock.sendall(pack_stream_config(out_w, out_h, args.fps))

        input_thread = threading.Thread(
            target=input_receiver_loop,
            args=(sock, display, not args.no_input),
            daemon=True,
        )
        input_thread.start()

        ff_cmd = build_ffmpeg_command(
            ffmpeg_bin=ffmpeg_bin,
            display=display,
            out_w=out_w,
            out_h=out_h,
            fps=args.fps,
            bitrate=args.bitrate,
            encoder=args.encoder,
        )
        print(f"[OneScreen] Streaming display #{display.index} ({display.name}) -> {out_w}x{out_h} @ {args.fps} FPS ({args.bitrate})")

        proc = subprocess.Popen(ff_cmd, stdout=subprocess.PIPE, stderr=sys.stderr)
        assert proc.stdout is not None
        start_time = time.monotonic()

        try:
            config_buf = bytearray()
            for nal in iter_annexb_nals(proc.stdout):
                pts_us = int((time.monotonic() - start_time) * 1_000_000)
                flags = classify_nal_flags(nal)
                if flags == FLAG_CODEC_CONFIG:
                    config_buf.extend(nal)
                    continue
                if config_buf:
                    sock.sendall(pack_video_frame(bytes(config_buf), pts_us, FLAG_CODEC_CONFIG))
                    config_buf.clear()
                sock.sendall(pack_video_frame(nal, pts_us, flags))
        finally:
            proc.terminate()
            try:
                proc.wait(timeout=3)
            except subprocess.TimeoutExpired:
                proc.kill()
    finally:
        sock.close()


def main() -> int:
    parser = argparse.ArgumentParser(
        description="OneScreen USB Second-Display Host for Windows & macOS"
    )
    parser.add_argument("--list-displays", action="store_true", help="List available displays and exit")
    parser.add_argument("--display", type=int, default=1, help="Display index to stream (default: 1; use 2 for extended/virtual display)")
    parser.add_argument("--resolution", type=str, default=None, help="Output resolution WxH (default: auto-match OnePlus 3T 1920x1080)")
    parser.add_argument("--fps", type=int, default=60, help="Target frame rate (default: 60)")
    parser.add_argument("--bitrate", type=str, default="20M", help="Max H.264 bitrate (default: 20M)")
    parser.add_argument("--encoder", type=str, default="auto", help="FFmpeg H.264 encoder: auto, libx264, h264_videotoolbox, h264_nvenc, h264_qsv")
    parser.add_argument("--port", type=int, default=DEFAULT_PORT, help=f"USB tunnel TCP port (default: {DEFAULT_PORT})")
    parser.add_argument("--serial", type=str, default=None, help="Specific ADB device serial")
    parser.add_argument("--adb", type=str, default="adb", help="Path to adb executable")
    parser.add_argument("--ffmpeg", type=str, default="ffmpeg", help="Path to ffmpeg executable")
    parser.add_argument("--no-input", action="store_true", help="Disable touch-to-mouse input forwarding")
    args = parser.parse_args()

    ffmpeg_bin = shutil.which(args.ffmpeg) or args.ffmpeg
    adb_bin = shutil.which(args.adb) or args.adb

    displays = get_displays(ffmpeg_bin)
    if args.list_displays:
        if not displays:
            print("No displays detected.")
            return 1
        print("Available displays:")
        for d in displays:
            print(f"  [{d.index}] {d.name} — {d.width}x{d.height} at ({d.x}, {d.y})")
        return 0

    if not displays:
        print("[OneScreen] Error: No displays detected.", file=sys.stderr)
        return 1

    if args.display < 1 or args.display > len(displays):
        print(f"[OneScreen] Invalid --display {args.display}. Available: 1..{len(displays)}", file=sys.stderr)
        return 1

    target_display = displays[args.display - 1]
    print("[OneScreen] Press Ctrl+C to stop.")

    while True:
        try:
            setup_adb_tunnel(adb_bin, args.port, args.serial)
            run_stream_session(args, target_display, ffmpeg_bin)
        except KeyboardInterrupt:
            print("\n[OneScreen] Stopped.")
            return 0
        except Exception as exc:
            print(f"[OneScreen] Waiting to reconnect ({exc})...")
            time.sleep(2.0)


if __name__ == "__main__":
    raise SystemExit(main())
