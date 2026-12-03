#!/usr/bin/env python3
"""Run production Kotlin gesture/battery/stop functions with bounded host fakes.

Pass a saved compile_kotlin.py command JSON; Android UI rendering still needs a device.
"""
from pathlib import Path
import json
import re
import subprocess
import sys
import tempfile

SOURCE = Path(__file__).resolve().parents[1] / 'src/org/lineageos/device/DeviceSettings'

def function(file, name):
    text = (SOURCE / file).read_text()
    match = re.search(r'^\s*(?:(?:private|internal) )?fun ' + name + r'\(', text, re.M)
    assert match, name
    start = match.start()
    next_fun = re.search(r'\n\s*(?:private|internal|public|override)?\s*fun ', text[match.end():])
    end = match.end() + next_fun.start() if next_fun else len(text)
    block = text[start:end].strip()
    if name == 'batteryColor':
        block = block[:block.index('\n        }') + len('\n        }')]
    return block.replace('private fun', 'fun').replace('internal fun', 'fun')

command = json.loads(Path(sys.argv[1]).read_text())
java = command[0]
compiler = command[:command.index('org.jetbrains.kotlin.cli.jvm.K2JVMCompiler') + 1]
classpath = command[command.index('-classpath') + 1]
stdlib = next(p for p in classpath.split(':') if p.endswith('kotlin-stdlib-2.2.10.jar'))
color = function('dock/DockQuickControls.kt', 'batteryColor')
stop = function('audioshare/AudioShareViewModel.kt', 'requestStop')
primary_volume = function('audioshare/AudioShareViewModel.kt', 'setPrimaryVolume')
screenshot = function('dock/SmartDockService.kt', 'takeDockScreenshot')
restore_screenshot = function('dock/SmartDockService.kt', 'restoreScreenshotHandle')
service_source = (SOURCE / 'dock/SmartDockService.kt').read_text()
screenshot_watchdog = re.search(r'    private val screenshotWatchdog = Runnable \{[\s\S]*?\n    \}', service_source).group().replace('private val', 'val')
drag = function('dock/DockQuickControls.kt', 'drag')
header_drag = function('dock/SmartDockService.kt', 'setupShelfDragReposition').split('\n    @SuppressLint')[0]

def lock_parts(file, filter_name):
    text = (SOURCE / file).read_text()
    receiver = re.search(r'    private val lockReceiver = object : BroadcastReceiver\(\) \{.*?\n    }', text, re.S).group()
    registration = re.search(r'val ' + filter_name + r' = IntentFilter\(.*?registerReceiver\(lockReceiver, ' + filter_name + r', Context\.\w+\)', text, re.S).group()
    actions = re.findall(r'Intent\.(ACTION_\w+)', registration)
    # Exported receivers must never accept an app-defined action in this filter.
    assert set(actions) == {'ACTION_SCREEN_OFF', 'ACTION_USER_PRESENT', 'ACTION_USER_SWITCHED'}
    return receiver + '\nfun register() {\n' + registration + '\n}\n'

dock_lock = lock_parts('dock/SmartDockService.kt', 'lock')
input_lock = lock_parts('dock/DockInputService.kt', 'filter')
source = '''import kotlin.math.roundToInt
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import org.lineageos.device.DeviceSettings.dock.DockSliderGesture
class Context { companion object { const val RECEIVER_EXPORTED=2; const val RECEIVER_NOT_EXPORTED=4 } }
class Intent(val action:String) {
    companion object { const val ACTION_SCREEN_OFF="off"; const val ACTION_USER_PRESENT="present"; const val ACTION_USER_SWITCHED="user" }
}
class IntentFilter(action:String) {
    val actions=mutableSetOf(action)
    fun addAction(action:String) { actions.add(action) }
}
abstract class BroadcastReceiver { abstract fun onReceive(context:Context, intent:Intent) }
open class ReceiverHost {
    private lateinit var receiver:BroadcastReceiver
    private lateinit var filter:IntentFilter
    private var flags=0
    fun registerReceiver(receiver:BroadcastReceiver, filter:IntentFilter, flags:Int) {
        this.receiver=receiver; this.filter=filter; this.flags=flags
    }
    fun send(uid:Int, action:String) {
        // Model framework protected-sender and cross-UID export gates; SystemUI is UID 10327.
        if(uid!=1000 && uid!=10327) return
        if(uid!=1000 && flags!=Context.RECEIVER_EXPORTED) return
        if(action in filter.actions) receiver.onReceive(Context(),Intent(action))
    }
}
class DockLockHarness:ReceiverHost() {
    var unlocked=true; var database:Int?=1; var pill=false; var shelf=false
    fun canShow()=unlocked
    fun createPillHandle() { pill=true }
    fun removePillHandle() { pill=false }
    fun removeShelfWindow() { shelf=false }
''' + dock_lock + '''
}
class InputMethod { var currentInputStarted=true; var currentInputEditorInfo:String?="editor" }
class InputLockHarness:ReceiverHost() {
    var inputMethod:InputMethod?=InputMethod(); var lastEditor:String?=null
    fun setEditor(info:String?) { lastEditor=info }
''' + input_lock + '''
}
object R {
    object string {
        const val audio_share_stop_failed = 1
        const val audio_share_independent_volume_unavailable = 2
        const val dock_screenshot_failed = 3
    }
}
class View {
    companion object { const val VISIBLE=0; const val INVISIBLE=4 }
    var visibility=VISIBLE; var x=0
    var parent:View?=null; var clicks=0
    var touch:((View,MotionEvent)->Boolean)?=null
    fun setOnTouchListener(listener:(View,MotionEvent)->Boolean) { touch=listener }
    fun requestDisallowInterceptTouchEvent(disallow:Boolean) {}
    fun performClick():Boolean { clicks++; return true }
    fun emit(action:Int,x:Float,y:Float) { check(touch!!(this,MotionEvent(action,x,y))) }
    val callbacks=ArrayDeque<Runnable>()
    fun getLocationOnScreen(location:IntArray) { location[0]=x; location[1]=0 }
    fun postDelayed(action:Runnable, delay:Long) { check(delay==180L); callbacks.add(action) }
    fun removeCallbacks(action:Runnable) { callbacks.remove(action) }
    fun run() { while(callbacks.isNotEmpty()) callbacks.removeFirst().run() }
}
class MotionEvent(val action:Int,val rawX:Float,val rawY:Float) {
    companion object { const val ACTION_DOWN=0; const val ACTION_MOVE=1; const val ACTION_UP=2; const val ACTION_CANCEL=3 }
}
object ViewConfiguration { val scaledTouchSlop=10; fun get(context:Any)=this }
data class ShelfParams(var x:Int=200,var y:Int=300,var width:Int=320,var height:Int=380)
data class HeaderInsets(val left:Int=0,val top:Int=12,val right:Int=0,val bottom:Int=12)
class HeaderHarness {
    var shelfWindow:View?=View(); var shelfParams:ShelfParams?=ShelfParams()
    val screenWidth=1080; val screenHeight=2400; var isRightEdge=true; var isShelfMoving=false
    val windowManager=WindowManager
    fun dp(value:Int)=value
    fun dockInsets()=HeaderInsets()
    fun saveShelfPosition(params:ShelfParams) {}
''' + header_drag + '''
}
object SystemClock { var now=0L; fun uptimeMillis()=now }
data class Rect(val left:Float, val right:Float)
internal class DragHarness {
    var panel:View?=View(); val location=IntArray(2)
    val lanes=arrayOf(Rect(0f,100f),Rect(108f,208f))
    val values=intArrayOf(40,7); val maximum=intArrayOf(100,15); val enabled=booleanArrayOf(true,true)
    val gesture=DockSliderGesture(16f,400f); var selected=-1; var waitingLane=-1
    var lastDragX=0f; var lastDragY=0f; val settleLane=Runnable { drag(lastDragX,lastDragY) }
    fun dp(value:Int)=value
    fun change(index:Int,value:Int) { values[index]=value }
''' + drag + '''
}
class Handler {
    val work=ArrayDeque<()->Unit>()
    val watchdogs=ArrayDeque<Runnable>()
    fun postDelayed(action:()->Unit, delay:Long) { check(delay==120L); work.add(action) }
    fun postDelayed(action:Runnable, delay:Long) { check(delay==2500L); watchdogs.add(action) }
    fun removeCallbacks(action:()->Unit) {}
    fun removeCallbacks(action:Runnable) { watchdogs.remove(action) }
    fun run() { while(work.isNotEmpty()) work.removeFirst()() }
    fun runWatchdogs() { while(watchdogs.isNotEmpty()) watchdogs.removeFirst().run() }
}
class Panel { var dismissed=false; fun dismiss() { dismissed=true } }
object WindowManager {
    object ScreenshotSource { const val SCREENSHOT_OTHER=5 }
    fun updateViewLayout(view:View,params:ShelfParams) {}
}
object Log {
    fun w(tag:String, message:String) {}
    fun w(tag:String, message:String, error:RuntimeException) {}
}
class Toast {
    companion object {
        const val LENGTH_SHORT=0; var shown=0
        fun makeText(context:Any, resource:Int, duration:Int):Toast { check(resource==3); return Toast() }
    }
    fun show() { shown++ }
}
class ScreenshotHelper {
    var calls=0; var throws=false; var callback:((String?)->Unit)?=null
    fun takeScreenshot(source:Int, handler:Handler, done:(String?)->Unit) {
        check(source==5); calls++
        if(throws) throw SecurityException()
        callback=done
    }
}
class ScreenshotHarness {
    val TAG="test"; var takingScreenshot=false; var allowed=true; var destroyed=false
    var pillHandle:View?=View(); var quickControls:Panel?=Panel()
    val handler=Handler(); val screenshotHandler=Handler(); val screenshotHelper=ScreenshotHelper()
    val holdHandle:()->Unit={}; var removals=0
    fun canShow()=allowed && !destroyed
    fun cancelPillTap() {}
    fun removeShelfWindow() { removals++ }
    fun dismissPastePopup() {}
    fun resetHandleFadeTimer() {}
''' + screenshot_watchdog + '\n' + screenshot + '\n' + restore_screenshot + '''
}
class Manager {
    var calls=0; var accepts=true; val volumes=mutableListOf<Int>()
    fun stopSharing():Boolean { calls++; return accepts }
    fun setSharingDeviceAbsoluteVolume(device:String, value:Int):Boolean {
        check(device=="primary"); volumes.add(value); return accepts
    }
}
class AudioManager {
    companion object { const val STREAM_MUSIC=3 }
    var writes=0; var volume=8
    fun getStreamMaxVolume(stream:Int):Int { check(stream==3); return 10 }
    fun setStreamVolume(stream:Int, value:Int, flags:Int) {
        check(stream==3 && flags==0); volume=value; writes++
    }
}
class VolumeHarness {
    val audioManager:AudioManager?=AudioManager(); val sharingManager:Manager?=Manager()
    var sharingActive=true; var primary:String?="primary"; var resetTick=0
    var primaryPercent=80; var lastPrimaryPercent=80; var messages=0; var linked=-1
    fun say(resource:Int) { check(resource==2); messages++ }
    fun publish() {}
    fun applyLinkedSecondary(value:Int) { linked=value }
''' + primary_volume + '''
}
class StopHarness {
    var stopping=false
    var sharingManager:Manager?=Manager()
    var messages=0; var publications=0
    fun say(resource:Int) { check(resource == 1); messages++ }
    fun publish() { publications++ }
''' + stop + '\n}\n' + color + '''
fun main() {
    val dock=DockLockHarness(); dock.register()
    dock.send(10327,Intent.ACTION_USER_PRESENT)
    check(dock.pill) { "SystemUI unlock must restore the missing dock window" }
    dock.shelf=true; dock.unlocked=false; dock.send(1000,Intent.ACTION_SCREEN_OFF)
    check(!dock.pill && !dock.shelf)
    dock.send(10327,Intent.ACTION_USER_PRESENT); check(!dock.pill) // Still locked.
    dock.unlocked=true; dock.send(11000,Intent.ACTION_USER_PRESENT); check(!dock.pill)
    dock.send(10327,Intent.ACTION_USER_PRESENT); check(dock.pill) // Second unlock.
    dock.pill=false; dock.database=null; dock.send(10327,Intent.ACTION_USER_PRESENT); check(!dock.pill)
    val input=InputLockHarness(); input.register(); input.send(10327,Intent.ACTION_USER_PRESENT)
    check(input.lastEditor=="editor")
    input.send(1000,Intent.ACTION_SCREEN_OFF); check(input.lastEditor==null)
    input.inputMethod!!.currentInputStarted=false; input.send(10327,Intent.ACTION_USER_PRESENT)
    check(input.lastEditor==null)
    val header=View(); val shelf=HeaderHarness(); shelf.setupShelfDragReposition(header)
    header.emit(MotionEvent.ACTION_DOWN,100f,100f); header.emit(MotionEvent.ACTION_UP,100f,100f)
    check(header.clicks==1 && !shelf.isShelfMoving)
    header.emit(MotionEvent.ACTION_DOWN,100f,100f); header.emit(MotionEvent.ACTION_MOVE,105f,106f)
    check(!shelf.isShelfMoving && shelf.shelfParams!!.x==200 && shelf.shelfParams!!.y==300)
    header.emit(MotionEvent.ACTION_UP,105f,106f); check(header.clicks==2)
    header.emit(MotionEvent.ACTION_DOWN,100f,100f); header.emit(MotionEvent.ACTION_MOVE,150f,140f)
    check(shelf.isShelfMoving && shelf.shelfParams!!.x==150 && shelf.shelfParams!!.y==340)
    header.emit(MotionEvent.ACTION_UP,150f,140f); check(header.clicks==2 && !shelf.isShelfMoving)
    header.emit(MotionEvent.ACTION_DOWN,100f,100f); header.emit(MotionEvent.ACTION_CANCEL,100f,100f)
    check(header.clicks==2 && !shelf.isShelfMoving)
    shelf.isRightEdge=false
    header.emit(MotionEvent.ACTION_DOWN,100f,100f); header.emit(MotionEvent.ACTION_MOVE,150f,140f)
    check(shelf.shelfParams!!.x==200 && shelf.shelfParams!!.y==380)
    header.emit(MotionEvent.ACTION_MOVE,5000f,-5000f); header.emit(MotionEvent.ACTION_UP,5000f,-5000f)
    check(shelf.shelfParams!!.x==752 && shelf.shelfParams!!.y==20 && header.clicks==2)
    val palette = listOf(0 to 0xFFF44336.toInt(), 30 to 0xFFF44336.toInt(),
        31 to 0xFFFFC107.toInt(), 60 to 0xFFFFC107.toInt(),
        61 to 0xFF4CAF50.toInt(), 80 to 0xFF4CAF50.toInt(),
        81 to 0xFF2196F3.toInt(), 100 to 0xFF2196F3.toInt(), -1 to 0xFF888888.toInt())
    for ((level, expected) in palette) check(batteryColor(level) == expected)
    val gesture=DockSliderGesture(16f,400f)
    check(gesture.update(0,200f,0,40,100)==null && gesture.active==-1)
    check(gesture.update(0,200f,179,40,100)==null && gesture.active==-1)
    check(gesture.update(0,200f,180,40,100)==null && gesture.active==0)
    check(gesture.update(0,185f,190,40,100)==40) // Finger jitter.
    check(gesture.update(0,216f,200,40,100)==40) // Dead zone works both ways.
    check(gesture.update(0,144f,220,40,100)==50) // 40 dp beyond dead zone = 10%.
    check(gesture.update(0,256f,230,50,100)==30)
    check(gesture.update(0,-1000f,240,30,100)==100)
    check(gesture.update(0,2000f,250,100,100)==0)
    check(gesture.update(1,400f,300,7,15)==null && gesture.active==0)
    check(gesture.update(1,400f,479,7,15)==null && gesture.active==0)
    check(gesture.update(1,400f,480,7,15)==null && gesture.active==1)
    check(gesture.update(1,384f,490,7,15)==7)
    check(gesture.update(1,344f,500,7,15)==9)
    check(gesture.update(0,600f,600,0,100)==null && gesture.active==1)
    check(gesture.update(1,600f,610,9,15)==9) // Canceled switch reanchors without a jump.
    check(gesture.update(-1,600f,620,0,0)==null && gesture.active==-1)
    check(gesture.update(1,100f,700,9,15)==null)
    check(gesture.update(1,100f,880,9,15)==null && gesture.active==1)
    check(gesture.update(1,44f,900,9,15)==11)
    val dense=DockSliderGesture(32f,800f)
    dense.update(0,400f,0,40,100); dense.update(0,400f,180,40,100)
    check(dense.update(0,288f,200,40,100)==50) // Density-independent motion.
    val panel=DragHarness(); SystemClock.now=0; panel.drag(50f,200f)
    check(panel.selected==-1 && panel.panel!!.callbacks.size==1)
    SystemClock.now=180; panel.panel!!.run()
    check(panel.selected==0 && panel.values[0]==40) // Dwell highlights without a MOVE event.
    panel.drag(105f,185f)
    check(panel.selected==0 && panel.values[0]==40) // 12 dp switching margin absorbs boundary jitter.
    SystemClock.now=200; panel.drag(125f,185f)
    check(panel.selected==0 && panel.values[1]==7)
    SystemClock.now=380; panel.panel!!.run()
    check(panel.selected==1 && panel.values[1]==7)
    panel.panel!!.x=1000; panel.drag(1125f,129f)
    check(panel.values[1]==9) // Same control coordinates at the opposite edge.
    panel.enabled[0]=false; panel.drag(1050f,129f)
    check(panel.selected==-1 && panel.values[0]==40)
    val headset=VolumeHarness()
    headset.setPrimaryVolume(0)
    check(headset.sharingManager!!.volumes==listOf(0) && headset.audioManager!!.writes==0)
    headset.setPrimaryVolume(80) // Unmute even though STREAM_MUSIC was already at 80%.
    check(headset.sharingManager!!.volumes==listOf(0,102) && headset.audioManager!!.writes==0)
    check(headset.primaryPercent==80 && headset.linked==80)
    headset.sharingManager!!.accepts=false
    headset.setPrimaryVolume(30)
    check(headset.primaryPercent==80 && headset.linked==80 && headset.messages==1 && headset.resetTick==1)
    headset.sharingActive=false
    headset.setPrimaryVolume(50)
    check(headset.audioManager!!.volume==5 && headset.primaryPercent==50)
    val locked=ScreenshotHarness(); locked.allowed=false; locked.takeDockScreenshot()
    check(locked.handler.work.isEmpty() && !locked.takingScreenshot)
    val shot=ScreenshotHarness(); shot.takeDockScreenshot(); shot.takeDockScreenshot()
    check(shot.takingScreenshot && shot.handler.work.size==1 && shot.pillHandle!!.visibility==View.INVISIBLE)
    shot.handler.run()
    check(shot.screenshotHelper.calls==1 && shot.removals==1)
    shot.pillHandle=View().apply { visibility=View.INVISIBLE } // Rotation replaced the handle.
    shot.screenshotHelper.callback!!("saved")
    check(!shot.takingScreenshot && shot.pillHandle!!.visibility==View.VISIBLE && shot.handler.watchdogs.isEmpty())
    val relocked=ScreenshotHarness(); relocked.takeDockScreenshot(); relocked.allowed=false; relocked.handler.run()
    check(relocked.screenshotHelper.calls==0 && !relocked.takingScreenshot && relocked.handler.watchdogs.isEmpty())
    val denied=ScreenshotHarness(); denied.screenshotHelper.throws=true; denied.takeDockScreenshot(); denied.handler.run()
    check(!denied.takingScreenshot && denied.pillHandle!!.visibility==View.VISIBLE && Toast.shown==1)
    val failed=ScreenshotHarness(); failed.takeDockScreenshot(); failed.handler.run(); failed.screenshotHelper.callback!!(null)
    check(!failed.takingScreenshot && failed.pillHandle!!.visibility==View.VISIBLE && Toast.shown==2)
    val ended=ScreenshotHarness(); ended.takeDockScreenshot(); ended.destroyed=true; ended.handler.run()
    check(!ended.takingScreenshot && ended.screenshotHelper.calls==0)
    val hung=ScreenshotHarness(); hung.takeDockScreenshot(); hung.handler.run()
    check(hung.takingScreenshot && hung.handler.watchdogs.size==1)
    hung.handler.runWatchdogs()
    check(!hung.takingScreenshot && hung.pillHandle!!.visibility==View.VISIBLE && hung.handler.watchdogs.isEmpty())
    val accepted=StopHarness()
    check(accepted.requestStop() && accepted.stopping)
    check(accepted.requestStop() && accepted.sharingManager!!.calls == 1)
    val refused=StopHarness(); refused.sharingManager!!.accepts=false
    check(!refused.requestStop() && !refused.stopping && refused.messages == 1)
    refused.sharingManager!!.accepts=true
    check(refused.requestStop() && refused.stopping)
    val disconnected=StopHarness(); disconnected.sharingManager=null
    check(!disconnected.requestStop() && !disconnected.stopping)
    println("PASS: 9 unlock receiver cases, 8 header gesture cases, 9 battery boundaries, 21 deliberate gesture cases, 7 panel selection checks, 5 headset volume cases, 8 screenshot checks, 5 stop lifecycle cases")
}
'''
with tempfile.TemporaryDirectory(prefix='devicesettings-kotlin-') as folder:
    root=Path(folder); path=root/'Controls.kt'; path.write_text(source)
    subprocess.run(compiler + ['-no-stdlib', '-no-reflect', '-classpath', stdlib,
        '-d', str(root/'classes'), str(path), str(SOURCE/'dock/DockSliderGesture.kt')], check=True)
    subprocess.run([java, '-cp', str(root/'classes')+':'+stdlib, 'ControlsKt'], check=True)
