#!/usr/bin/env python3
"""Run the actual welcome dialog with host preferences and Compose callback boundaries."""
from pathlib import Path
import json
import re
import subprocess
import sys

assert len(sys.argv) == 3
root = Path(__file__).resolve().parents[1]
source = (root / 'src/org/lineageos/device/DeviceSettings/ui/FirstUseDialog.kt').read_text()
app = (root / 'src/org/lineageos/device/DeviceSettings/ui/AppRoot.kt').read_text()
assert 'if (screen != Screen.DockHistory) {\n        FirstUseDialog(' in app
assert 'dockVm.value.openAccessibilitySettings()' in app
assert 'resumed = resumed' in app
strings = (root / 'res/values/strings.xml').read_text()
copy = re.search(r'<string name="devicesettings_welcome_dock">(.*?)</string>', strings).group(1)
assert len(copy.split()) <= 24
assert 'devicesettings_welcome_screens' not in strings + source
assert 'AnimatedSymbol(Symbol.DOCK_TO_RIGHT' in source and 'AnimatedSymbol(Symbol.CONTENT_PASTE' in source
out = Path(sys.argv[2]).resolve()
out.mkdir(parents=True, exist_ok=False)
code = r'''
import kotlin.reflect.KProperty
annotation class Composable
class State<T>(var value:T)
operator fun <T> State<T>.getValue(owner:Any?,property:KProperty<*>)=value
operator fun <T> State<T>.setValue(owner:Any?,property:KProperty<*>,value:T) {this.value=value}
fun <T> mutableStateOf(value:T)=State(value)
var saved:State<Boolean>?=null
fun rememberSaveable(init:()->State<Boolean>)=saved?:init().also {saved=it}
fun <T> remember(vararg keys:Any,init:()->T)=init()
fun LaunchedEffect(key:Any,block:()->Unit)=block()
class Prefs {
 val values=mutableMapOf<String,Boolean>();var writes=0
 fun getBoolean(key:String,default:Boolean)=values[key]?:default
 fun edit()=Editor()
 inner class Editor {
  fun putBoolean(key:String,value:Boolean)=apply {values[key]=value}
  fun apply() {writes++}
 }
}
class Resolver {var enabled=0;var services:String?=null}
class Context {val prefs=Prefs();val contentResolver=Resolver();val packageName="org.lineageos.device.DeviceSettings"}
class DockInputService
data class ComponentName(val packageName:String,val className:String) {
 constructor(ctx:Context,clazz:Class<*>):this(ctx.packageName,ctx.packageName+".dock."+clazz.simpleName)
 companion object {
  fun unflattenFromString(value:String):ComponentName? {
   val parts=value.split('/');if(parts.size!=2 || parts.any {it.isEmpty()}) return null
   return ComponentName(parts[0],if(parts[1].startsWith('.')) parts[0]+parts[1] else parts[1])
  }
 }
}
object Settings {object Secure {
 const val ACCESSIBILITY_ENABLED="enabled";const val ENABLED_ACCESSIBILITY_SERVICES="services"
 fun getInt(resolver:Resolver,key:String,default:Int)=resolver.enabled
 fun getString(resolver:Resolver,key:String)=resolver.services
}}
fun Context.defaultPrefs()=prefs
object LocalContext {var current=Context()}
object Modifier {
 fun heightIn(max:Int)=this
 fun verticalScroll(state:Any)=this
 fun fillMaxWidth()=this
 fun clip(shape:Any)=this
 fun background(color:Any)=this
 fun padding(value:Int)=this
}
val Int.dp:Int get()=this
object Arrangement {fun spacedBy(value:Int)=value;val SpaceEvenly=Any()}
object Alignment {val CenterVertically=Any()}
fun RoundedCornerShape(value:Int)=value
object MaterialTheme {val colorScheme=Scheme();class Scheme {
 val surfaceContainerHigh=Any();val primary=Any();val onSurfaceVariant=Any()
}}
object Symbol {const val DOCK_TO_RIGHT="dock";const val CONTENT_PASTE="paste";const val CHEVRON_RIGHT="arrow"}
fun AnimatedSymbol(symbol:String,active:Boolean,size:Int,tint:Any,contentDescription:String) {}
fun SymbolIcon(symbol:String,tint:Any) {}
fun rememberScrollState()=Any()
fun Column(modifier:Any,verticalArrangement:Any,content:()->Unit)=content()
fun Row(modifier:Any,horizontalArrangement:Any,verticalAlignment:Any,content:()->Unit)=content()
fun stringResource(id:Int)=id.toString()
fun Text(value:String) {}
object R {object string {
 const val devicesettings_welcome_title=1;const val devicesettings_welcome_dock=2
 const val dock_title=3;const val dock_input_title=4
 const val devicesettings_open_accessibility=5;const val devicesettings_not_now=6
}}
var dialogs=0
var outside:(()->Unit)?=null
val buttons=mutableListOf<()->Unit>()
fun TextButton(onClick:()->Unit,content:()->Unit) {buttons.add(onClick);content()}
fun AlertDialog(onDismissRequest:()->Unit,title:()->Unit,text:()->Unit,
 confirmButton:()->Unit,dismissButton:()->Unit) {
 dialogs++;outside=onDismissRequest;title();text();confirmButton();dismissButton()
}
''' + source[source.index('@Composable'):]
code += r'''
fun main() {
 var passed=0;var opens=0
 fun render(resumed:Boolean=true) {dialogs=0;buttons.clear();outside=null;FirstUseDialog(resumed) {opens++}}
 fun fresh() {LocalContext.current=Context();saved=null;opens=0}
 fun test(name:String,body:()->Unit) {fresh();body();passed++;println("PASS "+name)}
 test("first foreground use shows guidance once without opening settings") {
  render();check(dialogs==1 && opens==0 && LocalContext.current.prefs.writes==1)
  render();check(dialogs==1 && buttons.size==2 && LocalContext.current.prefs.writes==1)
  saved=null;render();check(dialogs==0)
 }
 test("background creation does not consume first foreground use") {
  render(false);check(dialogs==0 && LocalContext.current.prefs.writes==0)
  render();check(dialogs==1 && LocalContext.current.prefs.writes==1)
 }
 for(component in listOf(".dock.DockInputService","org.lineageos.device.DeviceSettings.dock.DockInputService")) {
  test("enabled helper is skipped and first use consumed: "+component) {
   val resolver=LocalContext.current.contentResolver;resolver.enabled=1
   resolver.services=LocalContext.current.packageName+"/"+component
   render();check(dialogs==0 && LocalContext.current.prefs.writes==1)
   resolver.services=null;saved=null;render();check(dialogs==0)
  }
 }
 test("another enabled service does not suppress the helper guidance") {
  val resolver=LocalContext.current.contentResolver;resolver.enabled=1;resolver.services="other.pkg/.OtherService"
  render();check(dialogs==1)
 }
 test("global Accessibility off means helper is off even if configured") {
  LocalContext.current.contentResolver.services=LocalContext.current.packageName+"/.dock.DockInputService"
  render();check(dialogs==1)
 }
 test("malformed service list safely leaves guidance available") {
  val resolver=LocalContext.current.contentResolver;resolver.enabled=1;resolver.services="bad::/broken:missing/"
  render();check(dialogs==1)
 }
 test("rotation preserves pending prompt") {
  render();val restored=saved;render();check(dialogs==1 && saved===restored)
 }
 test("Not now persists across recreation and a later launch") {
  render();buttons[1]();check(opens==0 && LocalContext.current.prefs.writes==1)
  render();check(dialogs==0);saved=null;render();check(dialogs==0)
 }
 test("back or outside dismissal also persists") {
  render();outside!!();saved=null;render();check(dialogs==0 && opens==0)
 }
 test("settings action opens once and records dismissal") {
  render();buttons[0]();check(opens==1 && LocalContext.current.prefs.writes==1)
  check(LocalContext.current.prefs.values==mapOf("devicesettings_welcome_dismissed" to true))
  saved=null;render();check(dialogs==0 && opens==1)
 }
 test("already dismissed installation does not show a prompt") {
  LocalContext.current.prefs.values["devicesettings_welcome_dismissed"]=true
  render();check(dialogs==0 && LocalContext.current.prefs.writes==0)
 }
 test("failed settings launch retains current dialog without repeating next launch") {
  buttons.clear();FirstUseDialog(true) {error("settings launch failed")}
  try {buttons[0]();error("expected failure")} catch(e:IllegalStateException) {
   check(e.message=="settings launch failed")
  }
  check(LocalContext.current.prefs.writes==1);render();check(dialogs==1)
  saved=null;render();check(dialogs==0)
 }
 println("First-use cases passed: "+passed)
}
'''
(out / 'Tests.kt').write_text(code)
command = json.loads(Path(sys.argv[1]).read_text())
stdlib = next(p for p in command[command.index('-classpath') + 1].split(':')
              if p.endswith('kotlin-stdlib-2.2.10.jar'))
command = command[:command.index('-d') + 2]
command[command.index('-d') + 1] = str(out / 'classes')
command[command.index('-classpath') + 1] = stdlib
command = [value for value in command if not value.startswith('-Xplugin=')]
command.append(str(out / 'Tests.kt'))
for name, cmd in (('compile', command), ('tests', [command[0], '-cp',
                  str(out / 'classes') + ':' + stdlib, 'TestsKt'])):
    result = subprocess.run(cmd, capture_output=True, text=True)
    (out / f'{name}-command.json').write_text(json.dumps(cmd, indent=2))
    (out / f'{name}.log').write_text(result.stdout + result.stderr)
    (out / f'{name}-result.json').write_text(json.dumps({'exit_code': result.returncode}))
    print(name, result.returncode)
    if result.returncode:
        print(result.stdout + result.stderr)
        raise SystemExit(result.returncode)
    if name == 'tests':
        print(result.stdout)
