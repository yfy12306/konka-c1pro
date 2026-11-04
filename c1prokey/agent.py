#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""
C1Pro Key —— 电脑侧 agent 客户端（纯标准库，无需 pip install）

三种连接方式，按优先级自动尝试：
  1) UDP 广播发现     python agent.py discover
  2) 已知 IP          python agent.py --host 192.168.1.50 caps
  3) U 盘中转         python agent.py usbrelay E:\\Android\\data\\com.c1pro.key\\files

设计给"电脑上的 agent"用：每个子命令都返回 JSON/文本，可直接被脚本或 LLM 消费。

常用流程：
  python agent.py discover                       # 找到设备
  python agent.py --host <ip> caps               # 看当前能力等级（先做这个）
  python agent.py --host <ip> verdict            # 看判决性结果（testkey / SELinux / su）
  python agent.py --host <ip> auto               # 一键跑完整攻坚流程
  python agent.py --host <ip> adb-enable         # 只跑开 ADB 的 7 条尝试
  python agent.py --host <ip> summary            # 人读的判定摘要
  python agent.py --host <ip> screenshot -o s.png
  python agent.py --host <ip> window             # 当前界面节点树（比截屏更精确）
  python agent.py --host <ip> exec "getprop ro.debuggable"
  python agent.py --host <ip> install some.apk   # 推送并安装
  python agent.py --host <ip> watch              # 持续观察能力变化
"""
import argparse
import json
import os
import socket
import sys
import time
import urllib.error
import urllib.parse
import urllib.request

# Windows 控制台默认 GBK，会把中文输出成乱码；强制 UTF-8
for _s in (sys.stdout, sys.stderr):
    try:
        _s.reconfigure(encoding="utf-8", errors="replace")
    except Exception:
        pass

UDP_PORT = 8788
HTTP_PORT = 8787
TIMEOUT = 60
SUP = argparse.SUPPRESS


# --------------------------------------------------------------------- 传输

class Device:
    def __init__(self, host, port=HTTP_PORT, token=""):
        self.host = host
        self.port = port
        self.token = token
        self.base = "http://%s:%d" % (host, port)

    def _url(self, path, params=None):
        p = dict(params or {})
        if self.token:
            p["token"] = self.token
        q = urllib.parse.urlencode({k: v for k, v in p.items() if v is not None})
        return self.base + path + (("?" + q) if q else "")

    def get(self, path, params=None, timeout=TIMEOUT, raw=False):
        req = urllib.request.Request(self._url(path, params), method="GET")
        try:
            with urllib.request.urlopen(req, timeout=timeout) as r:
                b = r.read()
                return b if raw else _decode(b)
        except urllib.error.HTTPError as e:
            return {"_httpError": e.code, "_body": _decode(e.read())}
        except Exception as e:
            return {"_error": "%s: %s" % (type(e).__name__, e)}

    def post(self, path, params=None, body=None, timeout=TIMEOUT, raw=False):
        data = body if isinstance(body, bytes) else (body.encode("utf-8") if body else b"")
        req = urllib.request.Request(self._url(path, params), data=data, method="POST")
        if body is not None and not isinstance(body, bytes):
            req.add_header("Content-Type", "text/plain; charset=utf-8")
        try:
            with urllib.request.urlopen(req, timeout=timeout) as r:
                b = r.read()
                return b if raw else _decode(b)
        except urllib.error.HTTPError as e:
            return {"_httpError": e.code, "_body": _decode(e.read())}
        except Exception as e:
            return {"_error": "%s: %s" % (type(e).__name__, e)}


def _decode(b):
    try:
        s = b.decode("utf-8")
    except Exception:
        return b
    try:
        return json.loads(s)
    except Exception:
        return s


def out(x):
    if isinstance(x, (dict, list)):
        print(json.dumps(x, ensure_ascii=False, indent=1))
    else:
        print(x)


# --------------------------------------------------------------------- 发现

def discover(timeout=12, port=UDP_PORT):
    """监听 UDP 广播信标，列出所有在线的 C1Pro Key 设备。"""
    s = socket.socket(socket.AF_INET, socket.SOCK_DGRAM)
    s.setsockopt(socket.SOL_SOCKET, socket.SO_REUSEADDR, 1)
    try:
        s.bind(("", port))
    except OSError as e:
        print("无法绑定 UDP %d（%s）；改用 --host 直连，或关掉占用该端口的程序" % (port, e))
        return []
    s.settimeout(timeout)
    print("监听 UDP %d，等待设备广播（%d 秒）…" % (port, timeout))
    seen = {}
    end = time.time() + timeout
    while time.time() < end:
        try:
            data, addr = s.recvfrom(65535)
        except socket.timeout:
            break
        except OSError:
            break
        try:
            j = json.loads(data.decode("utf-8"))
        except Exception:
            continue
        if j.get("svc") != "c1prokey":
            continue
        j["_from"] = addr[0]
        seen[addr[0]] = j
        print("  发现 %s:%s  model=%s adb=%s sigPerms=%s platTestkey=%s" % (
            addr[0], j.get("httpPort"), j.get("model"),
            j.get("adbOk"), j.get("sigPerms"), j.get("platformTestkey")))
    s.close()
    return list(seen.values())


def scan(subnet=None, port=HTTP_PORT, timeout=0.25):
    """没有广播时退而求其次：扫 /24 网段的 HTTP 端口。"""
    if subnet is None:
        try:
            h = socket.socket(socket.AF_INET, socket.SOCK_DGRAM)
            h.connect(("8.8.8.8", 80))
            ip = h.getsockname()[0]
            h.close()
            subnet = ip.rsplit(".", 1)[0]
        except Exception:
            print("无法推断本机网段，请用 --subnet 192.168.1 指定")
            return []
    print("扫描 %s.1-254:%d …" % (subnet, port))
    found = []
    for i in range(1, 255):
        ip = "%s.%d" % (subnet, i)
        s = socket.socket(socket.AF_INET, socket.SOCK_STREAM)
        s.settimeout(timeout)
        if s.connect_ex((ip, port)) == 0:
            d = Device(ip, port)
            caps = d.get("/caps", timeout=3)
            if isinstance(caps, dict) and "level" in caps:
                print("  ★ %s  level=%s" % (ip, caps.get("level")))
                found.append(ip)
            else:
                print("  ? %s 端口开放但不是 C1Pro Key" % ip)
        s.close()
    return found


# --------------------------------------------------------------------- U 盘中转

def usbrelay(path):
    """从 U 盘（或任何目录）读报告 —— 完全不需要网络。"""
    if os.path.isfile(path):
        d = os.path.dirname(path)
    else:
        d = path
    cands = [d, os.path.join(d, "files"),
             os.path.join(d, "Android", "data", "com.c1pro.key", "files")]
    for c in cands:
        rj = os.path.join(c, "report.json")
        if os.path.exists(rj):
            print("== 读取 %s ==" % rj)
            with open(rj, "rb") as f:
                data = json.loads(f.read().decode("utf-8", "replace"))
            summary = os.path.join(c, "00-先看这个-判定结果.txt")
            if os.path.exists(summary):
                print("\n" + "=" * 60)
                with open(summary, "rb") as f:
                    print(f.read().decode("utf-8", "replace"))
            print("=" * 60)
            print("report.json 顶层字段: %s" % ", ".join(sorted(data.keys())))
            v = data.get("verdict", {})
            print("\n判定: %s" % json.dumps(v, ensure_ascii=False, indent=1))
            print("\n能力: %s" % json.dumps(data.get("capabilities", {}),
                                          ensure_ascii=False, indent=1))
            ar = data.get("adbResult", {})
            print("\nADB: success=%s port=%s hint=%s" % (
                ar.get("success"), ar.get("port"), ar.get("connectHint")))
            for a in ar.get("attempts", []) or []:
                print("  [%s] %s\n      %s" % (
                    "成功" if a.get("ok") else "失败", a.get("name"), a.get("detail")))
            return data
    print("在 %s 下没找到 report.json；请确认 U 盘里有 Android/data/com.c1pro.key/files/" % path)
    print("（部分系统会把 U 盘挂成 E:\\ 或 F:\\，也可能需要在设备上先点一次「写回 U 盘」按钮）")
    return None


# --------------------------------------------------------------------- 命令

def cmd_watch(d, interval=5):
    last = None
    print("持续观察 %s（Ctrl-C 退出）" % d.base)
    while True:
        caps = d.get("/caps", timeout=10)
        s = json.dumps(caps, sort_keys=True, ensure_ascii=False)
        if s != last:
            print("[%s] %s" % (time.strftime("%H:%M:%S"), s))
            last = s
        time.sleep(interval)


def cmd_stream(d, outdir, fps=2, n=60):
    """抓 MJPEG 流里的若干帧存成 PNG。"""
    os.makedirs(outdir, exist_ok=True)
    url = d._url("/stream", {"fps": fps, "n": n})
    print("拉流 %s → %s" % (url, outdir))
    idx = 0
    try:
        with urllib.request.urlopen(url, timeout=TIMEOUT) as r:
            buf = b""
            while True:
                chunk = r.read(65536)
                if not chunk:
                    break
                buf += chunk
                while True:
                    i = buf.find(b"\r\n\r\n")
                    if i < 0:
                        break
                    header = buf[:i].decode("utf-8", "replace")
                    cl = 0
                    for line in header.split("\r\n"):
                        if line.lower().startswith("content-length:"):
                            cl = int(line.split(":", 1)[1].strip())
                    if cl <= 0 or len(buf) < i + 4 + cl:
                        break
                    body = buf[i + 4:i + 4 + cl]
                    buf = buf[i + 4 + cl:]
                    if "image/png" in header:
                        idx += 1
                        p = os.path.join(outdir, "frame-%04d.png" % idx)
                        with open(p, "wb") as f:
                            f.write(body)
                        print("  %s (%d B)" % (p, len(body)))
    except Exception as e:
        print("拉流结束/失败: %s（已保存 %d 帧）" % (e, idx))


def main():
    ap = argparse.ArgumentParser(
        description="C1Pro Key agent 客户端",
        formatter_class=argparse.RawDescriptionHelpFormatter,
        epilog=__doc__.split("常用流程：")[-1])
    ap.add_argument("--host", help="设备 IP（不给则先自动发现）")
    ap.add_argument("--port", type=int, default=HTTP_PORT)
    ap.add_argument("--token", default=os.environ.get("C1KEY_TOKEN", ""))
    ap.add_argument("--subnet", help="scan 用的网段，如 192.168.1")
    ap.add_argument("-o", "--output", help="下载类命令的保存路径")
    sub = ap.add_subparsers(dest="cmd")

    sub.add_parser("discover", help="监听 UDP 广播发现设备")
    sub.add_parser("scan", help="扫描 /24 网段找设备")
    sp = sub.add_parser("usbrelay", help="从 U 盘目录读报告（无需网络）")
    sp.add_argument("path")

    for name in ["caps", "stage", "verdict", "summary", "log", "props", "packages",
                 "packages.json", "ports", "partitions", "firmware", "state", "a11y",
                 "window", "windows", "sections", "files", "installresults", "help"]:
        sub.add_parser(name.replace(".", "_"), help="GET /" + name)

    for name in ["auto", "recon", "a11y-enable", "tune", "screen-auth",
                 "report-save", "shutdown", "adb-restore-props"]:
        sub.add_parser(name.replace("-", "_"), help="POST /" + name)

    p = sub.add_parser("dns", help="POST /dns 全局去广告 DNS（Android 9 内置 Private DNS，零安装零 root）")
    # 注意：位置参数不能叫 host —— 会和全局 --host（设备地址）撞 dest，
    # 导致 agent 把 DNS 主机名当成设备 IP 去连（实测踩过）。
    p.add_argument("provider", nargs="?", default="dns.adguard-dns.com",
                   help="DoT 主机名；off/reset=恢复自动。默认 dns.adguard-dns.com")

    p = sub.add_parser("hdmi", help="POST /hdmi 切到 HDMI 输入（TvInputFramework passthrough）")
    p.add_argument("--id", default="", help="硬件 ID，如 HW1/HW5/HDMI1；不传则用探测到的候选逐个试")

    p = sub.add_parser("tvbox", help="GET /tvbox.json 内置 TVBox/FongMi 多仓配置（loopback，不依赖外部主机）")
    p.add_argument("--cms", action="store_true", help="只取主线路（纯采集站、无 spider jar 依赖）")
    p.add_argument("-o", "--output", default=argparse.SUPPRESS, help="保存到文件")

    p = sub.add_parser("player_push", help="POST /fongmi/push 把配置地址送进播放器（剪贴板+辅助服务直接填+落盘U盘）")
    p.add_argument("--type", action="store_true",
                   help="让辅助服务用 ACTION_SET_TEXT 直接填进当前焦点输入框"
                        "（先在播放器里点进「配置地址」输入框再调用）")

    p = sub.add_parser("home", help="POST /home 默认桌面管理：列候选 + 试 set-home-activity + 回读确认")
    p.add_argument("--pkg", default="", help="目标桌面包名，默认 com.gathin.tvhome")

    p = sub.add_parser("adb_enable", help="POST /adb/enable 开 ADB（异步，自动轮询结果）")
    p.add_argument("--aggressive", action="store_true",
                   help="同时跑 A7：盲写固件里所有名字像厂商开关的 persist.* 属性。"
                        "有翻掉不可逆工厂标志位的风险，默认不跑")
    p.add_argument("--wait", type=int, default=120, help="轮询等待秒数，默认 120")

    p = sub.add_parser("exec", help="POST /exec 执行 shell")
    p.add_argument("command")
    p.add_argument("--su", action="store_true", help="同时用 su 再跑一遍（设备有 su 时）")
    p = sub.add_parser("key", help="POST /key 按键")
    p.add_argument("code")
    p.add_argument("--times", type=int, default=1)
    p = sub.add_parser("tap", help="POST /tap 点击")
    p.add_argument("x", type=float)
    p.add_argument("y", type=float)
    p = sub.add_parser("swipe", help="POST /swipe 滑动")
    p.add_argument("x1", type=float); p.add_argument("y1", type=float)
    p.add_argument("x2", type=float); p.add_argument("y2", type=float)
    p.add_argument("--ms", type=int, default=400)
    p = sub.add_parser("text", help="POST /text 输入文本")
    p.add_argument("s")
    for name in ["launch", "stop", "disable", "enable", "uninstall"]:
        p = sub.add_parser(name, help="POST /%s" % name)
        p.add_argument("pkg")
    p = sub.add_parser("upload", help="POST /upload 推文件")
    p.add_argument("file")
    p = sub.add_parser("install", help="推送并安装 APK")
    p.add_argument("file")
    p = sub.add_parser("a11y_click", help="POST /a11y/click 按文本自动点击")
    p.add_argument("text")
    p.add_argument("--switch-only", action="store_true", help="只点 checkable 的开关节点")
    p.add_argument("--all", action="store_true",
                   help="点所有命中节点（默认只点第一个：关键词常多处命中，全点会拨动多个开关）")
    p = sub.add_parser("open", help="POST /open 跳转系统页面")
    p.add_argument("what")
    p = sub.add_parser("activity", help="POST /activity 启动任意 Activity")
    p.add_argument("pkg"); p.add_argument("cls")
    p = sub.add_parser("reboot", help="POST /reboot")
    p.add_argument("--to", default="")
    p = sub.add_parser("setprop", help="POST /setprop")
    p.add_argument("key"); p.add_argument("val")
    p = sub.add_parser("settings_put", help="POST /settings/put")
    p.add_argument("ns"); p.add_argument("key"); p.add_argument("val")
    p = sub.add_parser("screen_on", help="POST /screen/on")
    p = sub.add_parser("screenshot", help="GET /screenshot.png")
    p.add_argument("-o", "--output", default=SUP, help="保存路径")
    p = sub.add_parser("stream", help="GET /stream 抓若干帧")
    p.add_argument("--fps", type=int, default=2)
    p.add_argument("--frames", type=int, default=30)
    p.add_argument("-o", "--output", default=SUP, help="帧保存目录")
    p = sub.add_parser("logcat", help="GET /logcat")
    p.add_argument("--n", type=int, default=400)
    p.add_argument("--filter", default="")
    p = sub.add_parser("dumpsys", help="GET /dumpsys")
    p.add_argument("what", nargs="?", default="")
    p = sub.add_parser("file", help="GET /file 读设备上的文件/目录")
    p.add_argument("path")
    p = sub.add_parser("ota_verify", help="推送并校验 OTA 包签名")
    p.add_argument("file")
    p = sub.add_parser("ota_install", help="推送并刷入 OTA 包（会重启）")
    p.add_argument("file")
    p.add_argument("--yes", action="store_true", help="确认：设备会立即重启进 recovery")
    p = sub.add_parser("backup", help="POST /backup 备份分区（需 su）")
    p.add_argument("part")
    p = sub.add_parser("watch", help="持续观察能力变化")
    p.add_argument("--interval", type=int, default=5)

    a = ap.parse_args()

    # ---- 不需要设备的命令 ----
    if a.cmd == "usbrelay":
        usbrelay(a.path)
        return
    if a.cmd == "discover":
        ds = discover()
        if not ds:
            print("没收到广播。可能：设备与本机不在同一网段 / 路由器隔离了广播 / 服务未启动。")
            print("下一步：python agent.py scan --subnet 192.168.1")
        return
    if a.cmd == "scan":
        found = scan(a.subnet, a.port)
        if not found:
            print("没扫到。看设备屏幕顶部的大字 IP，然后用 --host 直连。")
        return

    # ---- 需要设备的命令 ----
    host = a.host
    tok = a.token
    if not host:
        ds = discover(timeout=6)
        if ds:
            host = ds[0].get("ip") or ds[0].get("_from")
            a.port = ds[0].get("httpPort") or a.port
            # 设备在广播里带令牌；没显式给 --token 就自动采用，省一步人工配对
            if not tok and ds[0].get("token"):
                tok = ds[0]["token"]
                print("已从广播取得令牌: %s" % tok)
        else:
            print("未发现设备，请用 --host <ip> 指定（IP 与 token 都显示在投影仪屏幕顶部大字）")
            sys.exit(2)
    d = Device(host, a.port, tok)
    cmd = a.cmd or "caps"

    # 子命令在 argparse 里注册的是下划线形式，这里的键必须与之一致
    simple_get = {
        "caps": "/caps", "stage": "/stage", "verdict": "/verdict", "summary": "/summary.txt",
        "log": "/log", "props": "/props", "packages": "/packages",
        "packages_json": "/packages.json", "ports": "/ports", "partitions": "/partitions",
        "firmware": "/firmware", "state": "/state", "a11y": "/a11y", "window": "/window",
        "windows": "/windows", "sections": "/sections", "files": "/files",
        "installresults": "/installresults", "help": "/help",
    }
    simple_post = {
        "auto": "/auto", "recon": "/recon",
        "a11y_enable": "/a11y/enable", "tune": "/tune", "screen_auth": "/screen/auth",
        "report_save": "/report/save", "shutdown": "/shutdown", "screen_on": "/screen/on",
        "adb_restore_props": "/adb/restore-props",
    }

    if cmd == "adb_enable":
        # 设备侧是异步的（202）：POST 之后轮询 /caps 直到 adbListening 或超时
        r = d.post("/adb/enable", {"aggressive": "1" if getattr(a, "aggressive", False) else "0"},
                   timeout=60)
        out(r)
        print("轮询 /caps 等待 ADB 端口起来（最多 %d 秒）…" % a.wait)
        deadline = time.time() + a.wait
        while time.time() < deadline:
            caps = d.get("/caps", timeout=10)
            if isinstance(caps, dict) and caps.get("adbListening"):
                print("★ ADB 已开启，端口 %s" % caps.get("adbPort"))
                out(d.get("/verdict"))
                st = d.get("/stage", {"log": "0"}, timeout=60)
                if isinstance(st, dict):
                    out(st.get("adbResult", {}))
                return
            time.sleep(3)
        print("超时：ADB 端口仍未起来。看 adbResult.attempts 里每条的失败原因决定下一步。")
        out(d.get("/verdict"))
    elif cmd in simple_get:
        out(d.get(simple_get[cmd], timeout=300))
    elif cmd in simple_post:
        out(d.post(simple_post[cmd], timeout=600))
    elif a.cmd == "player_push":
        out(d.post("/fongmi/push", {"type": "1" if getattr(a, "type", False) else "0"}))
    elif a.cmd == "home":
        out(d.post("/home", {"pkg": a.pkg} if a.pkg else {}))
    elif a.cmd == "dns":
        out(d.post("/dns", {"host": a.provider}))
    elif a.cmd == "hdmi":
        out(d.post("/hdmi", {"id": a.id} if a.id else {}))
    elif a.cmd == "tvbox":
        path = "/tvbox-cms.json" if a.cms else "/tvbox.json"
        r = d.get(path, timeout=60)
        dest = getattr(a, "output", None)
        if dest:
            txt = r if isinstance(r, str) else json.dumps(r, ensure_ascii=False, indent=1)
            with open(dest, "w", encoding="utf-8") as f:
                f.write(txt)
            print("已保存 %s (%d 字节)" % (dest, len(txt.encode("utf-8"))))
            print("把这个地址填进 FongMi「设置 → 配置地址」: http://%s:%s%s"
                  % (d.host, d.port, path))
        else:
            out(r)
            print("\n↑ 把 http://%s:%s%s 填进 FongMi「设置 → 配置地址」即可"
                  % (d.host, d.port, path))
    elif a.cmd == "exec":
        out(d.post("/exec", {"cmd": a.command, "su": "1" if a.su else "0"}, timeout=300))
    elif a.cmd == "key":
        out(d.post("/key", {"code": a.code, "times": a.times}))
    elif a.cmd == "tap":
        out(d.post("/tap", {"x": a.x, "y": a.y}))
    elif a.cmd == "swipe":
        out(d.post("/swipe", {"x1": a.x1, "y1": a.y1, "x2": a.x2, "y2": a.y2, "ms": a.ms}))
    elif a.cmd == "text":
        out(d.post("/text", {"s": a.s}))
    elif a.cmd in ("launch", "stop", "disable", "enable", "uninstall"):
        out(d.post("/" + a.cmd, {"pkg": a.pkg}))
    elif a.cmd == "upload":
        with open(a.file, "rb") as f:
            body = f.read()
        out(d.post("/upload", {"name": os.path.basename(a.file)}, body=body, timeout=600))
    elif a.cmd == "install":
        with open(a.file, "rb") as f:
            body = f.read()
        name = os.path.basename(a.file)
        print("推送 %s (%d B)…" % (name, len(body)))
        r = d.post("/upload", {"name": name}, body=body, timeout=600)
        out(r)
        print("安装…（无 INSTALL_PACKAGES 时会弹确认框，由辅助服务自动点）")
        out(d.post("/install", {"name": name}, timeout=300))
        time.sleep(3)
        out(d.get("/installresults"))
    elif a.cmd == "a11y_click":
        out(d.post("/a11y/click", {"text": a.text,
                                   "switchOnly": "1" if a.switch_only else "0",
                                   "all": "1" if getattr(a, "all", False) else "0"}))
    elif a.cmd == "open":
        out(d.post("/open", {"what": a.what}))
    elif a.cmd == "activity":
        out(d.post("/activity", {"pkg": a.pkg, "cls": a.cls}))
    elif a.cmd == "reboot":
        out(d.post("/reboot", {"to": a.to}))
    elif a.cmd == "setprop":
        out(d.post("/setprop", {"key": a.key, "val": a.val}))
    elif a.cmd == "settings_put":
        out(d.post("/settings/put", {"ns": a.ns, "key": a.key, "val": a.val}))
    elif a.cmd == "screenshot":
        b = d.get("/screenshot.png", raw=True, timeout=120)
        if isinstance(b, bytes) and b[:4] == b"\x89PNG":
            p = a.output or ("shot-%d.png" % time.time())
            with open(p, "wb") as f:
                f.write(b)
            print("已保存 %s (%d B)" % (p, len(b)))
        else:
            out(_decode(b) if isinstance(b, bytes) else b)
    elif a.cmd == "stream":
        cmd_stream(d, a.output or "frames", a.fps, a.frames)
    elif a.cmd == "logcat":
        out(d.get("/logcat", {"n": a.n, "filter": a.filter}, timeout=120))
    elif a.cmd == "dumpsys":
        out(d.get("/dumpsys", {"what": a.what}, timeout=180))
    elif a.cmd == "file":
        out(d.get("/file", {"path": a.path}, timeout=120))
    elif a.cmd == "ota_verify":
        with open(a.file, "rb") as f:
            body = f.read()
        name = os.path.basename(a.file)
        out(d.post("/upload", {"name": name}, body=body, timeout=900))
        out(d.post("/ota/verify", {"name": name}, timeout=300))
    elif a.cmd == "ota_install":
        if not a.yes:
            print("拒绝执行：刷机会立即重启设备。确认无误后加 --yes 再来一次。")
            sys.exit(3)
        with open(a.file, "rb") as f:
            body = f.read()
        name = os.path.basename(a.file)
        out(d.post("/upload", {"name": name}, body=body, timeout=900))
        out(d.post("/ota/install", {"name": name, "confirm": "YES-I-UNDERSTAND"}, timeout=300))
    elif a.cmd == "backup":
        out(d.post("/backup", {"part": a.part}, timeout=1800))
    elif a.cmd == "watch":
        cmd_watch(d, a.interval)
    else:
        out(d.get("/caps"))


if __name__ == "__main__":
    try:
        main()
    except KeyboardInterrupt:
        print("\n已中断")
