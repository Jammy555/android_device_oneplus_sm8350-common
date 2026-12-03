#!/usr/bin/env python3
"""Run production history writes/retention with transaction fakes and in-memory SQLite.

Usage: test_dock_retention.py <kotlin-command.json> <output-directory>
No real history or attachment files are deleted by this harness.
"""
from pathlib import Path
import json
import re
import sqlite3
import subprocess
import sys

src = Path(__file__).resolve().parents[1] / 'src/org/lineageos/device/DeviceSettings'
source = (src / 'dock/DockDatabase.kt').read_text()
out = Path(sys.argv[2]).resolve()
out.mkdir(parents=True, exist_ok=False)


def method(name):
    match = re.search(r'    (?:private )?fun ' + name + r'\(', source)
    assert match, name
    start = source.index('{', match.start())
    end, depth = start + 1, 1
    while depth:
        depth += (source[end] == '{') - (source[end] == '}')
        end += 1
    return source[match.start():end]


methods = [method('importItems')]
if 'fun insertRow(' in source:
    methods += [method('insertItem'), method('insertRow'), method('pruneToLimit')]
else:
    methods += [method('insertItem')]

code = '''
class ContentValues : HashMap<String, Any?>()
class DockItem {
 var id=0L;var type=1;var textContent:String?=null;var filePath:String?=null
 var thumbnailPath:String?=null;var sourcePackage:String?=null;var sourceLabel:String?=null
 var mimeType:String?=null;var timestamp=0L
 companion object { const val TYPE_TEXT=1;const val TYPE_FILE=3 }
}
class Cursor(val rows:List<List<Any?>>):AutoCloseable {
 var index=-1
 fun moveToFirst():Boolean {index=0;return rows.isNotEmpty()}
 fun moveToNext():Boolean {index++;return index<rows.size}
 fun getLong(i:Int)=(rows[index][i] as Number).toLong()
 fun getString(i:Int)=rows[index][i] as String?
 override fun close() {}
}
class SQLiteDatabase {
 val rows=mutableListOf<MutableMap<String,Any?>>()
 var snapshot=listOf<Map<String,Any?>>()
 var transaction=false;var successful=false;var failPrune=false;var failCommit=false
 var next=1L
 fun beginTransaction() {check(!transaction);transaction=true;successful=false;snapshot=rows.map {it.toMap()}}
 fun setTransactionSuccessful() {if(failCommit) error("commit failed");successful=true}
 fun endTransaction() {if(!successful) {rows.clear();rows.addAll(snapshot.map {it.toMutableMap()})};transaction=false}
 fun ordered()=rows.sortedWith(compareByDescending<Map<String,Any?>> {(it["timestamp"] as Number).toLong()}.thenByDescending {(it["_id"] as Number).toLong()})
 fun selected(where:String?,args:Array<String>?):List<MutableMap<String,Any?>> = when {
  where==null -> rows
  where.contains("NOT IN") -> {if(failPrune) error("prune failed");val keep=ordered().take(args!![0].toInt()).map {it["_id"]}.toSet();rows.filter {it["_id"] !in keep}}
  where.contains("text_content") -> rows.filter {it["type"].toString()==args!![0] && it["text_content"]==args[1]}
  else -> rows.filter {it["_id"].toString()==args!![0]}
 }
 fun query(table:String,cols:Array<String>,where:String?,args:Array<String>?,group:String?,having:String?,order:String?,limit:String?=null):Cursor {
  return Cursor(selected(where,args).map {row->cols.map {row[it]}})
 }
 fun update(table:String,values:ContentValues,where:String,args:Array<String>):Int {val selected=selected(where,args);selected.forEach {it.putAll(values)};return selected.size}
 fun insertOrThrow(table:String,hack:String?,values:ContentValues):Long {val id=next++;rows.add(values.toMutableMap().apply {put("_id",id)});return id}
 fun delete(table:String,where:String?,args:Array<String>?):Int {val ids=selected(where,args).map {it["_id"]}.toSet();rows.removeAll {it["_id"] in ids};return ids.size}
}
class Prefs {var limit=0;fun getInt(key:String,fallback:Int)=limit}
object SmartDockService {const val KEY_HISTORY_LIMIT="retention"}
class Harness {
 val writableDatabase=SQLiteDatabase();val prefs=Prefs();val deleted=mutableListOf<String>();var notifications=0
 fun notifyDataChanged() {check(!writableDatabase.transaction);notifications++}
 fun safeDeleteFile(path:String) {
  check(!writableDatabase.transaction)
  if(writableDatabase.rows.none {it["file_path"]==path || it["thumbnail_path"]==path}) deleted.add(path)
 }
 val TABLE_ITEMS="dock_items";val COL_ID="_id";val COL_TYPE="type";val COL_TEXT_CONTENT="text_content"
 val COL_FILE_PATH="file_path";val COL_THUMBNAIL_PATH="thumbnail_path";val COL_SOURCE_PKG="source_pkg"
 val COL_SOURCE_LABEL="source_label";val COL_MIME_TYPE="mime_type";val COL_TIMESTAMP="timestamp"
'''
code += '\n'.join(methods) + '\n}\n'
code += '''
fun main() {
 var passed=0
 fun test(name:String,run:()->Unit) {run();passed++;println("PASS "+name)}
 fun item(n:Int)=DockItem().apply {type=DockItem.TYPE_FILE;textContent="clip $n";timestamp=n.toLong();filePath="file-$n";thumbnailPath="thumb-$n"}
 fun batch(h:Harness,from:Int,to:Int)=h.importItems {insert->for(n in from..to) insert(item(n))}
 test("Infinite retains more than 100 entries") {val h=Harness();batch(h,1,120);check(h.writableDatabase.rows.size==120 && h.deleted.isEmpty())}
 for(limit in listOf(50,100)) {
  test("finite $limit keeps newest entries and cleans after commit") {
   val h=Harness();h.prefs.limit=limit;batch(h,1,121)
   check(h.writableDatabase.rows.size==limit);check(h.deleted.size==(121-limit)*2)
   check(h.writableDatabase.rows.minOf {(it["timestamp"] as Long)}==122L-limit)
   check(h.notifications==1)
  }
 }
 test("equal timestamps keep highest IDs") {
  val h=Harness();h.prefs.limit=50
  h.importItems {insert->for(n in 1..55) insert(item(n).apply {timestamp=0})}
  check(h.writableDatabase.rows.minOf {it["_id"] as Long}==6L)
 }
 test("invalid persisted limit retains history") {val h=Harness();h.prefs.limit=-1;batch(h,1,120);check(h.writableDatabase.rows.size==120 && h.deleted.isEmpty())}
 test("lowered finite choice trims existing history in an empty batch") {val h=Harness();batch(h,1,120);h.prefs.limit=50;h.importItems {};check(h.writableDatabase.rows.size==50)}
 test("switching back to Infinite stops pruning") {val h=Harness();h.prefs.limit=50;batch(h,1,60);h.prefs.limit=0;batch(h,61,180);check(h.writableDatabase.rows.size==170)}
 test("single captures use the same retention transaction") {val h=Harness();h.prefs.limit=50;for(n in 1..51) h.insertItem(item(n));check(h.writableDatabase.rows.size==50)}
 test("dedup refresh retains a text clip without evicting another") {
  val h=Harness();h.prefs.limit=50
  for(n in 1..50) h.insertItem(DockItem().apply {textContent="text $n";timestamp=n.toLong()})
  val id=h.insertItem(DockItem().apply {textContent="text 1";timestamp=100})
  check(id==1L && h.writableDatabase.rows.size==50 && h.deleted.isEmpty())
 }
 test("invalid archive rolls back inserted rows and retains old attachments") {
  val h=Harness();batch(h,1,55);val before=h.writableDatabase.rows.map {it.toMap()};h.prefs.limit=50
  try {h.importItems {insert->insert(item(100));error("invalid second archive row")};error("expected failure")} catch(e:IllegalStateException) {check(e.message=="invalid second archive row")}
  check(h.writableDatabase.rows==before && h.deleted.isEmpty() && h.notifications==1)
 }
 for(fail in listOf("prune","commit")) {
  test("$fail failure rolls back the new clip and all evictions") {
   val h=Harness();batch(h,1,55);val before=h.writableDatabase.rows.map {it.toMap()};h.prefs.limit=50
   if(fail=="prune") h.writableDatabase.failPrune=true else h.writableDatabase.failCommit=true
   var failed=false;try {h.insertItem(item(100))} catch(e:IllegalStateException) {failed=true}
   check(failed && h.writableDatabase.rows==before && h.deleted.isEmpty() && h.notifications==1)
  }
 }
 test("retained rows can share an evicted attachment") {
  val h=Harness();h.prefs.limit=50
  h.importItems {insert->for(n in 1..51) insert(item(n).apply {filePath="shared";thumbnailPath=null})}
  check(h.writableDatabase.rows.size==50 && "shared" !in h.deleted)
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
    if name == 'tests' or result.returncode:
        print(result.stdout + result.stderr)
    if result.returncode:
        raise SystemExit(result.returncode)

# Execute the production eviction predicate in real SQLite, including timestamp ties.
predicate = re.search(r'val excess = "([^"]+)"', source).group(1)
for key, value in [('COL_ID', '_id'), ('TABLE_ITEMS', 'dock_items'), ('COL_TIMESTAMP', 'timestamp')]:
    predicate = predicate.replace('$' + key, value)
db = sqlite3.connect(':memory:')
db.execute('CREATE TABLE dock_items (_id INTEGER PRIMARY KEY, timestamp INTEGER)')
db.executemany('INSERT INTO dock_items VALUES (?, ?)', [(i, i // 2) for i in range(1, 122)])
evicted = db.execute('SELECT _id FROM dock_items WHERE ' + predicate, (50,)).fetchall()
assert evicted == [(i,) for i in range(1, 72)], evicted
db.execute('DELETE FROM dock_items WHERE ' + predicate, (50,))
assert db.execute('SELECT COUNT(*), MIN(_id) FROM dock_items').fetchone() == (50, 72)
assert 'onValueChangeFinished = { vm.setHistoryLimit(historyLimit) }' in (src / 'ui/dock/DockSettingsScreen.kt').read_text()
assert 'dock_history_retention_limit' in (src / 'dock/SmartDockService.kt').read_text()
assert '"$COL_FILE_PATH=? OR $COL_THUMBNAIL_PATH=?"' in method('safeDeleteFile')
print('PASS production eviction SQL, released slider choice and attachment reference guard')
