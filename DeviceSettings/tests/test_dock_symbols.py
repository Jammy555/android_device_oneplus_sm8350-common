#!/usr/bin/env python3
"""Check the dock action, profile dial and hold-panel presentation contracts.

Usage: test_dock_symbols.py <kotlin-command.json> <output-directory>
Compose rendering and pointer accessibility still require device validation.
"""
from pathlib import Path
import json
import re
import subprocess
import sys


ROOT = Path(__file__).resolve().parents[1]
SOURCE = ROOT / "src/org/lineageos/device/DeviceSettings"
out = Path(sys.argv[2]).resolve()
out.mkdir(parents=True, exist_ok=False)
checks = []


def check(name, condition):
    checks.append({"name": name, "passed": bool(condition)})
    (out / "checks.json").write_text(json.dumps(checks, indent=2))
    assert condition, name


history = (SOURCE / "ui/dock/DockHistoryScreen.kt").read_text()
service = (SOURCE / "dock/SmartDockService.kt").read_text()
quick = (SOURCE / "dock/DockQuickControls.kt").read_text()
profile = (SOURCE / "ui/components/Profile.kt").read_text()
groups = (SOURCE / "ui/components/Groups.kt").read_text()
main = (SOURCE / "ui/main/MainScreen.kt").read_text()
shelf = (ROOT / "res/layout/dock_shelf_window.xml").read_text()

check("shared card defaults to full history presentation", "compact: Boolean = false" in history)
check("overlay opts into compact presentation", service.count("compact = true") == 1)
check("icon-only action keeps its spoken label", "contentDescription = label" in history)
check("full history can still draw action text", "if (!iconOnly)" in history)
check("compact card reacts to available width",
      "BoxWithConstraints" in history and "compactShelfCardDense(compact, maxWidth.value)" in history)
check("compact card uses translucent tint", "if (compact) 0.78f else 1f" in history)
check("narrow compact card reduces its leading tile", "if (dense) 40.dp else if (compact) 48.dp else 56.dp" in history)
check("narrow compact card reduces title typography",
      "if (dense) MaterialTheme.typography.bodyMedium else MaterialTheme.typography.titleMedium" in history)
check("quick controls no longer own screenshot action", "onScreenshot" not in quick)
check("quick controls header is gone", all(token not in quick for token in (
    "dock_controls_title", "dock_screenshot", "dock_close")))
check("quick-controls constructor has no screenshot callback",
      "DockQuickControls(this, windowManager)" in service)
check("handle double-tap screenshot remains",
      "KEY_DOUBLE_TAP_SCREENSHOT" in service and "takeDockScreenshot()" in service)
check("navigation rows accept an optional custom badge icon",
      "icon: (@Composable (Color) -> Unit)? = null" in groups and "icon = icon" in groups)
check("main Power Tools row uses live mode for its dial", "ProfileDial(s.mode" in main)
check("main Power Tools row omits redundant profile text",
      "profileLabel" not in main and "trailingText =" not in main)
check("main Power Tools dial retains spoken current profile",
      "stateDescription = profileDescription" in main and
      "Profiles.firstOrNull { it.mode == s.mode }?.labelRes" in main)
check("shelf close control is removed",
      "dock_shelf_btn_close" not in shelf and "dock_shelf_btn_close" not in service)
check("shelf header keeps its labels and count without action controls",
      'android:id="@+id/dock_shelf_badge"' in shelf and
      'android:text="@string/dock_title"' in shelf and 'android:text="@string/dock_recent"' in shelf and
      all(token not in shelf + service for token in (
          'dock_shelf_btn_all', 'dock_shelf_btn_clear', 'dock_history_toggle', 'dock_history_label')))
check("compact cards show previews only for images",
      'if (!compact || entry.kind == HistoryKind.Image) Leading(entry, compact, dense)' in history)
check("resize strip has a practical vertical target",
      'android:id="@+id/dock_shelf_resize_bar"' in shelf and
      'android:layout_height="32dp"' in shelf)
check("handle click suppression is scoped to an outside hit",
      "suppressNextPillClick" in service and "screenPointInBounds" in service)
check("handle click suppression outlives single-tap confirmation",
      "ViewConfiguration.getDoubleTapTimeout().toLong() + 100L" in service)

match = re.search(
    r"internal fun profileDialAngle\(mode: Int\): Float = when \(mode\) \{.*?\n\}",
    profile,
    re.S,
)
check("profile dial angle mapping exists", match is not None)

point_match = re.search(
    r"internal fun screenPointInBounds\(.*?\n\): Boolean = .*?\n",
    service,
    re.S,
)
check("screen point helper exists", point_match is not None)

dense_match = re.search(
    r"internal fun compactShelfCardDense\(.*?\n",
    history,
)
check("compact density helper exists", dense_match is not None)

test_source = """object PowerProfileUtil {
    const val MODE_BATTERY_SAVER = 0
    const val MODE_BALANCE = 1
    const val MODE_PERFORMANCE = 2
}
""" + match.group().replace("internal fun", "fun") + "\n" + \
    point_match.group().replace("internal fun", "fun") + "\n" + \
    dense_match.group().replace("internal fun", "fun") + """
fun main() {
    check(profileDialAngle(PowerProfileUtil.MODE_BATTERY_SAVER) == 220f)
    check(profileDialAngle(PowerProfileUtil.MODE_BALANCE) == 270f)
    check(profileDialAngle(PowerProfileUtil.MODE_PERFORMANCE) == 320f)
    check(profileDialAngle(99) == 270f)
    check(screenPointInBounds(15f, 25f, 10, 20, 20, 30))
    check(!screenPointInBounds(30f, 25f, 10, 20, 20, 30))
    check(!screenPointInBounds(15f, 50f, 10, 20, 20, 30))
    check(!screenPointInBounds(10f, 20f, 10, 20, 0, 30))
    check(!compactShelfCardDense(false, 200f))
    check(compactShelfCardDense(true, 224f))
    check(compactShelfCardDense(true, 259.9f))
    check(!compactShelfCardDense(true, 260f))
    check(!compactShelfCardDense(true, 320f))
    println("Checks passed: 13")
}
"""
(out / "Tests.kt").write_text(test_source)

command = json.loads(Path(sys.argv[1]).read_text())
stdlib = next(path for path in command[command.index("-classpath") + 1].split(":")
              if path.endswith("kotlin-stdlib-2.2.10.jar"))
command = command[:command.index("-d") + 2]
command[command.index("-d") + 1] = str(out / "classes")
command[command.index("-classpath") + 1] = stdlib
command = [value for value in command if not value.startswith("-Xplugin=")]
command.append(str(out / "Tests.kt"))

for name, cmd in (("compile", command), ("tests", [command[0], "-cp",
                  str(out / "classes") + ":" + stdlib, "TestsKt"])):
    result = subprocess.run(cmd, capture_output=True, text=True)
    (out / f"{name}-command.json").write_text(json.dumps(cmd, indent=2))
    (out / f"{name}.log").write_text(result.stdout + result.stderr)
    (out / f"{name}-result.json").write_text(json.dumps({"exit_code": result.returncode}))
    print(name, result.returncode)
    if result.returncode:
        print(result.stdout + result.stderr)
        raise SystemExit(result.returncode)
    if name == "tests":
        print(result.stdout)
