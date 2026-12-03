#!/usr/bin/env python3
"""Exercise the production lip-sync setter with live-connection boundary fakes."""
from pathlib import Path
import json
import re
import subprocess
import sys

ROOT = Path(__file__).resolve().parents[1]
source = ROOT / "src/org/lineageos/device/DeviceSettings"
model = (source / "audioshare/AudioShareViewModel.kt").read_text()
screen = (source / "ui/audioshare/AudioShareScreen.kt").read_text()
out = Path(sys.argv[2]).resolve()
out.mkdir(parents=True, exist_ok=False)
method = re.search(r"    private fun applyLipsync\([\s\S]*?\n    \}", model)
assert method, "shared lip-sync setter exists"
code = r'''
class Adapter(var isEnabled: Boolean = true)
class Device(var connected: Boolean = true)
object SystemProperties {
    val writes = mutableListOf<String>(); var fail = false
    fun set(key: String, value: String) {
        if (fail) error("property unavailable")
        writes.add(value)
    }
}
object Log { fun e(tag: String, message: String, error: Throwable) {} }
class Prefs {
    var writes = 0
    fun edit() = this
    fun putString(key: String, value: String) = this
    fun apply() { writes++ }
}
class Handler { fun postDelayed(task: () -> Unit, delay: Long) {} }
class Harness {
    var masterOn = true; var adapter: Adapter? = Adapter()
    var starting = false; var stopping = false
    var connectedList = listOf(Device())
    var lipsyncOn = true; var lipsyncMode = "auto"
    val prefs = Prefs(); val handler = Handler()
    val TAG = "test"; val PROP_LIPSYNC = "lipsync"; val KEY_LIPSYNC_MODE = "mode"
    fun publish() {}
    fun isA2dpConnected(device: Device) = device.connected
    fun apply(on: Boolean, mode: String = "manual") = applyLipsync(on, mode)
''' + method.group() + r'''
}
fun main() {
    var passed = 0
    for (master in listOf(false, true)) for (bt in listOf(false, true))
    for (connected in listOf(false, true)) for (starting in listOf(false, true))
    for (stopping in listOf(false, true)) {
        SystemProperties.writes.clear()
        val h = Harness().apply {
            masterOn = master; adapter!!.isEnabled = bt
            connectedList = if (connected) listOf(Device()) else emptyList()
            this.starting = starting; this.stopping = stopping
        }
        h.apply(false)
        val allowed = master && bt && connected && !starting && !stopping
        check(SystemProperties.writes.size == if (allowed) 1 else 0) {
            "master=$master bt=$bt connected=$connected starting=$starting stopping=$stopping"
        }
        check(h.prefs.writes == if (allowed) 1 else 0)
        check(h.lipsyncOn == !allowed)
        passed++
    }
    for (missingAdapter in listOf(false, true)) {
        SystemProperties.writes.clear()
        val h = Harness().apply {
            if (missingAdapter) adapter = null else connectedList = listOf(Device(false))
        }
        h.apply(false)
        check(SystemProperties.writes.isEmpty() && h.lipsyncOn && h.prefs.writes == 0)
        passed++
    }
    SystemProperties.writes.clear()
    val idle = Harness(); idle.apply(true)
    check(SystemProperties.writes == listOf("manual") && idle.lipsyncMode == "manual")
    passed++
    SystemProperties.fail = true
    val refused = Harness(); refused.apply(false)
    check(refused.lipsyncOn && refused.lipsyncMode == "auto" && refused.prefs.writes == 0)
    passed++
    println("Lip-sync cases passed: $passed")
}
'''
(out / "Tests.kt").write_text(code)
command = json.loads(Path(sys.argv[1]).read_text())
stdlib = next(p for p in command[command.index("-classpath") + 1].split(":")
              if p.endswith("kotlin-stdlib-2.2.10.jar"))
command = command[:command.index("-d") + 2]
command[command.index("-d") + 1] = str(out / "classes")
command[command.index("-classpath") + 1] = stdlib
command = [v for v in command if not v.startswith("-Xplugin=")]
command.append(str(out / "Tests.kt"))
for name, cmd in (("compile", command), ("tests", [command[0], "-cp",
                  str(out / "classes") + ":" + stdlib, "TestsKt"])):
    result = subprocess.run(cmd, capture_output=True, text=True)
    (out / f"{name}-command.json").write_text(json.dumps(cmd, indent=2))
    (out / f"{name}.log").write_text(result.stdout + result.stderr)
    (out / f"{name}-result.json").write_text(json.dumps({"exit_code": result.returncode}))
    print(name, result.returncode)
    print(result.stdout + result.stderr)
    if result.returncode:
        raise SystemExit(result.returncode)

assert "val lipsyncReady = ready && s.connected.isNotEmpty()" in screen
assert "vm::setLipsync, enabled = lipsyncReady" in screen
assert "Pick.LipsyncMode }, enabled = lipsyncReady && s.lipsyncOn" in screen
assert "LivePill" not in screen and "audio_share_live" not in screen
print("Lip-sync UI contracts passed: 4")
