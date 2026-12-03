#!/usr/bin/env python3
"""Check File Dock velocity mapping and progressive platform blur reveal."""
from pathlib import Path
import json
import re
import subprocess
import sys

ROOT = Path(__file__).resolve().parents[1]
service = (ROOT / "src/org/lineageos/device/DeviceSettings/dock/SmartDockService.kt").read_text()
background = (ROOT / "src/org/lineageos/device/DeviceSettings/dock/DockPanelBackground.kt").read_text()
quick = (ROOT / "src/org/lineageos/device/DeviceSettings/dock/DockQuickControls.kt").read_text()
out = Path(sys.argv[2]).resolve()
out.mkdir(parents=True, exist_ok=False)


def check(name, condition):
    if not condition:
        raise AssertionError(name)
    print("PASS", name)


check("handle tracks pointer velocity", all(token in service for token in (
    "VelocityTracker.obtain()", "addMovement(event)", "computeCurrentVelocity(1000)", ".xVelocity")))
check("release velocity reaches shelf reveal",
      "dockRevealMotion(inwardVelocityDpPerSecond)" in service and
      "openShelf(false, inwardVelocityDpPerSecond)" in service)
check("tap keeps default reveal motion", "toggleShelfWindow(inwardVelocityDpPerSecond: Float = 0f)" in service)
check("shelf blur reveal uses motion duration",
      "revealDurationMs = motion.durationMs" in service)
check("platform blur radius reveals progressively",
      "ValueAnimator.ofInt(0, targetRadius)" in background and
      "background.setBlurRadius(value)" in background)
check("progressive blur remains opt-in",
      "revealDurationMs: Long = 0L" in background and
      "revealDurationMs" not in quick)

data = re.search(r"internal data class DockRevealMotion[^\n]+", service)
helper = re.search(r"internal fun dockRevealMotion\([\s\S]*?\n\}", service)
check("pure reveal motion helper exists", data is not None and helper is not None)
listener = re.search(r"object : GestureDetector.SimpleOnGestureListener\(\) \{[\s\S]*?\n        \}", service)
check("handle gesture listener exists", listener is not None)
code = "import kotlin.math.roundToInt\n" + data.group() + "\n" + helper.group() + r'''
class MotionEvent(val actionMasked: Int) {
    companion object { const val ACTION_UP = 1 }
}
object GestureDetector {
    open class SimpleOnGestureListener {
        open fun onDown(event: MotionEvent) = false
        open fun onSingleTapUp(event: MotionEvent) = false
        open fun onSingleTapConfirmed(event: MotionEvent) = false
        open fun onDoubleTap(event: MotionEvent) = false
        open fun onDoubleTapEvent(event: MotionEvent) = false
    }
}
class Pill { var clicks = 0; fun performClick() { clicks++ } }
class Prefs {
    var screenshot = true
    fun getBoolean(key: String, default: Boolean) = screenshot
}
class TapHarness {
    val pill = Pill(); val prefs = Prefs()
    val KEY_DOUBLE_TAP_SCREENSHOT = "screenshot"
    var quickGesture = false; var isPillDragging = false; var takingScreenshot = false; var allowed = true
    var screenshots = 0
    fun canShow() = allowed
    fun takeDockScreenshot() { screenshots++ }
    val listener =
''' + listener.group() + r'''
}
fun testTapTiming() {
    val up = MotionEvent(MotionEvent.ACTION_UP)
    val h = TapHarness()
    h.listener.onSingleTapUp(up)
    check(h.pill.clicks == 0) { "with double-tap screenshot enabled, tap-up must wait for confirmation" }
    h.listener.onSingleTapConfirmed(up)
    check(h.pill.clicks == 1) { "confirmed single tap must open shelf" }
    h.listener.onDoubleTap(up); h.listener.onDoubleTapEvent(up)
    check(h.screenshots == 1 && h.pill.clicks == 1)
    val noScreenshot = TapHarness().apply { prefs.screenshot = false }
    noScreenshot.listener.onSingleTapUp(up)
    check(noScreenshot.pill.clicks == 1) { "with double-tap screenshot disabled, tap-up opens immediately" }
    noScreenshot.listener.onSingleTapConfirmed(up)
    check(noScreenshot.pill.clicks == 1) { "confirmation must not double-trigger click" }
    noScreenshot.listener.onDoubleTapEvent(up)
    check(noScreenshot.pill.clicks == 2 && noScreenshot.screenshots == 0)
    for (blockedBy in 0..3) {
        val blocked = TapHarness().apply {
            quickGesture = blockedBy == 0
            allowed = blockedBy != 1
            isPillDragging = blockedBy == 2
            takingScreenshot = blockedBy == 3
        }
        blocked.listener.onSingleTapConfirmed(up)
        check(blocked.pill.clicks == 0)
    }
    for (dragging in listOf(true, false)) {
        val blocked = TapHarness().apply { isPillDragging = dragging; quickGesture = !dragging }
        blocked.listener.onDoubleTapEvent(up)
        check(blocked.screenshots == 0)
    }
    println("Tap cases passed: 10")
}
fun main() {
    fun expect(velocity: Float, duration: Long, overshoot: Float) {
        val motion = dockRevealMotion(velocity)
        check(motion.durationMs == duration) { "$velocity: ${motion.durationMs}" }
        check(kotlin.math.abs(motion.overshoot - overshoot) < 0.001f) {
            "$velocity: ${motion.overshoot}"
        }
    }
    expect(-100f, 260L, 1.05f)
    expect(0f, 260L, 1.05f)
    expect(2000f, 220L, 1.275f)
    expect(4000f, 180L, 1.5f)
    expect(8000f, 180L, 1.5f)
    println("Motion cases passed: 5")
    testTapTiming()
}
'''
(out / "Tests.kt").write_text(code)
command = json.loads(Path(sys.argv[1]).read_text())
stdlib = next(p for p in command[command.index("-classpath") + 1].split(":")
              if p.endswith("kotlin-stdlib-2.2.10.jar"))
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
