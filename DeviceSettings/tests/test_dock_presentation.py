#!/usr/bin/env python3
"""Exercise production fade scheduling and drag-shadow drawing with host boundary fakes.

Usage: test_dock_presentation.py <kotlin-command.json> <output-directory>
Compose rendering, accessibility and native drag delivery require device checks.
"""
from pathlib import Path
import json
import re
import subprocess
import sys

source = (Path(__file__).resolve().parents[1] /
          'src/org/lineageos/device/DeviceSettings/dock/SmartDockService.kt').read_text()
out = Path(sys.argv[2]).resolve()
out.mkdir(parents=True, exist_ok=False)


def block(pattern):
    match = re.search(pattern, source)
    assert match, pattern
    start = source.index('{', match.start())
    end, depth = start + 1, 1
    while depth:
        depth += (source[end] == '{') - (source[end] == '}')
        end += 1
    return source[match.start():end]


code = '''import kotlin.math.roundToInt
class Point(var x:Int=0,var y:Int=0) {fun set(x:Int,y:Int) {this.x=x;this.y=y}}
class Canvas {
 var factor=1f;var saved=0;var restores=0
 fun save():Int {saved++;return saved}
 fun scale(x:Float,y:Float) {check(x==y);factor=x}
 fun restoreToCount(v:Int) {check(v==saved);restores++}
}
class View(val width:Int=1,val height:Int=1) {
 var alpha=1f;var drawScale=0f
 fun animate()=Animator(this)
 fun draw(c:Canvas) {drawScale=c.factor}
 open class DragShadowBuilder(v:View) {
  open fun onProvideShadowMetrics(size:Point,touch:Point) {}
  open fun onDrawShadow(canvas:Canvas) {}
 }
}
class Animator(val v:View) {
 fun cancel() {}
 fun alpha(a:Float)=apply {v.alpha=a}
 fun setDuration(t:Long)=this
 fun start() {}
}
class Handler {
 var pending:Runnable?=null;var delay=0L
 fun removeCallbacks(r:Runnable) {if(pending===r) pending=null}
 fun postDelayed(r:Runnable,t:Long) {pending=r;delay=t}
 fun run() {val r=pending;pending=null;r?.run()}
}
class Prefs {var transparency=50;fun getInt(k:String,d:Int)=transparency}
class FadeHarness {
 var pillHandle:View?=View();val handler=Handler();val prefs=Prefs()
 var autoFade=false;var isShelfExpanded=false;var isActiveDragSession=false
 var handlePressed=false;var quickGesture=false;var takingScreenshot=false
 val KEY_FADE_TRANSPARENCY="fade"
 fun reset()=resetHandleFadeTimer()
}
'''
fade = block(r'    private val fadeHandleTask = Runnable')
reset = block(r'    private fun resetHandleFadeTimer\(')
code = code.replace(' fun reset()=resetHandleFadeTimer()\n}',
                    ' fun reset()=resetHandleFadeTimer()\n' + fade + '\n' + reset + '\n}')
code += block(r'internal class DockDragShadow\(')
code += '''
fun main() {
 var passed=0
 fun test(name:String,body:()->Unit) {body();passed++;println("PASS "+name)}
 val h=FadeHarness()
 test("fade defaults off") {h.reset();check(h.handler.pending==null && h.pillHandle!!.alpha==1f)}
 test("idle handle fades while shelf stays opaque") {
  h.autoFade=true;h.isShelfExpanded=true
  for(t in listOf(25,50,75)) {
   h.prefs.transparency=t;h.reset();check(h.handler.delay==3000L)
   h.handler.run();check(h.pillHandle!!.alpha==1f-t/100f)
  }
 }
 test("touch restores handle and restarts idle interval") {h.reset();check(h.pillHandle!!.alpha==1f && h.handler.pending!=null)}
 test("disabling fade cancels pending dimming") {h.autoFade=false;h.reset();h.handler.run();check(h.pillHandle!!.alpha==1f)}
 test("held pointer and quick controls cannot fade") {
  h.autoFade=true;h.handlePressed=true;h.reset();check(h.handler.pending==null)
  h.handlePressed=false;h.quickGesture=true;h.reset();check(h.handler.pending==null);h.quickGesture=false
 }
 test("drop and screenshot suspend fade") {
  h.isActiveDragSession=true;h.reset();check(h.handler.pending==null);h.isActiveDragSession=false
  h.takingScreenshot=true;h.reset();check(h.handler.pending==null);h.takingScreenshot=false
 }
 test("recheck state at timer delivery") {h.reset();h.handlePressed=true;h.handler.run();check(h.pillHandle!!.alpha==1f);h.handlePressed=false}
 test("shelf dismissal can rearm fade") {h.isShelfExpanded=false;h.reset();check(h.handler.pending!=null)}
 test("handle removal before timer is harmless") {h.pillHandle=null;h.handler.run()}
 for((w,v) in listOf(300 to 330,1000 to 20,20 to 2000,32 to 24,0 to 0)) {
  test("shadow metrics and drawing for ${w}x${v}") {
   val view=View(w,v);val shadow=DockDragShadow(view,160,112);val size=Point();val touch=Point()
   shadow.onProvideShadowMetrics(size,touch)
   check(size.x in 1..160 && size.y in 1..112 && touch.x==size.x/2 && touch.y==size.y/2)
   val c=Canvas();shadow.onDrawShadow(c);check(c.factor>0f && c.factor<=1f && c.restores==1)
   check(view.drawScale==c.factor)
   check(kotlin.math.abs(size.x-w.coerceAtLeast(1)*c.factor)<=0.51f)
   check(kotlin.math.abs(size.y-v.coerceAtLeast(1)*c.factor)<=0.51f)
   if(w==32) check(size.x==w && size.y==v)
  }
 }
 println("Checks passed: "+passed)
}
'''
(out / 'Tests.kt').write_text(code)
command = json.loads(Path(sys.argv[1]).read_text())
stdlib = next(p for p in command[command.index('-classpath') + 1].split(':')
              if p.endswith('kotlin-stdlib-2.2.10.jar'))
command = command[:command.index('-d') + 2]
command[command.index('-d') + 1] = str(out / 'classes')
command[command.index('-classpath') + 1] = stdlib
command = [v for v in command if not v.startswith('-Xplugin=')]
command.append(str(out / 'Tests.kt'))
for name, cmd in [('compile', command), ('tests', [command[0], '-cp',
                  str(out / 'classes') + ':' + stdlib, 'TestsKt'])]:
    result = subprocess.run(cmd, capture_output=True, text=True)
    (out / (name + '-command.json')).write_text(json.dumps(cmd, indent=2))
    (out / (name + '.log')).write_text(result.stdout + result.stderr)
    (out / (name + '-result.json')).write_text(json.dumps({'exit_code': result.returncode}))
    print(name, result.returncode)
    if result.returncode:
        print(result.stdout + result.stderr)
        raise SystemExit(result.returncode)
    if name == 'tests':
        print(result.stdout)
