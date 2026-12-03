package com.sharehub

import android.content.ContentValues
import android.content.Context
import android.net.Uri
import android.os.Environment
import android.os.Handler
import android.os.Looper
import android.provider.MediaStore
import android.provider.OpenableColumns
import androidx.compose.runtime.*
import com.google.android.gms.nearby.Nearby
import com.google.android.gms.nearby.connection.*
import java.io.File
import java.security.MessageDigest
import java.util.concurrent.Executors

data class Rec(val name: String, val incoming: Boolean, val size: Long, val time: Long, val uri: String)
data class Group(val id: String, val name: String, val locked: Boolean, val device: String = "")
data class TextMsg(val text: String, val incoming: Boolean, val time: Long)
data class Transfer(
    val name: String, val total: Long, val done: Long, val incoming: Boolean, val finished: Boolean = false,
    val failed: Boolean = false, val uri: Uri? = null, val speed: Long = 0,
    val t: Long = System.currentTimeMillis(), val b: Long = 0
)

private class Job(val name: String, val ids: List<String>, val hash: String, var retries: Int = 0, val make: () -> Payload?)

object Hub {
    private const val SERVICE = "com.sharehub.service"
    private const val MAX_ACTIVE = 2                 // عدد الملفات المرسلة في نفس الوقت
    private const val HASH_MAX = 300L shl 20         // التحقق بـ SHA-256 للملفات حتى 300MB
    private const val SMALL = 2L shl 20              // ملف صغير < 2MB
    private const val PACK_MIN = 15                  // تجميع الملفات الصغيرة عند 15 ملفاً أو أكثر

    private lateinit var app: Context
    private lateinit var client: ConnectionsClient
    private var strategy = Strategy.P2P_CLUSTER
    private val deviceName get() = Device.profile.name
    private val main = Handler(Looper.getMainLooper())
    private val io = Executors.newSingleThreadExecutor()

    val groups = mutableStateListOf<Group>()
    val members = mutableStateMapOf<String, String>()
    val transfers = mutableStateMapOf<Long, Transfer>()
    val texts = mutableStateListOf<TextMsg>()
    var groupName by mutableStateOf("")
    var hosting by mutableStateOf(false)
    var scanning by mutableStateOf(false)
    var error by mutableStateOf<String?>(null)
    var notice by mutableStateOf<String?>(null)
    var queued by mutableIntStateOf(0)
    val selected = mutableStateListOf<String>()
    private fun targets() = selected.filter { it in members }.ifEmpty { members.keys.toList() }
    private var pin = ""

    private val names = mutableMapOf<Long, String>()
    private val hashes = mutableMapOf<Long, String>()
    private val files = mutableMapOf<Long, Payload.File>()
    private val startAt = mutableMapOf<Long, Long>()
    private val checked = HashSet<Long>()
    private val queue = ArrayDeque<Job>()
    private val jobs = mutableMapOf<Long, Job>()

    fun init(ctx: Context) {
        app = ctx.applicationContext
        client = Nearby.getConnectionsClient(app)
        Device.init(app); loadHistory()
    }

    // ---------- History ----------
    val history = mutableStateListOf<Rec>()
    var keepInternet by mutableStateOf(false)
    var peakSpeed by mutableLongStateOf(0L)
    private fun prefs() = app.getSharedPreferences("hub", Context.MODE_PRIVATE)
    private fun loadHistory() {
        runCatching {
            history.clear()
            prefs().getString("h", "")!!.lines().forEach { l ->
                l.split("\t").takeIf { it.size == 5 }?.let { history.add(Rec(it[0], it[1] == "1", it[2].toLong(), it[3].toLong(), it[4])) }
            }
        }
    }
    private fun addHistory(r: Rec) {
        history.add(0, r)
        while (history.size > 100) history.removeAt(history.lastIndex)
        prefs().edit().putString("h", history.joinToString("\n") {
            "${it.name.replace(Regex("[\t\n]"), " ")}\t${if (it.incoming) 1 else 0}\t${it.size}\t${it.time}\t${it.uri}"
        }).apply()
    }
    fun clearHistory() { history.clear(); prefs().edit().remove("h").apply() }

    // ---------- Share-in from other apps ----------
    val sharedItems = mutableStateListOf<Item>()
    val sharedTexts = mutableStateListOf<String>()
    /** Returns true when a connection must be started to deliver the shared content. */
    fun consumeShared(): Boolean {
        val items = sharedItems.toList(); val tx = sharedTexts.toList()
        if (items.isEmpty() && tx.isEmpty()) return false
        sharedItems.clear(); sharedTexts.clear()
        if (members.isNotEmpty()) { sendItems(items); tx.forEach { sendText(it) }; return false }
        pending.addAll(items); pendingTexts.addAll(tx)
        return !hosting && !scanning
    }

    private var auto: Pair<String, String>? = null
    fun qrPayload() = "sharehub|$groupName|$pin"
    private fun startSvc() = androidx.core.content.ContextCompat.startForegroundService(app, android.content.Intent(app, TransferService::class.java))

    // ---------- Quick tap mode (1-to-1, highest throughput) ----------
    var quick by mutableStateOf(false)
    val pending = mutableListOf<Item>()
    val pendingTexts = mutableListOf<String>()

    fun startQuickSend() {
        val chars = "ABCDEFGHJKLMNPQRSTUVWXYZ23456789"
        val token = (1..6).map { chars.random() }.joinToString("")
        quick = true; strategy = Strategy.P2P_POINT_TO_POINT
        Tap.token = token; groupName = "Q:$token"; hosting = true; pin = ""; startSvc()
        client.startAdvertising(
            "Q:$token|$deviceName|0|${Device.profile.tier}", SERVICE, connCb,
            AdvertisingOptions.Builder().setStrategy(strategy).setLowPower(false).setDisruptiveUpgrade(true).build()
        )
    }

    fun startQuickReceive() { quick = true; strategy = Strategy.P2P_POINT_TO_POINT; startScan() }

    /** Called when the NFC tap delivers the sender's token. */
    fun connectToken(token: String) {
        val name = "Q:$token"
        groups.firstOrNull { it.name == name }?.let { auto = null; join(it, ""); return }
        auto = name to ""
    }

    // ---------- Create / Join ----------
    fun createGroup(name: String, password: String) {
        groupName = name; hosting = true; pin = password; startSvc()
        client.startAdvertising(
            "$name|$deviceName|${if (password.isEmpty()) 0 else 1}|${Device.profile.tier}", SERVICE, connCb,
            AdvertisingOptions.Builder().setStrategy(strategy).setLowPower(false).setDisruptiveUpgrade(quick || !keepInternet).build()
        )
    }

    fun startScan(autoName: String? = null, autoPin: String = "") {
        scanning = true; groups.clear(); error = null
        auto = autoName?.let { it to autoPin }; startSvc()
        client.startDiscovery(SERVICE, object : EndpointDiscoveryCallback() {
            override fun onEndpointFound(id: String, info: DiscoveredEndpointInfo) {
                val p = info.endpointName.split("|")
                if (groups.none { it.id == id }) {
                    val g = Group(id, p[0], p.getOrNull(2) == "1", p.getOrElse(1) { "" })
                    groups.add(g)
                    auto?.let { if (it.first == g.name) { auto = null; join(g, it.second) } }
                }
            }
            override fun onEndpointLost(id: String) { groups.removeAll { it.id == id } }
        }, DiscoveryOptions.Builder().setStrategy(strategy).setLowPower(false).build())
    }

    fun join(g: Group, password: String) {
        groupName = g.name; error = null
        client.requestConnection("x|$deviceName|$password|${Device.profile.tier}", g.id, connCb)
    }

    fun leave() {
        client.stopAllEndpoints(); client.stopAdvertising(); client.stopDiscovery()
        app.stopService(android.content.Intent(app, TransferService::class.java)); auto = null
        members.clear(); groups.clear(); transfers.clear(); selected.clear(); texts.clear()
        queue.clear(); jobs.clear(); files.clear(); pendingTexts.clear(); queued = 0; notice = null
        hosting = false; scanning = false; groupName = ""; pin = ""; error = null
        quick = false; strategy = Strategy.P2P_CLUSTER; Tap.token = null; pending.clear(); peakSpeed = 0
    }

    private val connCb = object : ConnectionLifecycleCallback() {
        override fun onConnectionInitiated(id: String, info: ConnectionInfo) {
            val p = info.endpointName.split("|")
            if (hosting && pin.isNotEmpty() && p.getOrNull(2) != pin) { client.rejectConnection(id); return }
            members[id] = p.getOrElse(1) { "?" } + " " + "⚡".repeat(p.getOrNull(3)?.toIntOrNull() ?: 1)
            client.acceptConnection(id, payloadCb)
        }
        override fun onConnectionResult(id: String, r: ConnectionResolution) {
            if (!r.status.isSuccess) { members.remove(id); if (!hosting) error = "تعذّر الاتصال، تأكد من كلمة السر" }
            else {
                client.stopDiscovery()
                if (quick) { client.stopAdvertising(); Tap.token = null }
                if (pending.isNotEmpty()) { val l = pending.toList(); pending.clear(); sendItems(l) }
                if (pendingTexts.isNotEmpty()) { val l = pendingTexts.toList(); pendingTexts.clear(); l.forEach { sendText(it) } }
            }
        }
        override fun onDisconnected(id: String) { members.remove(id); selected.remove(id) }
    }

    // ---------- Sending (queue: 2 files at a time) ----------
    fun sendItem(i: Item) { if (i.kind == 0) sendApp(i.title, i.paths) else i.uri?.let { sendUri(it) } }

    /** Many small files are packed into one archive: far faster than thousands of tiny transfers. */
    fun sendItems(list: List<Item>) {
        if (targets().isEmpty()) return
        val ids = targets()
        val small = list.filter { it.kind != 0 && it.uri != null && it.size in 1 until SMALL }
        if (small.size >= PACK_MIN) {
            val smallKeys = small.map { it.key }.toSet()
            io.execute { pack(small, ids) }
            list.filter { it.key !in smallKeys }.forEach { sendItem(it) }
        } else list.forEach { sendItem(it) }
    }

    fun sendUri(uri: Uri) {
        val ids = targets().ifEmpty { return }
        io.execute {
            val (name, size) = meta(uri)
            val h = if (size in 1..HASH_MAX) hashOf { app.contentResolver.openInputStream(uri) } else ""
            main.post { enqueue(name, ids, h) { app.contentResolver.openFileDescriptor(uri, "r")?.let { Payload.fromFile(it) } } }
        }
    }

    // Split APKs are zipped into one .apks file so the app arrives complete
    fun sendApp(label: String, paths: List<String>) {
        val ids = targets().ifEmpty { return }
        val safe = label.replace(Regex("[^\\p{L}\\p{N} _-]"), "_")
        io.execute {
            if (paths.size == 1) {
                val f = File(paths[0])
                val h = if (f.length() <= HASH_MAX) hashOf { f.inputStream() } else ""
                main.post { enqueue("$safe.apk", ids, h) { Payload.fromFile(f) } }
            } else {
                val out = File(app.cacheDir, "$safe.apks")
                java.util.zip.ZipOutputStream(out.outputStream().buffered(1 shl 20)).use { z ->
                    z.setLevel(0)
                    paths.forEach { p ->
                        z.putNextEntry(java.util.zip.ZipEntry(File(p).name))
                        File(p).inputStream().use { it.copyTo(z, 1 shl 20) }
                        z.closeEntry()
                    }
                }
                val h = if (out.length() <= HASH_MAX) hashOf { out.inputStream() } else ""
                main.post { enqueue("$safe.apks", ids, h) { Payload.fromFile(out) } }
            }
        }
    }

    private fun pack(items: List<Item>, ids: List<String>) {
        val f = File(app.cacheDir, "pack-${System.currentTimeMillis()}.shpack")
        val used = HashSet<String>()
        java.util.zip.ZipOutputStream(f.outputStream().buffered(1 shl 20)).use { z ->
            z.setLevel(0)
            items.forEach { it0 ->
                var nm = it0.title; var k = 1
                while (!used.add(nm)) nm = "${k++}_${it0.title}"
                runCatching {
                    app.contentResolver.openInputStream(it0.uri!!)?.use { s ->
                        z.putNextEntry(java.util.zip.ZipEntry(nm)); s.copyTo(z, 1 shl 20); z.closeEntry()
                    }
                }
            }
        }
        val h = hashOf { f.inputStream() }
        main.post { enqueue("ShareHub-${items.size}-files.shpack", ids, h) { Payload.fromFile(f) } }
    }

    fun sendText(text: String) {
        val ids = targets().ifEmpty { return }
        val t = text.take(12000)
        client.sendPayload(ids, Payload.fromBytes("TXT:$t".toByteArray()))
        texts.add(0, TextMsg(t, false, System.currentTimeMillis()))
    }

    /** يرسل ملف 32MB تجريبياً؛ يحذفه المستلم ويظهر الطرفان السرعة الفعلية. */
    fun speedTest() {
        val ids = targets().ifEmpty { return }
        notice = "⚡ جارٍ اختبار السرعة…"
        io.execute {
            val f = File(app.cacheDir, "speedtest.bin")
            if (!f.exists() || f.length() != (32L shl 20)) {
                f.outputStream().buffered(1 shl 20).use { o ->
                    val b = ByteArray(1 shl 20); java.util.Random().nextBytes(b); repeat(32) { o.write(b) }
                }
            }
            main.post { enqueue("__speedtest__.bin", ids, "") { Payload.fromFile(f) } }
        }
    }

    private fun enqueue(name: String, ids: List<String>, hash: String, make: () -> Payload?) {
        queue.addLast(Job(name, ids, hash, 0, make)); pump()
    }

    private fun activeOut() = transfers.values.count { !it.incoming && !it.finished && !it.failed }

    private fun pump() {
        while (queue.isNotEmpty() && activeOut() < MAX_ACTIVE) {
            val j = queue.removeFirst()
            val p = runCatching { j.make() }.getOrNull() ?: continue
            client.sendPayload(j.ids, Payload.fromBytes("M|${p.id}|${j.hash}|${j.name}".toByteArray()))
            client.sendPayload(j.ids, p)
            transfers[p.id] = Transfer(j.name, 1, 0, incoming = false)
            jobs[p.id] = j; startAt[p.id] = System.currentTimeMillis()
        }
        queued = queue.size
    }

    fun cancel(id: Long) {
        client.cancelPayload(id); transfers.remove(id); jobs.remove(id); files.remove(id); pump()
    }

    fun cancelAll() {
        queue.clear(); queued = 0
        transfers.filter { !it.value.finished }.keys.toList().forEach { cancel(it) }
    }

    fun retry(id: Long) {
        val j = jobs[id] ?: return
        transfers.remove(id); jobs.remove(id); j.retries = 0
        queue.addFirst(j); pump()
    }

    // ---------- Receiving ----------
    private val payloadCb = object : PayloadCallback() {
        override fun onPayloadReceived(id: String, p: Payload) {
            when (p.type) {
                Payload.Type.BYTES -> {
                    val s = String(p.asBytes()!!)
                    when {
                        s.startsWith("TXT:") -> {
                            texts.add(0, TextMsg(s.removePrefix("TXT:"), true, System.currentTimeMillis()))
                            notice = "💬 وصلتك رسالة جديدة"
                        }
                        s.startsWith("M|") -> s.split("|", limit = 4).let {
                            if (it.size == 4) { val pid = it[1].toLong(); hashes[pid] = it[2]; names[pid] = it[3] }
                        }
                    }
                }
                Payload.Type.FILE -> {
                    files[p.id] = p.asFile()!!
                    transfers[p.id] = Transfer(names[p.id] ?: "file", 1, 0, incoming = true)
                    startAt[p.id] = System.currentTimeMillis()
                }
            }
        }

        override fun onPayloadTransferUpdate(id: String, u: PayloadTransferUpdate) {
            val old = transfers[u.payloadId] ?: return
            val name = names[u.payloadId] ?: old.name
            when (u.status) {
                PayloadTransferUpdate.Status.IN_PROGRESS -> {
                    // لا نبدأ استلام ملف أكبر من المساحة الحرة
                    if (old.incoming && checked.add(u.payloadId)) {
                        val free = Environment.getExternalStorageDirectory().usableSpace
                        if (u.totalBytes > free - (50L shl 20)) {
                            client.cancelPayload(u.payloadId); transfers.remove(u.payloadId); files.remove(u.payloadId)
                            notice = "⚠️ مساحة التخزين غير كافية لاستلام $name"
                            return
                        }
                    }
                    val now = System.currentTimeMillis(); val dt = now - old.t
                    val tick = dt >= 300
                    val inst = if (tick) (u.bytesTransferred - old.b) * 1000 / dt else old.speed
                    val sp = if (!tick || old.speed == 0L) inst else (old.speed * 0.6 + inst * 0.4).toLong()
                    if (tick && sp > peakSpeed) peakSpeed = sp
                    if (tick) transfers[u.payloadId] = old.copy(
                        name = name, total = u.totalBytes.coerceAtLeast(1), done = u.bytesTransferred, speed = sp,
                        t = now, b = u.bytesTransferred)
                }
                PayloadTransferUpdate.Status.SUCCESS -> onSuccess(u.payloadId, old, name)
                PayloadTransferUpdate.Status.CANCELED -> {
                    transfers.remove(u.payloadId); jobs.remove(u.payloadId); files.remove(u.payloadId); pump()
                }
                PayloadTransferUpdate.Status.FAILURE -> {
                    files.remove(u.payloadId)
                    if (old.incoming) {
                        transfers.remove(u.payloadId); notice = "⚠️ فشل استلام ${old.name}"
                    } else {
                        val j = jobs[u.payloadId]
                        if (j != null && j.retries < 2 && members.isNotEmpty()) {
                            j.retries++; transfers.remove(u.payloadId); jobs.remove(u.payloadId)
                            queue.addFirst(j); notice = "↻ إعادة محاولة إرسال ${j.name}"
                        } else transfers[u.payloadId] = old.copy(failed = true, speed = 0)
                    }
                    pump()
                }
            }
        }
    }

    private fun onSuccess(id: Long, old: Transfer, name: String) {
        // اختبار السرعة: نحذف الملف ونعرض المتوسط فقط
        if (name.startsWith("__speedtest")) {
            files.remove(id)?.asUri()?.let { runCatching { app.contentResolver.delete(it, null, null) } }
            val el = (System.currentTimeMillis() - (startAt[id] ?: 0L)).coerceAtLeast(1)
            transfers.remove(id); jobs.remove(id)
            notice = "⚡ سرعة الاتصال ≈ %.1f MB/ث".format(old.total * 1000.0 / el / 1048576.0)
            pump(); return
        }
        val saved = files.remove(id)?.let { save(it, name) }
        transfers[id] = old.copy(name = name, done = old.total, finished = true, speed = 0, uri = saved)
        if (!old.finished) addHistory(Rec(name, old.incoming, old.total, System.currentTimeMillis(), saved?.toString() ?: ""))
        jobs.remove(id)
        // التحقق من سلامة الملف المستلم (SHA-256) ثم فك الحزم
        val expected = hashes.remove(id)
        if (old.incoming && saved != null) io.execute {
            val ok = expected.isNullOrEmpty() || hashOf { app.contentResolver.openInputStream(saved) } == expected
            if (!ok) main.post {
                transfers[id]?.let { transfers[id] = it.copy(failed = true) }
                notice = "⚠️ الملف $name وصل تالفاً، أعد طلب إرساله"
            } else if (name.endsWith(".shpack")) runCatching { unpack(saved, name) }
        }
        pump()
    }

    private fun save(f: Payload.File, name: String): Uri? {
        val src = f.asUri() ?: return null
        // fast path: rename in place, no second full copy of the file
        runCatching {
            val rv = ContentValues().apply {
                put(MediaStore.MediaColumns.DISPLAY_NAME, name)
                put(MediaStore.MediaColumns.RELATIVE_PATH, "Download/ShareHub")
            }
            if (app.contentResolver.update(src, rv, null, null) > 0) return src
        }
        val cv = ContentValues().apply {
            put(MediaStore.Downloads.DISPLAY_NAME, name)
            put(MediaStore.Downloads.RELATIVE_PATH, "Download/ShareHub")
        }
        val dst = app.contentResolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, cv) ?: return null
        app.contentResolver.openInputStream(src)?.use { i ->
            app.contentResolver.openOutputStream(dst)?.use { o -> i.copyTo(o, 1 shl 20) }
        }
        runCatching { app.contentResolver.delete(src, null, null) }
        return dst
    }

    private fun unpack(uri: Uri, packName: String) {
        var n = 0
        val folder = "Download/ShareHub/" + packName.removeSuffix(".shpack")
        java.util.zip.ZipInputStream(app.contentResolver.openInputStream(uri)?.buffered() ?: return).use { z ->
            while (true) {
                val e = z.nextEntry ?: break
                if (e.isDirectory) continue
                val nm = e.name.substringAfterLast('/')
                val mime = android.webkit.MimeTypeMap.getSingleton()
                    .getMimeTypeFromExtension(nm.substringAfterLast('.', "").lowercase()) ?: "application/octet-stream"
                val cv = ContentValues().apply {
                    put(MediaStore.Downloads.DISPLAY_NAME, nm)
                    put(MediaStore.Downloads.RELATIVE_PATH, folder)
                    put(MediaStore.Downloads.MIME_TYPE, mime)
                }
                val dst = app.contentResolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, cv) ?: continue
                app.contentResolver.openOutputStream(dst)?.use { o -> z.copyTo(o, 1 shl 20) }
                n++
            }
        }
        runCatching { app.contentResolver.delete(uri, null, null) }
        main.post { notice = "📦 تم فك $n ملف في Download/ShareHub" }
    }

    // ---------- helpers ----------
    private fun meta(uri: Uri): Pair<String, Long> {
        var n = "file"; var s = 0L
        app.contentResolver.query(uri, null, null, null, null)?.use { c ->
            if (c.moveToFirst()) {
                c.getColumnIndex(OpenableColumns.DISPLAY_NAME).takeIf { it >= 0 }?.let { n = c.getString(it) ?: n }
                c.getColumnIndex(OpenableColumns.SIZE).takeIf { it >= 0 }?.let { s = c.getLong(it) }
            }
        }
        return n to s
    }

    private fun hashOf(open: () -> java.io.InputStream?): String = runCatching {
        val md = MessageDigest.getInstance("SHA-256")
        val buf = ByteArray(1 shl 20)
        open()?.use { s -> while (true) { val r = s.read(buf); if (r < 0) break; md.update(buf, 0, r) } }
        md.digest().joinToString("") { "%02x".format(it) }
    }.getOrDefault("")
}
