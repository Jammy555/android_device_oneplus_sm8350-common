#!/usr/bin/env python3
"""Exercise actual shelf resize/bounds methods with host window and preference boundaries."""
from pathlib import Path
import json
import re
import subprocess
import sys

assert len(sys.argv) == 3
root = Path(__file__).resolve().parents[1]
source = (root / 'src/org/lineageos/device/DeviceSettings/dock/SmartDockService.kt').read_text()
out = Path(sys.argv[2]).resolve()
out.mkdir(parents=True, exist_ok=False)


def method(name):
    match = re.search(r'    private fun ' + name + r'\(', source)
    assert match, name
    start = source.index('{', match.start())
    end, depth = start + 1, 1
    while depth:
        depth += (source[end] == '{') - (source[end] == '}')
        end += 1
    return source[match.start():end]


code = r'''
import kotlin.math.*
class Edge(val left:Int=0,val top:Int=24,val right:Int=0,val bottom:Int=24)
class WindowInsets(val edge:Edge) {
 fun getInsets(mask:Int)=edge
 object Type {fun systemBars()=1;fun ime()=2;fun displayCutout()=4}
}
class Parent {fun requestDisallowInterceptTouchEvent(value:Boolean) {}}
class View {
 val parent=Parent();var isAttachedToWindow=true;var clicks=0
 var listener:((View,MotionEvent)->Boolean)?=null
 fun setOnTouchListener(value:(View,MotionEvent)->Boolean) {listener=value}
 fun performClick() {clicks++}
 fun event(action:Int,x:Float=0f,y:Float=0f)=listener!!(this,MotionEvent(action,x,y))
}
class MotionEvent(val action:Int,val rawX:Float,val rawY:Float) {
 companion object {const val ACTION_DOWN=0;const val ACTION_UP=1;const val ACTION_MOVE=2;const val ACTION_CANCEL=3}
}
object ViewConfiguration {fun get(ctx:Any)=Config();class Config {val scaledTouchSlop=8}}
class WindowManager {
 class LayoutParams(var width:Int=300,var height:Int=330,var x:Int=12,var y:Int=70)
 class Metrics(var windowInsets:WindowInsets=WindowInsets(Edge()))
 val currentWindowMetrics=Metrics();var updates=0
 fun updateViewLayout(view:View,params:LayoutParams) {check(view.isAttachedToWindow);updates++}
}
class Prefs {
 val values=mutableMapOf("width" to 300,"height" to 330);var writes=0
 fun getInt(key:String,default:Int)=values[key]?:default
 fun edit()=Editor(this)
 class Editor(val prefs:Prefs) {
  private val pending=mutableMapOf<String,Int>()
  fun putInt(key:String,value:Int)=apply {pending[key]=value}
  fun apply() {prefs.values.putAll(pending);prefs.writes++}
 }
}
class Resources {val displayMetrics=Metrics();class Metrics {var density=1f}}
class Harness {
 val prefs=Prefs();val windowManager=WindowManager();val resources=Resources()
 var shelfWindow:View?=View();var shelfParams:WindowManager.LayoutParams?=WindowManager.LayoutParams()
 var screenWidth=400;var screenHeight=900;var isRightEdge=false;var contextual=false
 var outgoing=false;var isShelfMoving=false;var isShelfResizing=false
 var rebuilds=0;var haptics=0;var savedPositions=0
 val KEY_SHELF_WIDTH="width";val KEY_SHELF_HEIGHT="height"
 val DEFAULT_SHELF_WIDTH=300;val DEFAULT_SHELF_HEIGHT=330
 val MIN_SHELF_WIDTH=200;val MIN_SHELF_HEIGHT=180
 fun dp(value:Int)=(value*resources.displayMetrics.density).roundToInt()
 fun dockInsets()=windowManager.currentWindowMetrics.windowInsets.edge
 fun saveShelfPosition(params:WindowManager.LayoutParams) {savedPositions++}
 fun populateShelfItems() {rebuilds++}
 fun playHapticTick() {haptics++}
 fun bounds(edge:Edge) {windowManager.currentWindowMetrics.windowInsets=WindowInsets(edge);applyShelfBounds(null)}
 fun grip()=View().also {setupShelfResize(it)}
'''
code += method('setupShelfResize') + '\n' + method('applyShelfBounds') + '\n}\n'
code += r'''
fun main() {
 var passed=0
 fun test(name:String,body:()->Unit) {body();passed++;println("PASS "+name)}
 test("temporary keyboard bounds restore the requested dimensions") {
  val h=Harness();h.bounds(Edge(bottom=620));check(h.shelfParams!!.height<330)
  check(h.prefs.values["height"]==330);h.bounds(Edge());check(h.shelfParams!!.height==330)
 }
 test("temporary side insets restore requested width") {
  val h=Harness();h.bounds(Edge(left=90,right=90));check(h.shelfParams!!.width<300)
  h.bounds(Edge());check(h.shelfParams!!.width==300)
 }
 test("resizing saves new dimensions without rebuilding cards") {
  val h=Harness();val grip=h.grip();grip.event(0);grip.event(2,40f,60f);grip.event(1,40f,60f)
  check(h.prefs.values["width"]==340 && h.prefs.values["height"]==390)
  check(h.rebuilds==0 && h.haptics==1 && h.savedPositions==1)
 }
 test("cancelled resize leaves stored dimensions unchanged") {
  val h=Harness();val grip=h.grip();grip.event(0);grip.event(2,40f,60f);grip.event(3)
  check(h.prefs.values["width"]==300 && h.prefs.values["height"]==330)
  check(h.shelfParams!!.width==300 && h.shelfParams!!.height==330)
  check(h.prefs.writes==0 && h.rebuilds==0 && h.haptics==0 && !h.isShelfResizing)
 }
 test("tap or pointer noise does not persist a resize") {
  val h=Harness();val grip=h.grip();grip.event(0);grip.event(2,3f,4f);grip.event(1,3f,4f)
  check(h.prefs.writes==0 && h.rebuilds==0 && h.haptics==0 && grip.clicks==1)
 }
 test("right-edge resize follows inward horizontal movement") {
  val h=Harness();h.isRightEdge=true;val grip=h.grip();grip.event(0);grip.event(2,-40f,60f);grip.event(1,-40f,60f)
  check(h.prefs.values["width"]==340 && h.prefs.values["height"]==390)
 }
 test("compact shelf can resize down to 200dp") {
  val h=Harness();val grip=h.grip();grip.event(0);grip.event(2,-250f,-250f);grip.event(1,-250f,-250f)
  check(h.prefs.values["width"]==200 && h.prefs.values["height"]==180)
 }
 test("removed shelf rejects further resize events") {
  val h=Harness();val grip=h.grip();h.shelfWindow=null;check(!grip.event(0));check(h.windowManager.updates==0)
 }
 for(right in listOf(false,true)) for(density in listOf(1f,1.25f,3f)) for(ime in listOf(24,300)) {
  test("bounds respect screen and insets right=$right density=$density ime=$ime") {
   val h=Harness();h.isRightEdge=right;h.resources.displayMetrics.density=density
   h.screenWidth=500;h.screenHeight=1000;h.prefs.values["width"]=1400;h.prefs.values["height"]=1500
   val edge=Edge(left=17,top=35,right=31,bottom=ime);h.bounds(edge)
   val p=h.shelfParams!!;val near=if(right) edge.right else edge.left;val far=if(right) edge.left else edge.right
   check(p.x>=near+h.dp(8) && p.x+p.width<=h.screenWidth-far-h.dp(8))
   check(p.y>=edge.top+h.dp(8) && p.y+p.height<=h.screenHeight-edge.bottom-h.dp(8))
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
    result = subprocess.run(cmd, capture_output=True, text=True, timeout=60)
    (out / (name + '-command.json')).write_text(json.dumps(cmd, indent=2))
    (out / (name + '.log')).write_text(result.stdout + result.stderr)
    (out / (name + '-result.json')).write_text(json.dumps({'exit_code': result.returncode}))
    print(name, result.returncode, flush=True)
    if result.returncode or name == 'tests':
        print(result.stdout + result.stderr)
    if result.returncode:
        raise SystemExit(result.returncode)
