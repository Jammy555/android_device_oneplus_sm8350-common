#!/usr/bin/env python3
"""Host checks of production method bodies with small Android boundary fakes.

These do not replace device tests of IME delivery, encrypted storage or init.
"""
from pathlib import Path
import os
import re
import subprocess
import tempfile

DEVICE = Path(__file__).resolve().parents[1]
ROOT = DEVICE.parents[3]
SOURCES = DEVICE / "src/org/lineageos/device/DeviceSettings"
JDK = ROOT / "prebuilts/jdk/jdk21/linux-x86/bin"
KOTLINC = ROOT / "external/kotlinc/bin/kotlinc"


def method(file, name):
    source = (SOURCES / file).read_text()
    match = re.search(r"^    (?:public|private|protected|static) [^;{}]*\b"
                      + name + r"\([^;{}]*\)[^;{}]*\{", source, re.M)
    assert match, name
    end, depth = match.end(), 1
    while depth:
        depth += (source[end] == "{") - (source[end] == "}")
        end += 1
    return source[match.start():end]


def kt_method(file, name):
    source = (SOURCES / file).read_text()
    match = re.search(
        r"^    (?:(?:private|public|protected|internal|override|suspend)\s+)*fun\s+"
        + re.escape(name) + r"\(",
        source, re.M)
    assert match, f"{file}:{name}"
    start = match.start()
    pos = match.end()
    # Skip balanced parameter list (handles lambda parameters like `block: () -> Boolean`).
    pdepth = 1
    while pdepth:
        pdepth += (source[pos] == "(") - (source[pos] == ")")
        pos += 1
    body_match = re.match(r"(?:\s*:\s*[^\n={]+)?\s*(\{|=)", source[pos:])
    assert body_match, f"{file}:{name}"
    pos += body_match.end()
    if body_match.group(1) == "{":
        depth = 1
        while depth:
            depth += (source[pos] == "{") - (source[pos] == "}")
            pos += 1
        return source[start:pos]
    # Expression-body Kotlin function: consume through balanced braces/parens to line end.
    depth = 0
    while pos < len(source):
        ch = source[pos]
        if ch in "({":
            depth += 1
        elif ch in ")}":
            depth -= 1
        elif ch == "\n" and depth == 0:
            break
        pos += 1
    return source[start:pos]


def run(name, source):
    with tempfile.TemporaryDirectory(prefix="devicesettings-test-") as folder:
        path = Path(folder) / (name + ".java")
        path.write_text(source)
        subprocess.run([str(JDK / "javac"), "-d", folder, str(path)], check=True)
        subprocess.run([str(JDK / "java"), "-ea", "-cp", folder, name], check=True)


def run_kt(name, source):
    with tempfile.TemporaryDirectory(prefix="devicesettings-kt-test-") as folder:
        path = Path(folder) / (name + ".kt")
        jar = Path(folder) / (name + ".jar")
        path.write_text(source)
        env = dict(os.environ, JAVA_HOME=str(JDK.parent))
        subprocess.run(
            [str(KOTLINC), "-include-runtime", "-d", str(jar), str(path)],
            check=True, env=env)
        subprocess.run([str(JDK / "java"), "-ea", "-jar", str(jar)], check=True)


def test_editor_session():
    bodies = "\n".join(method("dock/DockInputService.java", name)
                       for name in ["eligible", "setEditor", "markOwnClip", "paste"])
    run("EditorHarness", r'''
import java.util.*;
class EditorHarness {
    static final String OWN_CLIP = "own";
    static EditorHarness sInstance;
    static long sSession;
    boolean mEligible, mPrivateEditor, unlocked = true;
    final InputMethod input = new InputMethod();
    final ClipboardManager clipboard = new ClipboardManager();
    boolean unlocked() { return unlocked; }
    static void publish() { }
    InputMethod getInputMethod() { return input; }
    <T> T getSystemService(Class<T> type) { return type.cast(clipboard); }
    static class EditorInfo { int inputType = 1, imeOptions; static final int IME_FLAG_NO_PERSONALIZED_LEARNING = 0x01000000; }
    static class InputType {
        static final int TYPE_NULL=0, TYPE_CLASS_TEXT=1, TYPE_CLASS_NUMBER=2;
        static final int TYPE_MASK_CLASS=15, TYPE_MASK_VARIATION=4080;
        static final int TYPE_TEXT_VARIATION_PASSWORD=128, TYPE_TEXT_VARIATION_WEB_PASSWORD=224;
        static final int TYPE_TEXT_VARIATION_VISIBLE_PASSWORD=144, TYPE_NUMBER_VARIATION_PASSWORD=16;
    }
    static class PersistableBundle extends HashMap<String, Boolean> {
        void putBoolean(String key, boolean value) { put(key, value); }
    }
    static class Description { PersistableBundle extras; void setExtras(PersistableBundle value) { extras=value; } }
    static class ClipData { Description description=new Description(); Description getDescription() { return description; } }
    static class ClipboardManager { int writes; void setPrimaryClip(ClipData clip) { ++writes; } }
    static class Connection { int pastes; void performContextMenuAction(int action) { assert action==1; ++pastes; } }
    static class InputMethod { Connection connection=new Connection(); Connection getCurrentInputConnection() { return connection; } }
    static class android { static class R { static class id { static final int paste=1; } } }
''' + bodies.replace("DockInputService service", "EditorHarness service") + r'''
    public static void main(String[] args) {
        assert !eligible(null);
        EditorInfo info = new EditorInfo();
        assert eligible(info);
        for (int type : new int[]{0, 129, 225, 145, 18}) {
            info.inputType=type; assert !eligible(info);
        }
        info.inputType=1; info.imeOptions=EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING;
        assert !eligible(info);
        info.imeOptions=0;
        EditorHarness service = sInstance = new EditorHarness();
        service.setEditor(info);
        long original=sSession;
        ClipData clip = new ClipData();
        assert paste(original, clip);
        assert service.input.connection.pastes==1 && service.clipboard.writes==1;
        assert clip.description.extras.get(OWN_CLIP);
        service.setEditor(new EditorInfo());
        assert !paste(original, new ClipData());
        service.unlocked=false;
        assert !paste(sSession, new ClipData());
        service.unlocked=true; service.input.connection=null;
        assert !paste(sSession, new ClipData());
        sInstance=null;
        assert !paste(sSession, new ClipData());
        assert service.clipboard.writes==1;
        System.out.println("Editor: private fields, stale sessions, lock, missing connection and disabled helper passed");
    }
}
''')


def test_import_boundaries():
    bodies = method("dock/DockContentManager.java", "copyBounded")
    bodies += method("dock/DockContentManager.java", "processTextItem")
    bodies += method("dock/DockDatabase.java", "sameFileContent")
    run("ImportHarness", r'''
import java.io.*;
import java.nio.file.*;
import java.util.*;
import java.util.function.*;
class ImportHarness {
    static final int MAX_TEXT=50000;
    boolean mClosed;
    FakeDatabase mDatabase=new FakeDatabase();
    static class FakeDatabase { DockItem last; long insertItem(DockItem item) { last=item; return 1; } }
    static class DockItem {
        static final int TYPE_TEXT=1; String text;
        DockItem(int type, String text, String path, String thumb, String pkg, String label, String mime) { this.text=text; }
    }
    static class SourceAppInfo { String packageName, label; }
    static class ClipDescription { static final String MIMETYPE_TEXT_PLAIN="text/plain"; }
''' + bodies + r'''
    public static void main(String[] args) throws Exception {
        for (int size : new int[]{0, 1, 8, 9, 16384}) {
            ByteArrayOutputStream output = new ByteArrayOutputStream();
            try {
                copyBounded(new ByteArrayInputStream(new byte[size]), output, 8, () -> false);
                assert size<=8 && output.size()==size;
            } catch (IOException expected) { assert size>8 && output.size()<=8; }
        }
        try {
            copyBounded(new ByteArrayInputStream(new byte[1]), new ByteArrayOutputStream(), 8, () -> true);
            throw new AssertionError("Cancelled copy accepted");
        } catch (IOException expected) { }
        ImportHarness imports=new ImportHarness();
        SourceAppInfo source=new SourceAppInfo();
        String exact="  first\nsecond\r\n\t😀  ";
        assert imports.processTextItem(exact, source) && exact.equals(imports.mDatabase.last.text);
        assert imports.processTextItem("x".repeat(50000), source);
        assert !imports.processTextItem("x".repeat(50001), source);
        assert !imports.processTextItem("", source) && !imports.processTextItem(null, source);
        imports.mClosed=true;
        assert !imports.processTextItem(exact, source);
        Path folder=Files.createTempDirectory("dock-file-check-");
        Path first=folder.resolve("a"), second=folder.resolve("b");
        Files.write(first, new byte[20000]); Files.write(second, new byte[20000]);
        assert sameFileContent(first.toFile(), second.toFile());
        byte[] changed=new byte[20000]; changed[19000]=1; Files.write(second, changed);
        assert !sameFileContent(first.toFile(), second.toFile());
        Files.write(second, new byte[3]);
        assert !sameFileContent(first.toFile(), second.toFile());
        Files.delete(first); Files.delete(second); Files.delete(folder);
        System.out.println("Imports: exact text, size boundaries, cancellation and copy verification passed");
    }
}
''')


def test_drag_grants():
    bodies = "\n".join(method("dock/DockContentManager.java", name)
                       for name in ["ingestDrop", "releasePermission"])
    run("GrantHarness", r'''
import java.util.*;
import java.util.concurrent.RejectedExecutionException;
class GrantHarness {
    static final String TAG="test";
    boolean mClosed, failImport;
    int imports;
    final Context mContext=new Context();
    final Executor mExecutor=new Executor();
    final Handler mMainHandler=new Handler();
    static class Uri { String scheme; Uri(String s) { scheme=s; } String getScheme() { return scheme; } }
    static class ClipData {
        static class Item {
            Uri uri; Item(Uri u) { uri=u; }
            Uri getUri() { return uri; } CharSequence getText() { return "text"; }
        }
        Item item; int count=1; boolean privateClip;
        ClipData(Uri uri) { item=new Item(uri); }
        int getItemCount() { return count; } Item getItemAt(int i) { return item; }
        boolean getDescription() { return privateClip; }
    }
    static class DragEvent {
        ClipData clip; DragAndDropPermissions grant; int flags;
        ClipData getClipData() { return clip; } int getDragFlags() { return flags; }
    }
    static class DragAndDropPermissions {
        int takes, releases; boolean allowed=true, failTake, failRelease;
        static DragAndDropPermissions obtain(DragEvent event) { return event.grant; }
        boolean takeTransient() { ++takes; if(failTake) throw new SecurityException(); return allowed; }
        void release() { ++releases; if(failRelease) throw new IllegalStateException(); }
    }
    static class View { static final int DRAG_FLAG_GLOBAL_URI_READ=1; }
    static class Executor {
        boolean reject;
        void execute(Runnable r) { if(reject) throw new RejectedExecutionException(); r.run(); }
    }
    static class Handler { void post(Runnable r) { r.run(); } }
    static class Context { String getString(int id, Object... args) { return "result"; } }
    static class Toast {
        static final int LENGTH_SHORT=0;
        static Toast makeText(Context c, String s, int length) { return new Toast(); } void show() {}
    }
    static class R { static class string { static final int dock_import_result=1; } }
    static class Log { static void w(String tag, String message, Throwable t) {} }
    static class SourceAppInfo {}
    static boolean sensitive(boolean value) { return value; }
    SourceAppInfo resolveSourceApp(ClipData data) { return new SourceAppInfo(); }
    boolean processUriItem(Uri uri, SourceAppInfo source) {
        if(failImport) throw new SecurityException(); ++imports; return true;
    }
    boolean processTextItem(String text, SourceAppInfo source) { ++imports; return true; }
''' + bodies + r'''
    public static void main(String[] args) {
        GrantHarness manager=new GrantHarness();
        DragEvent event=new DragEvent(); event.clip=new ClipData(new Uri("content"));
        assert !manager.ingestDrop(event) && manager.imports==0;
        DragAndDropPermissions grant=event.grant=new DragAndDropPermissions();
        assert !manager.ingestDrop(event) && grant.takes==0;
        event.flags=2;
        assert !manager.ingestDrop(event) && grant.takes==0;
        event.flags=View.DRAG_FLAG_GLOBAL_URI_READ;
        grant.allowed=false;
        assert !manager.ingestDrop(event) && grant.releases==1;
        grant.allowed=true; grant.failTake=true;
        assert !manager.ingestDrop(event) && grant.releases==2;
        grant.failTake=false;
        assert manager.ingestDrop(event) && manager.imports==1 && grant.releases==3;
        manager.failImport=true; grant.failRelease=true;
        assert manager.ingestDrop(event) && manager.imports==1 && grant.releases==4;
        manager.mExecutor.reject=true;
        assert !manager.ingestDrop(event) && grant.releases==5;
        manager.mExecutor.reject=false; manager.mClosed=true;
        assert !manager.ingestDrop(event) && grant.takes==5;
        manager.mClosed=false; event.clip.privateClip=true;
        assert !manager.ingestDrop(event) && grant.takes==5;
        event.clip.privateClip=false; event.clip.count=11;
        assert !manager.ingestDrop(event) && grant.takes==5;
        event.clip.count=1; event.clip.item.uri=null; event.grant=null; manager.failImport=false;
        assert manager.ingestDrop(event) && manager.imports==2;
        System.out.println("Drag: sender read grants, denied imports, shutdown and permission release passed");
    }
}
''')


def test_storage_migration():
    bodies = "\n".join(method("dock/DockDatabase.java", name)
                       for name in ["migrateStorage", "sameFileContent"])
    run("MigrationHarness", r'''
import java.io.*;
import java.nio.file.*;
import java.util.*;
class MigrationHarness {
    static final String DATABASE_NAME="dock.db", TABLE_ITEMS="items";
    static final String COL_ID="id", COL_FILE_PATH="file", COL_THUMBNAIL_PATH="thumb";
    static class SQLiteException extends RuntimeException {
        SQLiteException(String text) { super(text); } SQLiteException(String text, Throwable t) { super(text,t); }
    }
    static class ContentValues extends HashMap<String,String> {}
    static class Context {
        File root; Context device; boolean failMove;
        Context(File path) { root=path; root.mkdirs(); }
        Context createDeviceProtectedStorageContext() { return device; }
        File getDatabasePath(String name) { return new File(root,name); }
        File getFilesDir() { return root; }
        boolean moveDatabaseFrom(Context from,String name) {
            if(failMove) return false;
            try { Files.move(from.getDatabasePath(name).toPath(),getDatabasePath(name).toPath()); return true; }
            catch(IOException e) { return false; }
        }
    }
    static class Cursor implements AutoCloseable {
        List<String[]> rows; int position=-1;
        Cursor(List<String[]> values) { rows=values; }
        boolean moveToNext() { return ++position<rows.size(); }
        String getString(int column) { return rows.get(position)[column]; }
        long getLong(int column) { return Long.parseLong(getString(column)); }
        public void close() {}
    }
    static class SQLiteDatabase implements AutoCloseable {
        static final int OPEN_READWRITE=0;
        static SQLiteDatabase instance;
        List<String[]> rows=new ArrayList<>(), backup;
        boolean successful; int failUpdateAt, updates;
        static SQLiteDatabase openDatabase(String path,Object factory,int flags) { return instance; }
        void beginTransaction() {
            backup=new ArrayList<>(); for(String[] row:rows) backup.add(row.clone()); successful=false; updates=0;
        }
        Cursor query(String t,String[] cols,Object a,Object b,Object c,Object d,Object e) {
            return new Cursor(new ArrayList<>(rows));
        }
        int update(String table,ContentValues values,String where,String[] args) {
            if(++updates==failUpdateAt) throw new SQLiteException("update failed");
            for(String[] row:rows) if(row[0].equals(args[0])) {
                if(values.containsKey(COL_FILE_PATH)) row[1]=values.get(COL_FILE_PATH);
                if(values.containsKey(COL_THUMBNAIL_PATH)) row[2]=values.get(COL_THUMBNAIL_PATH);
                return 1;
            }
            return 0;
        }
        void setTransactionSuccessful() { successful=true; }
        void endTransaction() { if(!successful) rows=backup; backup=null; }
        public void close() {}
    }
    static class Fixture implements AutoCloseable {
        Path root=Files.createTempDirectory("dock-migration-");
        Context old=new Context(root.resolve("old").toFile()), credential=new Context(root.resolve("new").toFile());
        File oldStorage=new File(old.root,"dock_storage"), storage=new File(credential.root,"dock_storage");
        SQLiteDatabase db=new SQLiteDatabase();
        Fixture() throws IOException {
            credential.device=old; SQLiteDatabase.instance=db;
            Files.write(old.getDatabasePath(DATABASE_NAME).toPath(),new byte[]{7}); oldStorage.mkdirs();
            for(int i=1;i<=2;i++) {
                File file=new File(oldStorage,"file"+i);
                Files.write(file.toPath(),new byte[]{(byte)i});
                db.rows.add(new String[]{""+i,file.getPath(),file.getPath()});
            }
        }
        public void close() throws IOException {
            try(var paths=Files.walk(root)) {
                for(Path path:paths.sorted(Comparator.reverseOrder()).toList()) Files.delete(path);
            }
        }
    }
    static void expectFailure(Runnable action) {
        try { action.run(); throw new AssertionError("Migration should fail"); }
        catch(SQLiteException expected) {}
    }
''' + bodies + r'''
    public static void main(String[] args) throws Exception {
        try(Fixture f=new Fixture()) {
            Files.write(f.credential.getDatabasePath(DATABASE_NAME).toPath(),new byte[]{8});
            expectFailure(()->migrateStorage(f.credential));
            assert f.old.getDatabasePath(DATABASE_NAME).exists() && f.oldStorage.list().length==2;
        }
        try(Fixture f=new Fixture()) {
            f.credential.failMove=true;
            expectFailure(()->migrateStorage(f.credential));
            assert f.old.getDatabasePath(DATABASE_NAME).exists() && !f.storage.exists();
        }
        try(Fixture f=new Fixture()) {
            f.storage.mkdirs(); Files.write(new File(f.storage,"file1").toPath(),new byte[]{99});
            expectFailure(()->migrateStorage(f.credential));
            assert f.oldStorage.list().length==2 && f.db.rows.get(0)[1].startsWith(f.oldStorage.getPath());
            assert Files.readAllBytes(new File(f.storage,"file1").toPath())[0]==99;
        }
        try(Fixture f=new Fixture()) {
            f.db.failUpdateAt=2;
            expectFailure(()->migrateStorage(f.credential));
            assert !f.old.getDatabasePath(DATABASE_NAME).exists();
            assert f.credential.getDatabasePath(DATABASE_NAME).exists() && f.oldStorage.list().length==2;
            for(String[] row:f.db.rows) assert row[1].startsWith(f.oldStorage.getPath());
            f.db.failUpdateAt=0;
            migrateStorage(f.credential);
            assert !f.oldStorage.exists();
            for(String[] row:f.db.rows) {
                assert row[1].startsWith(f.storage.getPath()) && row[1].equals(row[2]);
                assert Files.readAllBytes(Path.of(row[1]))[0]==Integer.parseInt(row[0]);
            }
            migrateStorage(f.credential);
            assert f.db.rows.size()==2;
        }
        System.out.println("Migration: database conflicts, failed moves, copy conflicts, rollback and restart retry passed");
    }
}
''')


def test_ceiling_readback():
    body = kt_method("powertools/PowerProfileUtil.kt", "verifySaverCeilings")
    run_kt("CeilingHarness", r'''
class CeilingHarness {
    private var ratio = 78
    private fun readKpMaxFreqRatio(): Int = ratio
    object SysfsUtils {
        val nodes = HashMap<String, Int>()
        fun readInt(path: String, fallback: Int): Int = nodes[path] ?: fallback
        fun awaitValue(read: () -> String, expected: String): Boolean = expected == read()
    }
''' + body + r'''
    fun runChecks() {
        for (cpu in intArrayOf(0, 4, 7)) {
            val path = "/sys/devices/system/cpu/cpufreq/policy$cpu/"
            SysfsUtils.nodes[path + "cpuinfo_min_freq"] = 300
            SysfsUtils.nodes[path + "cpuinfo_max_freq"] = 2000
            SysfsUtils.nodes[path + "scaling_max_freq"] = 1500
        }
        check(verifySaverCeilings())
        val path = "/sys/devices/system/cpu/cpufreq/policy7/scaling_max_freq"
        SysfsUtils.nodes[path] = 2000
        check(!verifySaverCeilings())
        SysfsUtils.nodes[path] = 600
        check(verifySaverCeilings())
        SysfsUtils.nodes.remove(path)
        check(!verifySaverCeilings())
        println("Readback: unapplied and missing CPU ceilings fail; lower thermal limits pass")
    }
}
fun main() {
    CeilingHarness().runChecks()
}
''')


def test_profile_transaction():
    bodies = "\n".join(kt_method("powertools/PowerProfileUtil.kt", name)
                       for name in ["setMode", "toggleMode", "applyMode", "applyModeHardware", "serial"])
    blur = kt_method("powertools/BlurUtils.kt", "setBlurDisabled")
    run_kt("ProfileHarness", r'''
import java.util.Collections
import java.util.concurrent.Callable
import java.util.concurrent.CountDownLatch
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import kotlin.coroutines.Continuation
import kotlin.coroutines.EmptyCoroutineContext
import kotlin.coroutines.startCoroutine

class SharedPrefs {
    val values = HashMap<String, Any>()
    fun contains(key: String): Boolean = values.containsKey(key)
    fun getInt(key: String, fallback: Int): Int = (values[key] as? Int) ?: fallback
    fun edit(): Editor = Editor(this)
    class Editor(private val parent: SharedPrefs) {
        private val changes = HashMap<String, Any?>()
        fun putBoolean(k: String, v: Boolean): Editor { changes[k] = v; return this }
        fun putString(k: String, v: String): Editor { changes[k] = v; return this }
        fun putInt(k: String, v: Int): Editor { changes[k] = v; return this }
        fun remove(k: String): Editor { changes[k] = null; return this }
        fun apply() {
            for ((k, v) in changes) {
                if (v == null) parent.values.remove(k) else parent.values[k] = v
            }
        }
        fun commit(): Boolean { apply(); return true }
    }
}

class Context {
    val prefs = SharedPrefs()
    val contentResolver: Any = this
}

fun Context.defaultPrefs(): SharedPrefs = prefs

object Settings {
    object Global {
        var blur = 0
        fun getInt(resolver: Any, key: String, fallback: Int): Int = blur
        fun putInt(resolver: Any, key: String, value: Int): Boolean { blur = value; return true }
    }
}

object Log {
    fun e(tag: String, msg: String) {}
    fun e(tag: String, msg: String, t: Throwable) {}
    fun w(tag: String, msg: String, t: Throwable) {}
}

suspend fun <T> withContext(dispatcher: ExecutorService, block: () -> T): T =
    dispatcher.submit(Callable { block() }).get()

fun <T> runSuspend(block: suspend () -> T): T {
    var outcome: Result<T>? = null
    block.startCoroutine(object : Continuation<T> {
        override val context = EmptyCoroutineContext
        override fun resumeWith(result: Result<T>) { outcome = result }
    })
    return outcome!!.getOrThrow()
}

object BlurUtils {
    private const val PREF_POWERSAVE_BLUR_BACKUP = "powersave_blur_backup"
    private const val SETTING_BLUR = "disable_window_blurs"
    private const val TAG = "BlurUtils"
''' + blur + r'''
}

class ProfileHarness {
    private val context = Context()
    private val prefs = context.prefs
    val dispatcher: ExecutorService = Executors.newSingleThreadExecutor()
    var currentMode = 1
    var fail = -1
    var throwing = -1
    var failTouch = -1
    var notification = 1
    var restored = 0
    var markedChanges = 0
    val hardware = ArrayList<Int>()
    fun markProfileChange() { ++markedChanges }
    fun getValidatedStockValueForMode(mode: Int, key: String): String = "300000"
    fun applyModeHardwareUnchecked(mode: Int): Boolean {
        currentMode = mode
        hardware.add(mode)
        if (throwing == mode) { throwing = -1; throw IllegalStateException("property denied") }
        if (fail == mode) { fail = -1; return false }
        return true
    }
    fun restoreManualValues(mode: Int): Boolean { ++restored; return true }
    fun applyTouchPanel(mode: Int): Boolean = mode != failTouch
    fun updateNotification(mode: Int) { notification = mode }
''' + bodies + r'''
    companion object {
        private const val MODE_BATTERY_SAVER = 0
        private const val MODE_BALANCE = 1
        private const val MODE_PERFORMANCE = 2
        private const val TAG = "test"
        private val PERSIST_KEYS = listOf("cpu_little_min_frequency")
    }

    fun runChecks() {
        check(!applyMode(-1) && !applyMode(3) && hardware.isEmpty())
        check(applyMode(0) && Settings.Global.blur == 1)
        check(applyMode(0) && prefs.getInt("powersave_blur_backup", -1) == 0)
        check(applyMode(1) && Settings.Global.blur == 0 && !prefs.contains("powersave_blur_backup"))
        prefs.edit().putBoolean("cpu_enable", true).putString("cpu_little_min_frequency", "600000").apply()
        val before = HashMap(prefs.values)
        throwing = 2
        check(!applyMode(2) && currentMode == 1 && notification == 1)
        check(prefs.values == before && restored == 1)
        fail = 0
        check(!applyMode(0) && currentMode == 1 && prefs.values == before && Settings.Global.blur == 0)
        failTouch = 2
        check(!applyMode(2) && currentMode == 1 && prefs.values == before)
        failTouch = -1
        val completed = Collections.synchronizedList(ArrayList<Int>())
        val latch = CountDownLatch(3)
        for (mode in 0..2) {
            val ok = runSuspend { setMode(mode) }
            check(ok)
            completed.add(currentMode)
            check(currentMode == mode)
            latch.countDown()
        }
        check(latch.await(5, TimeUnit.SECONDS))
        check(completed == listOf(0, 1, 2) && notification == 2 && markedChanges == 3)
        check(runSuspend { toggleMode() } && currentMode == 0 && Settings.Global.blur == 1 && markedChanges == 4)
        dispatcher.shutdown()
        println("Profiles: rollback after errors, preference preservation, repeat Saver and serialized transitions passed")
    }
}

fun main() {
    ProfileHarness().runChecks()
}
''')


if __name__ == "__main__":
    test_editor_session()
    test_import_boundaries()
    test_drag_grants()
    test_storage_migration()
    test_ceiling_readback()
    test_profile_transaction()
