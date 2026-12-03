package com.sharehub

import android.Manifest
import android.content.ContentUris
import android.content.Context
import android.content.pm.ApplicationInfo
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.provider.MediaStore
import android.provider.OpenableColumns
import android.util.LruCache
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.*
import androidx.compose.animation.core.*
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.itemsIndexed
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.graphics.drawable.toBitmap
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext

/** kind: 0 تطبيق، 1 صورة، 2 فيديو، 3 صوت، 4 ملف عام */
data class Item(
    val key: String, val kind: Int, val title: String, val size: Long, val uri: Uri?,
    val paths: List<String> = emptyList(), val pkg: String = ""
)

object Thumbs {
    val cache = LruCache<String, ImageBitmap>(300)
    fun load(ctx: Context, it: Item): ImageBitmap? = runCatching {
        val bm = if (it.kind == 0) ctx.packageManager.getApplicationIcon(it.pkg).toBitmap(128, 128)
        else ctx.contentResolver.loadThumbnail(it.uri!!, android.util.Size(256, 256), null)
        bm.asImageBitmap().also { b -> cache.put(it.key, b) }
    }.getOrNull()
}

object Lib {
    fun load(ctx: Context, kind: Int): List<Item> = runCatching {
        when (kind) {
            0 -> apps(ctx)
            1 -> media(ctx, MediaStore.Images.Media.EXTERNAL_CONTENT_URI, 1)
            2 -> media(ctx, MediaStore.Video.Media.EXTERNAL_CONTENT_URI, 2)
            3 -> media(ctx, MediaStore.Audio.Media.EXTERNAL_CONTENT_URI, 3)
            else -> emptyList()
        }
    }.getOrDefault(emptyList())

    private fun apps(ctx: Context): List<Item> {
        val pm = ctx.packageManager
        return pm.getInstalledApplications(0).filter { it.flags and ApplicationInfo.FLAG_SYSTEM == 0 }.map {
            val paths = listOf(it.sourceDir) + (it.splitSourceDirs ?: emptyArray())
            Item("a:${it.packageName}", 0, pm.getApplicationLabel(it).toString(),
                paths.sumOf { p -> java.io.File(p).length() }, null, paths, it.packageName)
        }.sortedBy { it.title.lowercase() }
    }

    private fun media(ctx: Context, col: Uri, kind: Int): List<Item> {
        val out = ArrayList<Item>()
        val proj = arrayOf(MediaStore.MediaColumns._ID, MediaStore.MediaColumns.DISPLAY_NAME, MediaStore.MediaColumns.SIZE)
        ctx.contentResolver.query(col, proj, null, null, "${MediaStore.MediaColumns.DATE_ADDED} DESC")?.use { c ->
            val ci = c.getColumnIndexOrThrow(MediaStore.MediaColumns._ID)
            val cn = c.getColumnIndexOrThrow(MediaStore.MediaColumns.DISPLAY_NAME)
            val cs = c.getColumnIndexOrThrow(MediaStore.MediaColumns.SIZE)
            while (c.moveToNext() && out.size < 3000) {
                val uri = ContentUris.withAppendedId(col, c.getLong(ci))
                out.add(Item("m:$uri", kind, c.getString(cn) ?: "file", c.getLong(cs), uri))
            }
        }
        return out
    }

    fun fromUri(ctx: Context, uri: Uri): Item {
        var name = "file"; var size = 0L
        ctx.contentResolver.query(uri, null, null, null, null)?.use { c ->
            if (c.moveToFirst()) {
                c.getColumnIndex(OpenableColumns.DISPLAY_NAME).takeIf { it >= 0 }?.let { name = c.getString(it) ?: name }
                c.getColumnIndex(OpenableColumns.SIZE).takeIf { it >= 0 }?.let { size = c.getLong(it) }
            }
        }
        return Item("u:$uri", 4, name, size, uri)
    }
}

// ======================= الشاشة الرئيسية للمكتبة =======================
@Composable
fun Library(sendNow: Boolean, actionLabel: String, onBack: () -> Unit, onAction: (List<Item>) -> Unit) {
    val ctx = LocalContext.current
    val haptic = LocalHapticFeedback.current
    val needed = remember {
        if (Build.VERSION.SDK_INT >= 33) arrayOf(Manifest.permission.READ_MEDIA_IMAGES, Manifest.permission.READ_MEDIA_VIDEO, Manifest.permission.READ_MEDIA_AUDIO)
        else arrayOf(Manifest.permission.READ_EXTERNAL_STORAGE)
    }
    fun hasAll() = needed.all { ctx.checkSelfPermission(it) == PackageManager.PERMISSION_GRANTED }
    var granted by remember { mutableStateOf(hasAll()) }
    val ask = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { granted = hasAll() }

    val sel = remember { mutableStateMapOf<String, Item>() }
    val sent = remember { mutableStateListOf<String>() }
    var tab by remember { mutableIntStateOf(0) }
    var cur by remember { mutableStateOf<List<Item>>(emptyList()) }
    var toastText by remember { mutableStateOf("") }
    var toastShow by remember { mutableStateOf(false) }
    LaunchedEffect(toastText, toastShow) { if (toastShow) { delay(1800); toastShow = false } }
    fun toastIt(t: String) { toastText = t; toastShow = true }

    val saf = rememberLauncherForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { l ->
        l.forEach { u -> val i = Lib.fromUri(ctx, u); sel[i.key] = i }
    }

    fun onTap(i: Item) {
        if (sel.isNotEmpty() || !sendNow) {
            if (sel.containsKey(i.key)) sel.remove(i.key) else sel[i.key] = i
            haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
        } else if (Hub.members.isEmpty()) {
            toastIt("لا يوجد جهاز متصل")
        } else {
            Hub.sendItem(i); sent.add(i.key); toastIt("⬆️ جارٍ إرسال ${i.title}")
            haptic.performHapticFeedback(HapticFeedbackType.LongPress)
        }
    }
    fun onHold(i: Item) { sel[i.key] = i; haptic.performHapticFeedback(HapticFeedbackType.LongPress) }

    Column(Modifier.fillMaxSize()) {
        Row(Modifier.padding(start = 8.dp, end = 16.dp, top = 8.dp), verticalAlignment = Alignment.CenterVertically) {
            TextButton(onClick = onBack) { Text("→ رجوع") }
            Spacer(Modifier.weight(1f))
            if (tab != 4) TextButton(onClick = {
                val all = cur.isNotEmpty() && cur.all { sel.containsKey(it.key) }
                if (all) cur.forEach { sel.remove(it.key) } else cur.forEach { sel[it.key] = it }
            }) { Text("تحديد الكل") }
        }
        Column(Modifier.padding(horizontal = 20.dp, vertical = 4.dp)) {
            Text("اختر ما تريد إرساله", fontSize = 24.sp, fontWeight = FontWeight.Bold, color = P.text)
            Text(
                if (sendNow) "اضغط للإرسال المباشر  •  اضغط مطولاً للتحديد" else "اضغط لتحديد العناصر ثم تابع",
                color = P.sub, fontSize = 12.sp
            )
        }
        Spacer(Modifier.height(12.dp))
        LibTabs(tab) { tab = it }

        Box(Modifier.weight(1f)) {
            AnimatedContent(
                tab, Modifier.fillMaxSize(),
                transitionSpec = {
                    val d = if (targetState > initialState) -1 else 1
                    (slideInHorizontally(tween(320)) { d * it / 4 } + fadeIn(tween(320))) togetherWith
                        (slideOutHorizontally(tween(220)) { -d * it / 4 } + fadeOut(tween(160)))
                },
                label = "libtabs"
            ) { t ->
                LibGrid(t, granted, sel, sent, ::onTap, ::onHold, { cur = it }, { ask.launch(needed) }, { saf.launch(arrayOf("*/*")) })
            }

            AnimatedVisibility(
                toastShow, Modifier.align(Alignment.TopCenter).padding(top = 8.dp),
                enter = slideInVertically(spring(Spring.DampingRatioMediumBouncy)) { -it } + fadeIn(),
                exit = slideOutVertically { -it } + fadeOut()
            ) {
                Text(toastText, color = Color.White, fontSize = 13.sp, maxLines = 1,
                    modifier = Modifier.clip(RoundedCornerShape(50)).background(Accent).padding(horizontal = 16.dp, vertical = 8.dp))
            }

            AnimatedVisibility(
                sel.isNotEmpty(), Modifier.align(Alignment.BottomCenter),
                enter = slideInVertically(spring(Spring.DampingRatioMediumBouncy, Spring.StiffnessLow)) { it } + fadeIn(),
                exit = slideOutVertically { it } + fadeOut()
            ) {
                Row(
                    Modifier.fillMaxWidth().padding(16.dp).clip(RoundedCornerShape(24.dp)).background(P.sheet)
                        .border(1.dp, P.border, RoundedCornerShape(24.dp)).padding(12.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(Modifier.weight(1f).padding(start = 6.dp)) {
                        AnimatedContent(
                            sel.size,
                            transitionSpec = { (slideInVertically { -it } + fadeIn()) togetherWith (slideOutVertically { it } + fadeOut()) },
                            label = "cnt"
                        ) { n -> Text("$n محدد", fontWeight = FontWeight.Bold, color = P.text) }
                        Text(fmt(sel.values.sumOf { it.size }), color = P.sub, fontSize = 12.sp)
                    }
                    TextButton(onClick = { sel.clear() }) { Text("إلغاء") }
                    Box(Modifier.width(128.dp)) {
                        BigButton(actionLabel, "➤", true) {
                            val list = sel.values.toList()
                            list.forEach { sent.add(it.key) }
                            sel.clear()
                            onAction(list)
                        }
                    }
                }
            }
        }
    }
}

// ======================= التبويبات =======================
@Composable
fun LibTabs(tab: Int, onTab: (Int) -> Unit) {
    val labels = listOf("📦" to "تطبيقات", "🖼️" to "صور", "🎬" to "فيديو", "🎵" to "صوت", "📁" to "ملفات")
    BoxWithConstraints(
        Modifier.padding(horizontal = 16.dp).fillMaxWidth().height(58.dp).clip(RoundedCornerShape(20.dp)).background(P.card)
    ) {
        val w = maxWidth / labels.size
        val x by animateDpAsState(w * tab, spring(Spring.DampingRatioLowBouncy, Spring.StiffnessMedium), label = "tabx")
        Box(Modifier.offset(x = x).width(w).fillMaxHeight().padding(4.dp).clip(RoundedCornerShape(16.dp)).background(Accent))
        Row(Modifier.fillMaxSize()) {
            labels.forEachIndexed { i, (icon, name) ->
                val c by animateColorAsState(if (i == tab) Color.White else P.sub, label = "tabc")
                val s by animateFloatAsState(if (i == tab) 1.12f else 1f, spring(Spring.DampingRatioMediumBouncy), label = "tabs")
                Column(
                    Modifier.weight(1f).fillMaxHeight().clickable { onTab(i) },
                    verticalArrangement = Arrangement.Center, horizontalAlignment = Alignment.CenterHorizontally
                ) {
                    Text(icon, fontSize = 18.sp, modifier = Modifier.graphicsLayer { scaleX = s; scaleY = s })
                    Text(name, color = c, fontSize = 11.sp, maxLines = 1)
                }
            }
        }
    }
}

// ======================= محتوى التبويب =======================
@Composable
fun LibGrid(
    kind: Int, granted: Boolean, sel: Map<String, Item>, sent: List<String>,
    onTap: (Item) -> Unit, onHold: (Item) -> Unit, onLoaded: (List<Item>) -> Unit, onAsk: () -> Unit, onSaf: () -> Unit
) {
    when {
        kind == 4 -> Column(Modifier.fillMaxSize().padding(28.dp), Arrangement.Center, Alignment.CenterHorizontally) {
            Text("📁", fontSize = 56.sp)
            Spacer(Modifier.height(8.dp))
            Text("المستندات والملفات الأخرى", fontSize = 18.sp, fontWeight = FontWeight.Bold, color = P.text)
            Text("يمنع أندرويد التطبيقات من عرض المستندات مباشرة. اختر من مدير الملفات وستُضاف إلى التحديد هنا.",
                color = P.sub, fontSize = 13.sp, textAlign = TextAlign.Center, modifier = Modifier.padding(vertical = 12.dp))
            BigButton("تصفح الملفات", "📂", true, onSaf)
        }
        kind in 1..3 && !granted -> Column(Modifier.fillMaxSize().padding(28.dp), Arrangement.Center, Alignment.CenterHorizontally) {
            Text("🔒", fontSize = 56.sp)
            Text("نحتاج إذن الوصول لعرض الوسائط", fontSize = 18.sp, fontWeight = FontWeight.Bold, color = P.text,
                modifier = Modifier.padding(vertical = 12.dp))
            BigButton("السماح بالوصول", "✅", true, onAsk)
        }
        else -> LibContent(kind, sel, sent, onTap, onHold, onLoaded)
    }
}

@Composable
fun LibContent(
    kind: Int, sel: Map<String, Item>, sent: List<String>,
    onTap: (Item) -> Unit, onHold: (Item) -> Unit, onLoaded: (List<Item>) -> Unit
) {
    val ctx = LocalContext.current
    val data by produceState<List<Item>?>(null, kind) { value = withContext(Dispatchers.IO) { Lib.load(ctx, kind) } }
    LaunchedEffect(data) { data?.let(onLoaded) }
    val list = data
    val pad = PaddingValues(start = 16.dp, top = 12.dp, end = 16.dp, bottom = 110.dp)
    when {
        list == null -> Skeleton()
        list.isEmpty() -> Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) { Text("لا توجد عناصر", color = P.sub) }
        kind == 3 -> LazyColumn(contentPadding = pad, verticalArrangement = Arrangement.spacedBy(8.dp)) {
            itemsIndexed(list, key = { _, i -> i.key }) { idx, i ->
                AudioRow(i, sel.containsKey(i.key), i.key in sent, Modifier.pop((idx % 12) * 30), { onTap(i) }, { onHold(i) })
            }
        }
        else -> LazyVerticalGrid(
            GridCells.Adaptive(104.dp), contentPadding = pad,
            horizontalArrangement = Arrangement.spacedBy(10.dp), verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            itemsIndexed(list, key = { _, i -> i.key }) { idx, i ->
                Tile(i, sel.containsKey(i.key), i.key in sent, Modifier.pop((idx % 15) * 30), { onTap(i) }, { onHold(i) })
            }
        }
    }
}

@Composable
fun Skeleton() {
    val a by rememberInfiniteTransition(label = "sk").animateFloat(0.25f, 0.6f, infiniteRepeatable(tween(800), RepeatMode.Reverse), label = "ska")
    LazyVerticalGrid(
        GridCells.Adaptive(104.dp), contentPadding = PaddingValues(16.dp),
        horizontalArrangement = Arrangement.spacedBy(10.dp), verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        items(15) { Box(Modifier.aspectRatio(1f).clip(RoundedCornerShape(18.dp)).background(P.text.copy(alpha = a * 0.15f))) }
    }
}

@Composable
fun Thumb(item: Item, modifier: Modifier) {
    val ctx = LocalContext.current
    val bmp by produceState<ImageBitmap?>(Thumbs.cache.get(item.key), item.key) {
        if (value == null) value = withContext(Dispatchers.IO) { Thumbs.load(ctx, item) }
    }
    Crossfade(bmp, animationSpec = tween(250), label = "thumb") { b ->
        if (b != null) Image(b, null, modifier, contentScale = ContentScale.Crop) else Box(modifier.background(P.track))
    }
}

// ======================= بطاقة صورة / فيديو / تطبيق =======================
@OptIn(ExperimentalFoundationApi::class)
@Composable
fun Tile(item: Item, selected: Boolean, wasSent: Boolean, modifier: Modifier, onTap: () -> Unit, onHold: () -> Unit) {
    val sc by animateFloatAsState(if (selected) 0.86f else 1f, spring(Spring.DampingRatioMediumBouncy, Spring.StiffnessMedium), label = "tsc")
    val ring by animateFloatAsState(if (selected) 1f else 0f, tween(220), label = "ring")
    val shape = RoundedCornerShape(18.dp)
    Column(modifier.graphicsLayer { scaleX = sc; scaleY = sc }.combinedClickable(onClick = onTap, onLongClick = onHold)) {
        Box(Modifier.fillMaxWidth().aspectRatio(1f).clip(shape).background(P.card), contentAlignment = Alignment.Center) {
            if (item.kind == 0) Thumb(item, Modifier.size(56.dp).clip(RoundedCornerShape(14.dp)))
            else Thumb(item, Modifier.fillMaxSize())
            if (item.kind == 2) Text("▶", color = Color.White, fontSize = 16.sp,
                modifier = Modifier.clip(CircleShape).background(Color(0x66000000)).padding(horizontal = 11.dp, vertical = 8.dp))
            Box(Modifier.matchParentSize().alpha(ring).background(Color(0x336366F1)).border(3.dp, P.acc, shape))
            AnimatedVisibility(
                selected, Modifier.align(Alignment.TopEnd).padding(6.dp),
                enter = scaleIn(spring(Spring.DampingRatioMediumBouncy)) + fadeIn(), exit = scaleOut() + fadeOut()
            ) {
                Box(Modifier.size(24.dp).clip(CircleShape).background(Accent), contentAlignment = Alignment.Center) {
                    Text("✓", color = Color.White, fontSize = 14.sp, fontWeight = FontWeight.Bold)
                }
            }
            if (wasSent && !selected) Text("⬆️", fontSize = 12.sp, modifier = Modifier.align(Alignment.BottomStart).padding(6.dp))
        }
        if (item.kind == 0) {
            Text(item.title, color = P.text, fontSize = 12.sp, maxLines = 1, textAlign = TextAlign.Center,
                modifier = Modifier.fillMaxWidth().padding(top = 4.dp))
            Text(fmt(item.size), color = P.sub, fontSize = 10.sp, textAlign = TextAlign.Center, modifier = Modifier.fillMaxWidth())
        }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
fun AudioRow(item: Item, selected: Boolean, wasSent: Boolean, modifier: Modifier, onTap: () -> Unit, onHold: () -> Unit) {
    val bg by animateColorAsState(if (selected) P.sel else P.card, label = "arow")
    val sc by animateFloatAsState(if (selected) 0.97f else 1f, spring(Spring.DampingRatioMediumBouncy), label = "arsc")
    Row(
        modifier.fillMaxWidth().graphicsLayer { scaleX = sc; scaleY = sc }.clip(RoundedCornerShape(16.dp)).background(bg)
            .combinedClickable(onClick = onTap, onLongClick = onHold).padding(14.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text("🎵", fontSize = 22.sp)
        Spacer(Modifier.width(12.dp))
        Column(Modifier.weight(1f)) {
            Text(item.title, color = P.text, maxLines = 1)
            Text(fmt(item.size), color = P.sub, fontSize = 12.sp)
        }
        if (wasSent) Text("⬆️", fontSize = 12.sp)
        AnimatedVisibility(selected) { Text("  ✓", color = P.acc, fontWeight = FontWeight.Bold) }
    }
}
