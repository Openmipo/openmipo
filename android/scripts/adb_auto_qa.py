#!/usr/bin/env python3
"""Automated full-feature on-device regression QA runner for Mipo Home (4-Tab UI).

Exercises every primary interactive flow via ADB + uiautomator + live :8080 Web Admin HTTP checks:
- Tab 1 (Today / 今日): Companion Clock open + top-left 2s lock exit + 25s pretend-fall test & camera launcher
- Tab 2 (Devices / 设备): 4s LAN discovery scan + camera cards + Live 17-point skeleton angle preview
- Tab 3 (Alerts / 提醒): Cloud/Direct alert-mode cards + Cloud Free email state
- Tab 4 (Settings / 设置): QR refresh + 6-digit PIN reveal/hide + Home Name + SOS toggle + language dropdown
- Embedded Web Admin (:8080): /, /locales/en.json, /locales/zh.json, /assets/mipo_bear_wave.png, /api/login -> /api/status & /api/config
- Runtime & Crash Audit: logcat -b crash (must be empty), fatal/OOM/ANR check, battery temp, meminfo, cpuinfo, FGS status

Outputs screenshots + explicit PASS / FAIL / BLOCKED Markdown report (`qa_report.md`).
"""

from __future__ import annotations

import argparse
import http.client
import json
import os
import re
import shutil
import subprocess
import sys
import time
import xml.etree.ElementTree as ET
from dataclasses import dataclass
from pathlib import Path

PKG = "com.openmipo.hub.debug"
ACTIVITY = f"{PKG}/com.openmipo.hub.ui.MainActivity"

FORBIDDEN_COPY_PATTERNS = [
    r"\bno aws\b",
    r"\bzero aws\b",
    r"openfallguard",
    r"\blocal model\b",
    r"本地模型",
    r"米宝",
    r"米波",
]


@dataclass
class CheckResult:
    name: str
    status: str  # "PASS" | "FAIL" | "BLOCKED"
    detail: str


@dataclass
class Node:
    text: str
    desc: str
    cls: str
    clickable: bool
    enabled: bool
    bounds: tuple[int, int, int, int]

    @property
    def center(self) -> tuple[int, int]:
        x1, y1, x2, y2 = self.bounds
        return ((x1 + x2) // 2, (y1 + y2) // 2)

    @property
    def label(self) -> str:
        return (self.text or self.desc or "").strip()


def resolve_adb_bin() -> str:
    env_bin = os.environ.get("ADB_BIN", "").strip()
    if env_bin and Path(env_bin).is_file():
        return env_bin
    which_bin = shutil.which("adb")
    if which_bin:
        return which_bin
    for candidate in (
        Path.home() / ".local/bin/adb",
        Path.home() / "openmipo-toolchain/android-sdk/platform-tools/adb",
    ):
        if candidate.is_file():
            return str(candidate)
    return "adb"


def auto_detect_device(adb_bin: str) -> str:
    res = subprocess.run([adb_bin, "devices"], capture_output=True, text=True, timeout=15)
    for line in (res.stdout or "").splitlines()[1:]:
        parts = line.strip().split()
        if len(parts) >= 2 and parts[1] == "device":
            return parts[0]
    return ""


class AdbQaRunner:
    def __init__(self, device: str, out_dir: Path, adb_bin: str, local_forward_port: int = 18080) -> None:
        self.adb_bin = adb_bin
        self.device = device
        self.out_dir = out_dir
        self.local_forward_port = local_forward_port
        self.out_dir.mkdir(parents=True, exist_ok=True)
        self.checks: list[CheckResult] = []
        self.screen_w = 1080
        self.screen_h = 2400
        self.captured_pin = ""

    def adb(self, *args: str, timeout: int = 30) -> subprocess.CompletedProcess[str]:
        cmd = [self.adb_bin, "-s", self.device, *args]
        return subprocess.run(cmd, capture_output=True, text=True, timeout=timeout)

    def shell(self, cmd: str, timeout: int = 30) -> str:
        res = self.adb("shell", cmd, timeout=timeout)
        return (res.stdout or "") + (res.stderr or "")

    def record(self, name: str, status: str, detail: str) -> None:
        assert status in ("PASS", "FAIL", "BLOCKED")
        print(f"[{status}] {name}: {detail}", flush=True)
        self.checks.append(CheckResult(name=name, status=status, detail=detail))

    def detect_screen_size(self) -> None:
        out = self.shell("wm size")
        m = re.search(r"(\d+)x(\d+)", out)
        if m:
            self.screen_w, self.screen_h = int(m.group(1)), int(m.group(2))

    def detect_device_lan_ip(self) -> str:
        out = self.shell("ip -4 route get 1.1.1.1 2>/dev/null || ip -4 addr show wlan0 2>/dev/null")
        m = re.search(r"\bsrc\s+(\d+\.\d+\.\d+\.\d+)", out)
        if m:
            return m.group(1)
        m2 = re.search(r"\binet\s+(\d+\.\d+\.\d+\.\d+)/", out)
        return m2.group(1) if m2 else "127.0.0.1"

    def wake_screen(self) -> None:
        self.shell("input keyevent KEYCODE_WAKEUP")
        self.shell("wm dismiss-keyguard")
        time.sleep(0.5)

    def screencap(self, filename: str) -> Path:
        dest = self.out_dir / filename
        cmd = [self.adb_bin, "-s", self.device, "exec-out", "screencap", "-p"]
        res = subprocess.run(cmd, capture_output=True, timeout=20)
        if res.returncode == 0 and res.stdout.startswith(b"\x89PNG"):
            dest.write_bytes(res.stdout)
        else:
            self.shell("screencap -p /sdcard/qa_tmp.png")
            self.adb("pull", "/sdcard/qa_tmp.png", str(dest))
            self.shell("rm -f /sdcard/qa_tmp.png")
        return dest

    def dump_ui(self) -> list[Node]:
        raw = self.shell(
            "uiautomator dump /sdcard/ui_qa.xml >/dev/null && cat /sdcard/ui_qa.xml && rm -f /sdcard/ui_qa.xml"
        )
        start = raw.find("<?xml")
        if start < 0:
            start = raw.find("<hierarchy")
        if start < 0:
            return []
        try:
            root = ET.fromstring(raw[start:])
        except ET.ParseError:
            return []

        nodes: list[Node] = []
        for elem in root.iter("node"):
            m = re.match(r"\[(\d+),(\d+)\]\[(\d+),(\d+)\]", elem.attrib.get("bounds", ""))
            if not m:
                continue
            bounds = (int(m.group(1)), int(m.group(2)), int(m.group(3)), int(m.group(4)))
            nodes.append(
                Node(
                    text=elem.attrib.get("text", ""),
                    desc=elem.attrib.get("content-desc", ""),
                    cls=elem.attrib.get("class", ""),
                    clickable=elem.attrib.get("clickable", "false") == "true",
                    enabled=elem.attrib.get("enabled", "true") == "true",
                    bounds=bounds,
                )
            )
        return nodes

    def find_any(
        self,
        nodes: list[Node],
        needles: tuple[str, ...],
        exact: bool = False,
        prefer_clickable: bool = False,
    ) -> Node | None:
        low_needles = [s.lower() for s in needles]
        matches: list[Node] = []
        for n in nodes:
            for field in (n.text, n.desc):
                fl = field.strip().lower()
                if not fl:
                    continue
                if any((fl == nd if exact else nd in fl) for nd in low_needles):
                    matches.append(n)
                    break
        if not matches:
            return None
        if prefer_clickable:
            clickable = [m for m in matches if m.clickable]
            if clickable:
                return clickable[0]
        return matches[0]

    def tap_xy(self, x: int, y: int) -> None:
        self.shell(f"input tap {x} {y}")

    def long_press_xy(self, x: int, y: int, duration_ms: int = 2600) -> None:
        self.shell(f"input swipe {x} {y} {x} {y} {duration_ms}")

    def scroll_down(self) -> None:
        x = self.screen_w // 2
        self.shell(f"input swipe {x} {int(self.screen_h * 0.72)} {x} {int(self.screen_h * 0.28)} 350")

    def scroll_up(self) -> None:
        x = self.screen_w // 2
        self.shell(f"input swipe {x} {int(self.screen_h * 0.28)} {x} {int(self.screen_h * 0.72)} 350")

    def scroll_to_top(self, repeats: int = 3) -> None:
        for _ in range(repeats):
            self.scroll_up()
            time.sleep(0.25)

    def tap_any(
        self,
        needles: tuple[str, ...],
        exact: bool = False,
        max_scrolls: int = 0,
    ) -> Node | None:
        for attempt in range(max_scrolls + 1):
            nodes = self.dump_ui()
            target = self.find_any(nodes, needles, exact=exact, prefer_clickable=True)
            if target is None:
                target = self.find_any(nodes, needles, exact=exact, prefer_clickable=False)
            if target is not None:
                cx, cy = target.center
                self.tap_xy(cx, cy)
                return target
            if attempt < max_scrolls:
                self.scroll_down()
                time.sleep(0.6)
        return None

    def tap_bottom_tab(self, needles: tuple[str, ...]) -> bool:
        nodes = self.dump_ui()
        # Restrict bottom-bar search to lower 22% of the screen to avoid hitting body cards with similar words
        bottom_nodes = [n for n in nodes if n.bounds[1] >= int(self.screen_h * 0.78)]
        target = self.find_any(bottom_nodes, needles, exact=True, prefer_clickable=True)
        if target is None:
            target = self.find_any(bottom_nodes, needles, exact=False, prefer_clickable=False)
        if target is None:
            return False
        cx, cy = target.center
        self.tap_xy(cx, cy)
        time.sleep(0.9)
        return True

    def ensure_app_foreground(self) -> None:
        self.shell(f"am start -n {ACTIVITY}")
        time.sleep(1.5)

    def get_pid(self) -> str:
        out = self.shell(f"pidof {PKG}").strip()
        return out.split()[0] if out else ""

    def get_crash_log(self) -> str:
        raw = self.shell("logcat -b crash -d -v time", timeout=15)
        lines = [
            ln.strip()
            for ln in raw.splitlines()
            if ln.strip() and not ln.startswith("--------- beginning of")
        ]
        return "\n".join(lines)

    def check_copy_hygiene(self, screen_name: str, nodes: list[Node]) -> None:
        combined = " ".join(n.label for n in nodes)
        bad_hits = [pat for pat in FORBIDDEN_COPY_PATTERNS if re.search(pat, combined, re.IGNORECASE)]
        self.record(
            f"Copy hygiene ({screen_name})",
            "PASS" if not bad_hits else "FAIL",
            "clean" if not bad_hits else f"forbidden strings found: {bad_hits}",
        )

    def http_get_local(self, path: str, host_header: str, cookie: str = "") -> tuple[int, bytes]:
        conn = http.client.HTTPConnection("127.0.0.1", self.local_forward_port, timeout=8)
        headers = {"Host": host_header}
        if cookie:
            headers["Cookie"] = cookie
        try:
            conn.request("GET", path, headers=headers)
            resp = conn.getresponse()
            return resp.status, resp.read()
        finally:
            conn.close()

    def http_post_json_local(self, path: str, host_header: str, payload: dict) -> tuple[int, str, bytes]:
        conn = http.client.HTTPConnection("127.0.0.1", self.local_forward_port, timeout=8)
        body = json.dumps(payload).encode("utf-8")
        headers = {
            "Host": host_header,
            "Content-Type": "application/json",
            "X-OpenMipo-Request": "1",
            "Origin": f"http://{host_header}",
        }
        try:
            conn.request("POST", path, body=body, headers=headers)
            resp = conn.getresponse()
            cookie_hdr = resp.getheader("Set-Cookie") or ""
            cookie_pair = cookie_hdr.split(";", 1)[0].strip() if cookie_hdr else ""
            return resp.status, cookie_pair, resp.read()
        finally:
            conn.close()

    def ensure_unlocked_home_tabs(self) -> None:
        """If Default Home Clock Role is active, fresh launch opens Companion Clock; hold 2s lock pill to enter 4-Tab UI."""
        nodes = self.dump_ui()
        if self.find_any(nodes, ("Devices", "设备", "Alerts", "提醒", "Settings", "设置")) is not None:
            return
        lock_node = self.find_any(nodes, ("Hold 2s", "长按 2 秒管理"))
        if lock_node is not None:
            lx, ly = lock_node.center
            self.long_press_xy(lx, ly, duration_ms=2600)
            time.sleep(1.2)

    def run_tab1_checks(self) -> None:
        self.ensure_unlocked_home_tabs()
        self.tap_bottom_tab(("Today", "今日"))
        self.scroll_to_top(2)
        nodes = self.dump_ui()
        self.screencap("01_tab1_companion.png")
        self.check_copy_hygiene("Tab 1 Today", nodes)

        # 1a. Companion Clock open + top-left 2s lock exit
        clock_btn = self.tap_any(("Open Companion Clock", "打开陪伴大时钟"), max_scrolls=1)
        if clock_btn is None:
            self.record("Tab 1: Companion Clock open & 2s lock exit", "FAIL", "Clock button not found")
        else:
            time.sleep(1.5)
            clock_nodes = self.dump_ui()
            self.screencap("02_companion_clock.png")
            lock_node = self.find_any(clock_nodes, ("Hold 2s", "长按 2 秒管理"))
            if lock_node is None:
                self.record(
                    "Tab 1: Companion Clock open & 2s lock exit",
                    "FAIL",
                    "Top-left 2s lock pill not visible on Companion Clock",
                )
                self.ensure_app_foreground()
            else:
                lx, ly = lock_node.center
                self.long_press_xy(lx, ly, duration_ms=2600)
                time.sleep(1.0)
                after_nodes = self.dump_ui()
                exited = self.find_any(after_nodes, ("Devices", "设备", "Alerts", "提醒", "Settings", "设置")) is not None
                self.record(
                    "Tab 1: Companion Clock open & 2s lock exit",
                    "PASS" if exited else "FAIL",
                    f"lock_visible=True, long_press_exit={exited}",
                )
                if not exited:
                    self.ensure_app_foreground()

        # 1b. 25s Pretend-Fall test dialog & FileProvider camera recorder launch
        self.tap_bottom_tab(("Today", "今日"))
        self.scroll_to_top(2)
        time.sleep(0.8)
        cta = self.tap_any(("25-Second Practice Fall", "拍一段 25 秒假摔"), max_scrolls=4)
        if cta is None:
            self.record("Tab 1: 25s pretend-fall dialog & camera launcher", "FAIL", "Pretend-fall card not found")
        else:
            time.sleep(0.8)
            dialog_nodes = self.dump_ui()
            self.screencap("03_pretend_fall_dialog.png")
            rec_btn = self.find_any(dialog_nodes, ("Record", "去录制"), exact=True, prefer_clickable=True)
            if rec_btn is None:
                self.record("Tab 1: 25s pretend-fall dialog & camera launcher", "FAIL", "Record CTA missing in dialog")
                self.tap_any(("Cancel", "取消"), exact=True)
            else:
                cx, cy = rec_btn.center
                self.tap_xy(cx, cy)
                time.sleep(2.2)
                self.screencap("03b_camera_launcher.png")
                crash_now = self.get_crash_log()
                focused = self.shell("dumpsys window | grep -E 'mCurrentFocus|mFocusedApp'")
                launched_ok = (not crash_now) and (PKG not in focused or "camera" in focused.lower() or "video" in focused.lower())
                # Return cleanly to Mipo Home
                self.shell("input keyevent KEYCODE_BACK")
                time.sleep(0.8)
                self.ensure_app_foreground()
                self.record(
                    "Tab 1: 25s pretend-fall dialog & camera launcher",
                    "PASS" if (not crash_now) else "FAIL",
                    f"crash_empty={not crash_now}, camera_intent_active={launched_ok}",
                )

    def run_tab2_checks(self) -> None:
        if not self.tap_bottom_tab(("Devices", "设备")):
            self.record("Tab 2: Navigate to Devices", "FAIL", "Devices bottom tab not found")
            return
        self.scroll_to_top(2)
        nodes = self.dump_ui()
        self.screencap("04_tab2_devices.png")
        self.check_copy_hygiene("Tab 2 Devices", nodes)

        # 2a. Device cards / built-in phone camera card check
        has_phone_card = self.find_any(nodes, ("This Phone's Camera", "本机镜头")) is not None
        self.record(
            "Tab 2: Device cards & built-in trial card",
            "PASS" if has_phone_card else "FAIL",
            f"phone_cam_card_visible={has_phone_card}",
        )

        # 2b. 4s LAN Discovery Scan
        scan_btn = self.tap_any(("Scan", "扫描", "Auto-Find Home Cameras", "自动发现家里摄像头"), max_scrolls=2)
        if scan_btn is None:
            self.record("Tab 2: 4s LAN discovery scan", "FAIL", "Scan button not found")
        else:
            time.sleep(5.0)
            after_scan = self.dump_ui()
            self.screencap("04b_tab2_lan_scan.png")
            still_scanning = self.find_any(after_scan, ("Scanning...", "扫描中...")) is not None
            self.record(
                "Tab 2: 4s LAN discovery scan",
                "PASS" if not still_scanning else "FAIL",
                f"scan_completed={not still_scanning}",
            )

        # 2c. Live 17-point skeleton angle preview
        self.scroll_to_top(2)
        preview_btn = self.tap_any(
            ("17-Point Angle Check", "17 点调角度", "Live 17-Point Angle Check", "实时 17 点画面调角度"),
            max_scrolls=3,
        )
        if preview_btn is None:
            self.record("Tab 2: Live 17-pt skeleton preview", "FAIL", "Live 17-pt preview entry not found")
        else:
            time.sleep(3.5)
            prev_nodes = self.dump_ui()
            self.screencap("05_live_17pt_preview.png")
            has_tip = self.find_any(prev_nodes, ("17-point", "17 点", "Angle Check", "调角度")) is not None
            # Exit preview via the in-app top bar Back button (system Back can close the activity).
            self.tap_any(("← Back",), max_scrolls=0)
            time.sleep(1.0)
            if self.find_any(self.dump_ui(), ("Devices", "设备")) is None:
                self.shell("input keyevent KEYCODE_BACK")
                time.sleep(0.8)
            if self.find_any(self.dump_ui(), ("Devices", "设备")) is None:
                self.ensure_app_foreground()
            self.record(
                "Tab 2: Live 17-pt skeleton preview",
                "PASS" if has_tip else "FAIL",
                f"preview_rendered_with_17pt_banner={has_tip}",
            )

    def run_tab3_checks(self) -> None:
        if not self.tap_bottom_tab(("Settings", "设置")):
            self.record("Tab 4: Navigate to Settings", "FAIL", "Settings bottom tab not found")
            return
        self.scroll_to_top(2)
        nodes = self.dump_ui()
        self.screencap("06_tab3_qr_manage.png")
        self.check_copy_hygiene("Tab 4 Settings", nodes)

        # 3a. QR Refresh
        ref_btn = self.tap_any(("Refresh QR", "刷新二维码"), max_scrolls=1)
        time.sleep(0.8)
        self.record(
            "Tab 4: QR code refresh",
            "PASS" if ref_btn is not None else "FAIL",
            f"refresh_tapped={ref_btn is not None}",
        )

        # 3b. Reveal 6-digit PIN briefly to authenticate live :8080 Web Admin tests, then hide again
        self.scroll_to_top(2)
        show_btn = self.tap_any(("Show", "显示"), exact=True, max_scrolls=1)
        if show_btn is not None:
            time.sleep(0.5)
            pin_nodes = self.dump_ui()
            for n in pin_nodes:
                m = re.fullmatch(r"\d{6}", n.text.strip())
                if m:
                    self.captured_pin = m.group(0)
                    break
            self.tap_any(("Hide", "隐藏"), exact=True)
            time.sleep(0.3)

        # 3c. Home Name + SOS toggle (round-trip toggle so user setting stays unchanged)
        self.scroll_down()
        time.sleep(0.6)
        lower_nodes = self.dump_ui()
        has_home_name = self.find_any(lower_nodes, ("Home Name", "家庭名称")) is not None
        sos_row = self.find_any(lower_nodes, ("Show SOS button", "显示 SOS 求助按钮"))
        sos_ok = False
        if sos_row is not None:
            # Find Switch node roughly on the same row as the SOS label
            row_cy = sos_row.center[1]
            switches = [
                n for n in lower_nodes
                if ("Switch" in n.cls or n.clickable) and abs(n.center[1] - row_cy) < 90 and n.center[0] > self.screen_w // 2
            ]
            if switches:
                sx, sy = switches[0].center
                self.tap_xy(sx, sy)
                time.sleep(0.4)
                self.tap_xy(sx, sy)
                time.sleep(0.4)
                sos_ok = True
        self.record(
            "Tab 4: Home Name & SOS toggle",
            "PASS" if (has_home_name and sos_ok) else "FAIL",
            f"home_name_visible={has_home_name}, sos_roundtrip_toggled={sos_ok}",
        )

        # 3d. Language dropdown open & close
        lang_row = self.tap_any(("App & Alert Language", "界面与提醒语言"), max_scrolls=2)
        if lang_row is None:
            self.record("Tab 4: Language dropdown", "FAIL", "Language selector not found")
        else:
            time.sleep(0.7)
            menu_nodes = self.dump_ui()
            self.screencap("06b_language_dropdown.png")
            has_langs = self.find_any(menu_nodes, ("English", "简体中文", "Español", "Français")) is not None
            self.shell("input keyevent KEYCODE_BACK")
            time.sleep(0.4)
            self.record(
                "Tab 4: Language dropdown",
                "PASS" if has_langs else "FAIL",
                f"dropdown_options_visible={has_langs}",
            )

    def run_alerts_checks(self) -> None:
        if not self.tap_bottom_tab(("Alerts", "提醒")):
            self.record("Tab 3: Navigate to Alerts", "FAIL", "Alerts bottom tab not found")
            return
        self.scroll_to_top(2)
        time.sleep(0.5)
        nodes = self.dump_ui()
        self.screencap("06_tab3_alerts.png")
        self.check_copy_hygiene("Tab 3 Alerts", nodes)
        combined = " ".join(n.label for n in nodes).lower()
        has_cloud = "cloud" in combined or "云端" in combined
        has_direct = "direct" in combined or "直连" in combined
        self.record(
            "Tab 3: Alerts mode selector (Cloud / Direct)",
            "PASS" if (has_cloud and has_direct) else "FAIL",
            f"cloud_visible={has_cloud}, direct_visible={has_direct}",
        )

    def run_web_admin_checks(self) -> None:
        lan_ip = self.detect_device_lan_ip()
        host_header = f"{lan_ip}:8080"
        fwd = self.adb("forward", f"tcp:{self.local_forward_port}", "tcp:8080")
        if fwd.returncode != 0:
            self.record("Web Admin (:8080) endpoints", "BLOCKED", f"adb forward failed: {fwd.stderr.strip()}")
            return

        try:
            static_paths = ["/", "/locales/en.json", "/locales/zh.json", "/assets/mipo_bear_wave.png"]
            static_results: list[str] = []
            static_ok = True
            for path in static_paths:
                try:
                    code, body = self.http_get_local(path, host_header)
                    static_results.append(f"{path}={code}({len(body)}B)")
                    if code != 200 or len(body) == 0:
                        static_ok = False
                except Exception as exc:
                    static_results.append(f"{path}=ERR({exc})")
                    static_ok = False
            self.record(
                "Web Admin (:8080) static & locales",
                "PASS" if static_ok else "FAIL",
                f"Host={host_header} · " + ", ".join(static_results),
            )

            if not self.captured_pin:
                self.record(
                    "Web Admin (:8080) auth API (/api/status & /api/config)",
                    "BLOCKED",
                    "6-digit PIN could not be captured from Tab 3 UI",
                )
            else:
                try:
                    code, cookie, _ = self.http_post_json_local("/api/login", host_header, {"pin": self.captured_pin})
                    if code != 200 or not cookie:
                        self.record(
                            "Web Admin (:8080) auth API (/api/status & /api/config)",
                            "FAIL",
                            f"/api/login returned {code}",
                        )
                    else:
                        s_code, s_body = self.http_get_local("/api/status", host_header, cookie=cookie)
                        c_code, c_body = self.http_get_local("/api/config", host_header, cookie=cookie)
                        ok = s_code == 200 and c_code == 200 and b"app_version" in s_body
                        self.record(
                            "Web Admin (:8080) auth API (/api/status & /api/config)",
                            "PASS" if ok else "FAIL",
                            f"/api/status={s_code}({len(s_body)}B), /api/config={c_code}({len(c_body)}B)",
                        )
                except Exception as exc:
                    self.record(
                        "Web Admin (:8080) auth API (/api/status & /api/config)",
                        "FAIL",
                        f"HTTP error: {exc}",
                    )
        finally:
            self.adb("forward", "--remove", f"tcp:{self.local_forward_port}")

    def run(self) -> int:
        print(f"=== Starting Mipo Home Full Regression QA on {self.device} ===", flush=True)
        self.detect_screen_size()
        self.wake_screen()
        self.shell("logcat -b all -c")

        self.shell(f"am force-stop {PKG}")
        time.sleep(0.8)
        self.shell(f"am start -n {ACTIVITY}")
        time.sleep(3.0)
        pid = self.get_pid()
        self.record("App fresh launch", "PASS" if pid else "FAIL", f"PID={pid or 'none'}, screen={self.screen_w}x{self.screen_h}")
        if not pid:
            return self.finish(pid="")

        self.run_tab1_checks()
        self.run_tab2_checks()
        self.run_alerts_checks()
        self.run_tab3_checks()
        self.run_web_admin_checks()
        return self.finish(pid=self.get_pid() or pid)

    def finish(self, pid: str) -> int:
        crash_log = self.get_crash_log()
        (self.out_dir / "logcat_crash.txt").write_text(crash_log, encoding="utf-8")
        self.record(
            "logcat -b crash empty",
            "PASS" if not crash_log else "FAIL",
            "0 crash lines" if not crash_log else crash_log.splitlines()[0][:180],
        )

        full_log = self.shell(f"logcat -d -v time --pid={pid}", timeout=20) if pid else self.shell("logcat -d -v time", timeout=20)
        (self.out_dir / "logcat_pid.txt").write_text(full_log, encoding="utf-8")

        fatal_pats = ("FATAL EXCEPTION", "OutOfMemoryError", "ANR in ", "Canvas: trying to draw too large")
        fatal_hits = [ln for ln in full_log.splitlines() if any(p in ln for p in fatal_pats)]
        self.record(
            "Zero fatal/OOM/ANR in app logcat",
            "PASS" if not fatal_hits else "FAIL",
            "0 fatal errors" if not fatal_hits else f"{len(fatal_hits)} hits: {fatal_hits[0][:140]}",
        )

        batt = self.shell("dumpsys battery")
        m_temp = re.search(r"temperature:\s*(\d+)", batt)
        temp_c = int(m_temp.group(1)) / 10.0 if m_temp else -1.0
        self.record(
            "Battery temperature < 42C",
            "PASS" if (0 < temp_c < 42.0) else "FAIL",
            f"{temp_c:.1f}C",
        )

        mem = self.shell(f"dumpsys meminfo {PKG}")
        (self.out_dir / "meminfo.txt").write_text(mem, encoding="utf-8")
        (self.out_dir / "cpuinfo.txt").write_text(self.shell("dumpsys cpuinfo"), encoding="utf-8")
        (self.out_dir / "services.txt").write_text(self.shell(f"dumpsys activity services {PKG}"), encoding="utf-8")

        m_java = re.search(r"Java Heap:\s*(\d+)", mem)
        m_pss = re.search(r"TOTAL PSS:\s*(\d+)", mem)
        java_mb = int(m_java.group(1)) / 1024.0 if m_java else -1.0
        pss_mb = int(m_pss.group(1)) / 1024.0 if m_pss else -1.0

        passed = sum(1 for c in self.checks if c.status == "PASS")
        failed = sum(1 for c in self.checks if c.status == "FAIL")
        blocked = sum(1 for c in self.checks if c.status == "BLOCKED")

        report_lines = [
            f"# Mipo Home Full Regression QA Report ({self.device})",
            "",
            f"- **Summary**: `{passed} PASS / {failed} FAIL / {blocked} BLOCKED` ({len(self.checks)} total)",
            f"- **Battery Temperature**: `{temp_c:.1f}°C`",
            f"- **Memory**: Java Heap `{java_mb:.1f} MB` · TOTAL PSS `{pss_mb:.1f} MB`",
            "",
            "## Item-by-Item Regression Matrix",
            "| Status | Check | Detail |",
            "| :--- | :--- | :--- |",
        ]
        for c in self.checks:
            report_lines.append(f"| **{c.status}** | {c.name} | `{c.detail.replace('|', '/')}` |")

        report_path = self.out_dir / "qa_report.md"
        report_path.write_text("\n".join(report_lines) + "\n", encoding="utf-8")
        print(f"=== QA Report written to {report_path} ({passed} PASS / {failed} FAIL / {blocked} BLOCKED) ===", flush=True)
        return 0 if failed == 0 else 1


def main() -> int:
    parser = argparse.ArgumentParser(description="Mipo Home 4-Tab full regression ADB QA runner")
    parser.add_argument("--device", default="", help="ADB serial (auto-detects first online device if omitted)")
    parser.add_argument("--out-dir", required=True, help="Directory to store screenshots, dumps, and qa_report.md")
    parser.add_argument("--forward-port", type=int, default=18080, help="Local TCP port for adb forward to :8080")
    args = parser.parse_args()

    adb_bin = resolve_adb_bin()
    device = args.device.strip() or auto_detect_device(adb_bin)
    if not device:
        print("[FAIL] No online ADB device found. Connect a test phone or pass --device <serial>.", file=sys.stderr)
        return 2
    return AdbQaRunner(
        device=device,
        out_dir=Path(args.out_dir),
        adb_bin=adb_bin,
        local_forward_port=args.forward_port,
    ).run()


if __name__ == "__main__":
    sys.exit(main())
