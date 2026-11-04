#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""本地 mock 服务器：模拟 C1Pro Key APK 的 HTTP 接口，用于在没有设备时验证 agent.py。
用法: python mock_device.py [port]
"""
import json
import re
import struct
import sys
import threading
import time
import urllib.parse
import zlib
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer


def qs(q):
    """正确解析 query（urllib 把空格编码成 +，必须 unquote_plus）。"""
    return {k: v[0] for k, v in urllib.parse.parse_qs(q, keep_blank_values=True).items()}

STATE = {"adb": False, "a11y": False, "files": {}}

CAPS = {
    "level": "L1-platform-full", "WRITE_SECURE_SETTINGS": True, "INJECT_EVENTS": True,
    "INSTALL_PACKAGES": True, "DELETE_PACKAGES": True, "CHANGE_COMPONENT_ENABLED_STATE": True,
    "READ_FRAME_BUFFER": True, "READ_LOGS": True, "DUMP": True, "REBOOT": True,
    "hasSu": False, "accessibilityRunning": True, "adbListening": True, "adbPort": 5555,
    "execSystemBin": True, "canScreenshot": True, "canInjectInput": True,
    "canInstallSilently": True, "canFreezeSystemApps": True, "canEnableAdb": True,
    "canReboot": True, "canReadFullLogcat": True, "canDumpsys": True,
    "canFlashOta": True, "canBackupPartitions": False,
}


def tiny_png(w=8, h=8):
    """生成一个合法的最小 PNG（纯色），用于验证 screenshot/stream 的字节处理。"""
    def chunk(t, d):
        c = t + d
        return struct.pack(">I", len(d)) + c + struct.pack(">I", zlib.crc32(c) & 0xFFFFFFFF)
    raw = b"".join(b"\x00" + b"\x00\xff\x00\xff" * w for _ in range(h))
    return (b"\x89PNG\r\n\x1a\n"
            + chunk(b"IHDR", struct.pack(">IIBBBBB", w, h, 8, 2, 0, 0, 0))
            + chunk(b"IDAT", zlib.compress(raw))
            + chunk(b"IEND", b""))


PNG = tiny_png()


class H(BaseHTTPRequestHandler):
    protocol_version = "HTTP/1.1"

    def log_message(self, fmt, *args):
        sys.stderr.write("[mock] " + (fmt % args) + "\n")

    def _send(self, code, ctype, body, extra=None):
        self.send_response(code)
        self.send_header("Content-Type", ctype)
        self.send_header("Content-Length", str(len(body)))
        self.send_header("Access-Control-Allow-Origin", "*")
        for k, v in (extra or {}).items():
            self.send_header(k, v)
        self.end_headers()
        self.wfile.write(body)

    def _json(self, obj, code=200):
        self._send(code, "application/json; charset=utf-8",
                   json.dumps(obj, ensure_ascii=False, indent=1).encode("utf-8"))

    def do_GET(self):
        p = self.path.split("?")[0]
        q = self.path.split("?")[1] if "?" in self.path else ""
        if p == "/caps":
            self._json(CAPS)
        elif p == "/verdict":
            self._json({"platformIsAospTestkey": True, "otaIsAospTestkey": True,
                        "selinuxPermissive": False, "hasSu": False,
                        "adbAlreadyListening": True, "signatureGranted": 19,
                        "routes": ["R0: ADB 端口已在监听", "R1: signature 权限已到手(19)"]})
        elif p == "/summary.txt":
            self._send(200, "text/plain; charset=utf-8", "判定摘要（mock）\n平台testkey=是\n".encode())
        elif p == "/screenshot.png":
            self._send(200, "image/png", PNG, {"X-Tier": "T1-SurfaceControl", "X-W": "8", "X-H": "8"})
        elif p == "/ports":
            self._json({"listen": [5555, 8787, 9999], "adbPort": 5555})
        elif p == "/state":
            self._json({"caps": CAPS, "resumedActivity": "mResumedActivity: com.yiui.home/.Main",
                        "ip": "127.0.0.1", "httpPort": self.server.server_port})
        elif p == "/files":
            self._json([{"dir": "/storage/emulated/0/Android/data/com.c1pro.key/files",
                         "files": [{"name": k, "size": len(v)} for k, v in STATE["files"].items()]}])
        elif p == "/stream":
            self.send_response(200)
            self.send_header("Content-Type", "multipart/x-mixed-replace;boundary=c1key")
            self.send_header("Transfer-Encoding", "chunked")
            self.end_headers()
            for i in range(3):
                part = (b"--c1key\r\nContent-Type: image/png\r\nContent-Length: "
                        + str(len(PNG)).encode() + b"\r\n\r\n" + PNG + b"\r\n")
                self.wfile.write(b"%x\r\n" % len(part) + part + b"\r\n")
                self.wfile.flush()
                time.sleep(0.2)
            self.wfile.write(b"0\r\n\r\n")
        elif p == "/t":
            self._json({"urls": [{"name": "①C1Pro定制·采集站(无jar·最稳)",
                                  "url": "http://127.0.0.1:%d/tvbox-cms.json" % self.server.server_port}],
                        "version": "c1pro-1.0-20261104"})
        elif p == "/tvbox.json":
            self._json({"urls": [
                {"name": "①C1Pro定制·采集站(无jar·最稳)",
                 "url": "http://127.0.0.1:%d/tvbox-cms.json" % self.server.server_port},
                {"name": "②香雅情(55站·欧美日韩全)",
                 "url": "https://play.iptv365.org/%E9%A6%99%E9%9B%85%E6%83%85/api.json"},
                {"name": "③挺好分享(46站·秒播多线)", "url": "https://ztha.top/TVBox/thdjk.json"},
            ]})
        elif p == "/tvbox-cms.json":
            self._json({"spider": "", "sites": [
                {"key": "bfzy", "name": "暴風", "type": 1, "searchable": 1,
                 "api": "https://bfzyapi.com/api.php/provide/vod"},
                {"key": "ffzy", "name": "非凡", "type": 1, "searchable": 1,
                 "api": "http://cj.ffzyapi.com/api.php/provide/vod"},
                {"key": "lziapi", "name": "量子", "type": 1, "searchable": 1,
                 "api": "https://cj.lziapi.com/api.php/provide/vod"},
            ], "lives": [], "ijk": [], "ads": []})
        elif p == "/help":
            self._send(200, "text/plain; charset=utf-8", b"mock help")
        else:
            self._json({"ok": True, "path": p, "query": q})

    def do_POST(self):
        p = self.path.split("?")[0]
        q = self.path.split("?")[1] if "?" in self.path else ""
        n = int(self.headers.get("Content-Length") or 0)
        body = self.rfile.read(n) if n else b""
        if p == "/upload":
            name = qs(q).get("name", "blob")
            STATE["files"][name] = body
            self._json({"ok": True, "path": "/sdcard/Android/data/com.c1pro.key/files/" + name,
                        "size": len(body)})
        elif p == "/install":
            self._json({"ok": True, "sessionId": 1, "silentCapable": True,
                        "targetPkg": "com.example.app", "note": "静默安装"})
        elif p == "/adb/enable":
            STATE["adb"] = True
            self._json({"success": True, "port": 5555,
                        "connectHint": "adb connect 127.0.0.1:5555",
                        "attempts": [{"name": "A1-settings-global-adb-enabled", "ok": True,
                                      "detail": "adb_enabled 0 -> 1"}]})
        elif p == "/exec":
            cmd = qs(q).get("cmd", "")
            self._json({"cmd": cmd, "ran": True, "exit": 0,
                        "out": "mock output of: %s\nbody=%d" % (cmd, len(body)), "err": ""})
        elif p == "/auto":
            self._json({"ok": True, "msg": "完整流程已在后台启动"})
        elif p == "/ota/verify":
            self._json({"ok": True, "note": "签名校验通过（mock）"})
        elif p == "/dns":
            # agent 把 host 放在 query 里；qs() 返回字符串而 parse_qs 返回列表，
            # 统一成列表再取，否则 [0] 会取到字符串的首字符（实测踩过：host="d"）
            form = urllib.parse.parse_qs(body.decode("utf-8", "replace"))
            cand = form.get("host") or []
            if not cand:
                v = qs(q).get("host")
                cand = [v] if isinstance(v, str) else (v or [])
            host = cand[0] if cand else "dns.adguard-dns.com"
            off = host.lower() in ("off", "reset")
            self._json({"host": host,
                        "result": ("API: private_dns_mode=opportunistic private_dns_specifier=(空)"
                                   " | 读回: mode=opportunistic specifier= | OK" if off else
                                   "API: private_dns_mode=hostname private_dns_specifier=%s"
                                   " | 读回: mode=hostname specifier=%s | OK" % (host, host))})
        elif p == "/fongmi/push":
            form = urllib.parse.parse_qs(body.decode("utf-8", "replace"))
            cand = form.get("type") or []
            if not cand:
                v = qs(q).get("type")
                cand = [v] if isinstance(v, str) else (v or [])
            typeIt = cand[0] in ("1", "true") if cand else False
            self._json({"configUrl": "http://127.0.0.1:%d/tvbox.json" % self.server.server_port,
                        "shortUrl": "http://127.0.0.1:%d/t" % self.server.server_port,
                        "configVersion": "c1pro-1.0-20261104",
                        "clipboardSet": True,
                        "typedIntoFocusedField": typeIt,
                        "writtenFiles": ["/storage/9051-1EAB/Android/data/com.c1pro.key/files/tvbox.json"],
                        "steps": "① 打开 FongMi → 设置 → 配置地址 …"})
        elif p == "/home":
            self._json({"currentHome": "com.yiui.home/.MainActivity",
                        "candidates": "com.yiui.home/.MainActivity\ncom.gathin.tvhome/.MainActivity",
                        "target": "com.gathin.tvhome",
                        "setHomeExec": "Success", "setHomeLikelyOk": True,
                        "homeAfter": "com.yiui.home/.MainActivity", "ok": False,
                        "note": "set-home-activity 未生效（国产固件常见），三条出路…"})
        elif p == "/hdmi":
            self._json({"ok": True, "used": "content://android.media.tv/passthrough/"
                                            "com.rockchip.tvinput%2F.services.Hdmi1InputService/HW1",
                        "tried": [{"service": "com.rockchip.tvinput/.services.Hdmi1InputService",
                                   "hwId": "HW1", "result": "OK startActivity"}]})
        else:
            self._json({"ok": True, "path": p, "query": q, "bodyBytes": len(body)})


if __name__ == "__main__":
    port = int(sys.argv[1]) if len(sys.argv) > 1 else 18787
    srv = ThreadingHTTPServer(("127.0.0.1", port), H)
    print("mock C1Pro Key listening on 127.0.0.1:%d" % port)
    srv.serve_forever()
