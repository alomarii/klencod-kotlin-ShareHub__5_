package com.sharehub

import android.Manifest
import android.content.pm.ApplicationInfo
import android.os.Build
import android.content.ClipData
import android.content.ClipboardManager
import androidx.compose.ui.graphics.StrokeJoin
import kotlin.math.sin
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import android.app.Activity
import android.content.ComponentName
import android.nfc.NfcAdapter
import android.nfc.cardemulation.CardEmulation
import android.nfc.tech.IsoDep
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.composed
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.runtime.saveable.rememberSaveable
import android.content.Context
import android.net.Uri
import androidx.compose.foundation.Canvas
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.unit.Dp
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import android.graphics.Bitmap
import com.google.zxing.BarcodeFormat
import com.google.zxing.qrcode.QRCodeWriter
import com.journeyapps.barcodescanner.ScanContract
import com.journeyapps.barcodescanner.ScanOptions
import android.content.Intent
import androidx.compose.ui.platform.LocalView
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.*
import androidx.compose.animation.core.*
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.scale
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.graphics.asImageBitmap
import androidx.core.graphics.drawable.toBitmap

val Accent = Brush.horizontalGradient(listOf(Color(0xFF6366F1), Color(0xFF22D3EE)))

class MainActivity : ComponentActivity() {
    @Suppress("DEPRECATION")
    private fun handleShare(i: Intent?) {
        i ?: return
        when (i.action) {
            Intent.ACTION_SEND -> {
                val u = if (Build.VERSION.SDK_INT >= 33) i.getParcelableExtra(Intent.EXTRA_STREAM, Uri::class.java)
                        else i.getParcelableExtra<Uri>(Intent.EXTRA_STREAM)
                if (u != null) Hub.sharedItems.add(Lib.fromUri(this, u))
                else i.getStringExtra(Intent.EXTRA_TEXT)?.let { Hub.sharedTexts.add(it) }
            }
            Intent.ACTION_SEND_MULTIPLE -> {
                val l = if (Build.VERSION.SDK_INT >= 33) i.getParcelableArrayListExtra(Intent.EXTRA_STREAM, Uri::class.java)
                        else i.getParcelableArrayListExtra<Uri>(Intent.EXTRA_STREAM)
                l?.forEach { Hub.sharedItems.add(Lib.fromUri(this, it)) }
            }
        }
        setIntent(Intent())
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        handleShare(intent)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        Hub.init(this); P.load(this); handleShare(intent)
        P.sys = (resources.configuration.uiMode and android.content.res.Configuration.UI_MODE_NIGHT_MASK) == android.content.res.Configuration.UI_MODE_NIGHT_YES
        setContent {
            MaterialTheme(colorScheme = if (P.dark) darkColorScheme() else lightColorScheme()) {
                CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Rtl) {
                    Box(Modifier.fillMaxSize().background(P.bg).systemBarsPadding()) {
                        val v = LocalView.current
                        SideEffect {
                            androidx.core.view.WindowCompat.getInsetsController(window, v).apply {
                                isAppearanceLightStatusBars = !P.dark; isAppearanceLightNavigationBars = !P.dark
                            }
                        }
                        Ambient()
                        CompositionLocalProvider(LocalContentColor provides P.text) { Root() }
                    }
                }
            }
        }
    }
}

@Composable
fun App() {
    var screen by remember { mutableStateOf("home") }
    var libMode by remember { mutableStateOf<String?>(null) }
    val inGroup = Hub.hosting || Hub.scanning
    val ctx = LocalContext.current

    val perms = remember {
        buildList {
            add(Manifest.permission.ACCESS_FINE_LOCATION)
            if (Build.VERSION.SDK_INT >= 31) {
                add(Manifest.permission.BLUETOOTH_ADVERTISE); add(Manifest.permission.BLUETOOTH_CONNECT); add(Manifest.permission.BLUETOOTH_SCAN)
            }
            if (Build.VERSION.SDK_INT >= 33) { add(Manifest.permission.NEARBY_WIFI_DEVICES); add(Manifest.permission.POST_NOTIFICATIONS) }
        }.toTypedArray()
    }
    var pending by remember { mutableStateOf<(() -> Unit)?>(null) }
    val permLauncher = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { pending?.invoke() }
    fun withPerms(block: () -> Unit) { pending = block; permLauncher.launch(perms) }
    LaunchedEffect(Hub.sharedItems.size, Hub.sharedTexts.size) { if (Hub.consumeShared()) withPerms { Hub.startQuickSend() } }
    val scanner = rememberLauncherForActivityResult(ScanContract()) { r ->
        val p = r.contents?.split("|", limit = 3)
        if (p != null && p.size == 3 && p[0] == "sharehub") withPerms { Hub.startScan(p[1], p[2]) }
    }

    AnimatedContent(
        targetState = when { libMode != null -> "lib"; inGroup -> "group"; else -> screen },
        transitionSpec = { (fadeIn(tween(380)) + scaleIn(tween(380), 0.96f) + slideInVertically(tween(380)) { it / 14 }) togetherWith (fadeOut(tween(200)) + scaleOut(tween(200), 0.98f)) },
        label = "screen"
    ) { s ->
        when (s) {
            "home" -> Home(
                onCreate = { screen = "create" },
                onJoin = { withPerms { Hub.startScan() } },
                onSend = { libMode = "quick" },
                onReceive = { withPerms { Hub.startQuickReceive() } },
                onHistory = { screen = "history" },
                onScan = { scanner.launch(ScanOptions().setPrompt("امسح رمز المجموعة").setBeepEnabled(false).setOrientationLocked(false)) }
            )
            "create" -> CreateGroup(
                onBack = { screen = "home" },
                onCreate = { n, p -> withPerms { Hub.createGroup(n, p) } }
            )
            "history" -> History(onBack = { screen = "home" })
            "lib" -> Library(
                sendNow = libMode == "group",
                actionLabel = if (libMode == "group") "إرسال" else "متابعة",
                onBack = { libMode = null },
                onAction = { items ->
                    if (libMode == "group") { Hub.sendItems(items); libMode = null }
                    else { Hub.pending.addAll(items); libMode = null; withPerms { Hub.startQuickSend() } }
                }
            )
            else -> GroupScreen(onBrowse = { libMode = "group" })
        }
    }
}

// ---------------- Home ----------------
@Composable
fun Home(onSend: () -> Unit, onReceive: () -> Unit, onCreate: () -> Unit, onJoin: () -> Unit, onHistory: () -> Unit, onScan: () -> Unit) {
    Column(Modifier.fillMaxSize().padding(24.dp), horizontalAlignment = Alignment.CenterHorizontally) {
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
            DeviceChip()
            Row(verticalAlignment = Alignment.CenterVertically) { ThemeToggle(); TextButton(onClick = onHistory) { Text("🕘 السجل") } }
        }
        Spacer(Modifier.height(16.dp))
        Text("ShareHub", fontSize = 34.sp, fontWeight = FontWeight.Bold, color = P.text)
        Text("شارك الملفات والتطبيقات بسرعة البرق", color = P.sub)
        Spacer(Modifier.weight(1f))
        Radar(active = true, size = 200)
        Spacer(Modifier.weight(1f))
        Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            Box(Modifier.weight(1f)) { BigButton("إرسال", "📤", filled = true, onClick = onSend) }
            Box(Modifier.weight(1f)) { BigButton("استلام", "📥", filled = true, onClick = onReceive) }
        }
        Text("قرّب الهاتفين من بعض للاتصال تلقائياً", color = P.sub, fontSize = 12.sp, modifier = Modifier.padding(vertical = 10.dp))
        BigButton("إنشاء مجموعة", "📡", filled = false, onClick = onCreate)
        Spacer(Modifier.height(14.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            Box(Modifier.weight(1f)) { BigButton("انضمام", "🔍", filled = false, onClick = onJoin) }
            Box(Modifier.weight(1f)) { BigButton("مسح QR", "📷", filled = false, onClick = onScan) }
        }
        Spacer(Modifier.height(16.dp))
        DevFooter()
        Spacer(Modifier.height(8.dp))
    }
}

@Composable
fun BigButton(text: String, icon: String, filled: Boolean, onClick: () -> Unit) {
    val src = remember { MutableInteractionSource() }
    val pressed by src.collectIsPressedAsState()
    val sc by animateFloatAsState(if (pressed) 0.96f else 1f, spring(Spring.DampingRatioMediumBouncy), label = "p")
    Box(
        Modifier.fillMaxWidth().height(60.dp).scale(sc).clip(RoundedCornerShape(20.dp))
            .then(if (filled) Modifier.background(Accent) else Modifier.background(P.card).border(1.dp, P.border, RoundedCornerShape(20.dp)))
            .clickable(src, null, onClick = onClick),
        contentAlignment = Alignment.Center
    ) { Text("$icon  $text", color = if (filled) Color.White else P.text, fontSize = 16.sp, maxLines = 1, fontWeight = FontWeight.SemiBold) }
}

// ---------------- Radar animation ----------------
@Composable
fun Radar(active: Boolean, size: Int) {
    val t = rememberInfiniteTransition(label = "radar")
    Box(Modifier.size(size.dp), contentAlignment = Alignment.Center) {
        if (active) repeat(3) { i ->
            val p by t.animateFloat(0f, 1f, infiniteRepeatable(tween(2400, easing = LinearEasing), RepeatMode.Restart, StartOffset(i * 800)), label = "r$i")
            Box(Modifier.fillMaxSize().scale(0.3f + p * 0.7f).alpha(1f - p).border(2.dp, P.acc, CircleShape))
        }
        val pulse by t.animateFloat(0.92f, 1.08f, infiniteRepeatable(tween(1200), RepeatMode.Reverse), label = "pulse")
        Box(Modifier.scale(pulse)) { Logo((size / 3).dp) }
    }
}

// ---------------- Create group ----------------
@Composable
fun CreateGroup(onBack: () -> Unit, onCreate: (String, String) -> Unit) {
    var name by remember { mutableStateOf("") }
    var pass by remember { mutableStateOf("") }
    Column(Modifier.fillMaxSize().padding(24.dp)) {
        TextButton(onClick = onBack) { Text("→ رجوع") }
        Spacer(Modifier.height(24.dp))
        Text("اسم المجموعة", fontSize = 26.sp, fontWeight = FontWeight.Bold, color = P.text)
        Spacer(Modifier.height(16.dp))
        OutlinedTextField(name, { name = it }, Modifier.fillMaxWidth(), singleLine = true, shape = RoundedCornerShape(16.dp), placeholder = { Text("مثال: رحلة الجمعة") })
        Spacer(Modifier.height(12.dp))
        OutlinedTextField(pass, { pass = it.take(8) }, Modifier.fillMaxWidth(), singleLine = true, shape = RoundedCornerShape(16.dp), label = { Text("🔒 كلمة سر (اختياري)") })
        Spacer(Modifier.weight(1f))
        BigButton("ابدأ", "🚀", true) { if (name.isNotBlank()) onCreate(name.trim(), pass.trim()) }
    }
}

// ---------------- Group screen ----------------
@Composable
fun GroupScreen(onBrowse: () -> Unit) {
    var sheet by remember { mutableStateOf(false) }
    var askPin by remember { mutableStateOf<Group?>(null) }
    var typed by remember { mutableStateOf("") }
    var showQr by remember { mutableStateOf(false) }
    var textDlg by remember { mutableStateOf(false) }
    NfcTap(send = false, enabled = Hub.quick && Hub.scanning && Hub.members.isEmpty())
    NfcTap(send = true, enabled = Hub.quick && Hub.hosting && Hub.members.isEmpty())
    val haptic = LocalHapticFeedback.current
    var banner by remember { mutableStateOf(false) }
    LaunchedEffect(Hub.members.size) {
        if (Hub.members.isNotEmpty()) { haptic.performHapticFeedback(HapticFeedbackType.LongPress); banner = true; delay(2200); banner = false }
    }
    val doneCount = Hub.transfers.values.count { it.finished }
    LaunchedEffect(doneCount) { if (doneCount > 0) haptic.performHapticFeedback(HapticFeedbackType.LongPress) }
    LaunchedEffect(Hub.notice) { if (Hub.notice != null) { delay(3500); Hub.notice = null } }
    val view = LocalView.current
    SideEffect { view.keepScreenOn = Hub.transfers.values.any { !it.finished } }
    val pick = rememberLauncherForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { l -> l.forEach { Hub.sendUri(it) } }
    val pickMedia = rememberLauncherForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { l -> l.forEach { Hub.sendUri(it) } }

    Column(Modifier.fillMaxSize().padding(20.dp)) {
        AnimatedVisibility(Hub.notice != null, enter = fadeIn() + expandVertically(), exit = fadeOut() + shrinkVertically()) {
            Text(Hub.notice ?: "", color = Color.White, fontSize = 13.sp, textAlign = TextAlign.Center,
                modifier = Modifier.fillMaxWidth().padding(bottom = 8.dp).clip(RoundedCornerShape(14.dp)).background(Accent).padding(10.dp))
        }
        AnimatedVisibility(banner, enter = fadeIn() + expandVertically(), exit = fadeOut() + shrinkVertically()) {
            Text("✅ تم الاتصال بنجاح", color = P.green, fontWeight = FontWeight.SemiBold, textAlign = TextAlign.Center,
                modifier = Modifier.fillMaxWidth().padding(bottom = 8.dp))
        }
        Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(20.dp)).background(P.card).padding(start = 18.dp, end = 6.dp, top = 8.dp, bottom = 8.dp), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text(if (Hub.quick) "اتصال سريع" else Hub.groupName.ifEmpty { "بحث عن مجموعات" }, fontSize = 24.sp, fontWeight = FontWeight.Bold, color = P.text)
                Text(if (Hub.members.isEmpty()) "في انتظار الأجهزة…" else if (Hub.quick) "متصل مع ${Hub.members.values.first()} • الإرسال والاستلام من الجهازين" else "${Hub.members.size} متصل • ${if (Hub.selected.isEmpty()) "الإرسال للجميع" else "الإرسال إلى ${Hub.selected.size} محدد"}", color = P.acc)
            }
            if (Hub.hosting && !Hub.quick) TextButton(onClick = { showQr = true }) { Text("QR 📷") }
            TextButton(onClick = { Hub.leave() }) { Text("خروج", color = P.red) }
        }

        if (Hub.scanning && Hub.members.isEmpty()) {
            Spacer(Modifier.height(12.dp))
            Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) { Radar(true, 160) }
            Text(if (Hub.quick) "قرّب هاتفك من هاتف المرسل، أو اختر من القائمة" else "المجموعات القريبة", color = P.sub, modifier = Modifier.padding(vertical = 8.dp))
            Hub.error?.let { Text(it, color = P.red, modifier = Modifier.padding(bottom = 8.dp)) }
            LazyColumn(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                items(Hub.groups, key = { it.id }) { g ->
                    Row(
                        Modifier.fillMaxWidth().animateItem().pop().cardClick(18.dp, P.card) { if (g.locked) { typed = ""; askPin = g } else Hub.join(g, "") }.padding(18.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) { Text(if (g.name.startsWith("Q:")) "📲  ${g.device}" else "${if (g.locked) "🔒" else "👥"}  ${g.name}", color = P.text, fontSize = 18.sp, modifier = Modifier.weight(1f)); Text("انضم ←", color = P.acc) }
                }
            }
        } else {
            Spacer(Modifier.height(12.dp))
            AnimatedVisibility(Hub.transfers.values.any { !it.finished }) {
                Column {
                    SpeedGauge(Hub.transfers.values.filter { !it.finished }.sumOf { it.speed }, Hub.peakSpeed)
                    Spacer(Modifier.height(10.dp))
                }
            }
            if (Hub.members.isEmpty()) Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) { Radar(true, 160) }
            if (Hub.members.isEmpty() && Hub.quick) Text(
                "📲 قرّب هاتفك من هاتف الاستلام للاتصال تلقائياً", color = P.acc, textAlign = TextAlign.Center,
                modifier = Modifier.fillMaxWidth().padding(vertical = 8.dp)
            )
            LazyColumn(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                if (Hub.members.isNotEmpty()) item { SectionTitle("الأجهزة المتصلة") }
                items(Hub.members.entries.toList(), key = { it.key }) { (id, n) ->
                    val sel = id in Hub.selected
                    val bg by animateColorAsState(if (sel) P.sel else P.card, label = "sel")
                    Row(
                        Modifier.fillMaxWidth().animateItem().pop().cardClick(16.dp, bg) { if (sel) Hub.selected.remove(id) else Hub.selected.add(id) }.padding(14.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text("📱  $n", color = P.text, modifier = Modifier.weight(1f))
                        Text(if (sel) "✓ محدد" else "● متصل", color = if (sel) P.acc else P.green, fontSize = 12.sp)
                    }
                }
                if (Hub.transfers.isNotEmpty()) item { SectionTitle("عمليات النقل" + if (Hub.queued > 0) "  •  ${Hub.queued} في الانتظار" else "") }
                items(Hub.transfers.entries.toList().reversed(), key = { it.key }) { (id, t) -> TransferCard(id, t, Modifier.animateItem().pop()) }
                if (Hub.texts.isNotEmpty()) item { SectionTitle("الرسائل") }
                items(Hub.texts.toList()) { m -> TextCard(m, Modifier.pop()) }
            }
            if (Hub.members.isNotEmpty()) {
                Column(Modifier.padding(top = 12.dp)) {
                    BigButton("تصفح وإرسال", "📤", true) { onBrowse() }
                    Spacer(Modifier.height(10.dp))
                    Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        Box(Modifier.weight(1f)) { BigButton("نص / رابط", "📝", false) { textDlg = true } }
                        Box(Modifier.weight(1f)) { BigButton("اختبار السرعة", "⚡", false) { Hub.speedTest() } }
                    }
                }
            }
        }
    }
    if (sheet) AppPicker { sheet = false }
    if (showQr) QrDialog { showQr = false }
    if (textDlg) TextSendDialog { textDlg = false }
    askPin?.let { g ->
        AlertDialog(
            onDismissRequest = { askPin = null },
            title = { Text("كلمة سر ${g.name}") },
            text = { OutlinedTextField(typed, { typed = it }, singleLine = true) },
            confirmButton = { TextButton(onClick = { Hub.join(g, typed.trim()); askPin = null }) { Text("انضم") } },
            dismissButton = { TextButton(onClick = { askPin = null }) { Text("إلغاء") } }
        )
    }
}

@Composable
fun TransferCard(id: Long, t: Transfer, modifier: Modifier) {
    val ctx = LocalContext.current
    val target = if (t.total > 0) t.done.toFloat() / t.total else 0f
    val p by animateFloatAsState(target, tween(300), label = "prog")
    val sh by rememberInfiniteTransition(label = "sh").animateFloat(-0.3f, 1.3f, infiniteRepeatable(tween(1300, easing = LinearEasing)), label = "shv")
    Column(
        modifier.fillMaxWidth().cardClick(16.dp, P.card, enabled = t.uri != null) {
                runCatching {
                    ctx.startActivity(
                        Intent(Intent.ACTION_VIEW).setDataAndType(t.uri, ctx.contentResolver.getType(t.uri!!))
                            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
                    )
                }
            }.padding(14.dp)
    ) {
        Row {
            Text(if (t.incoming) "⬇️" else "⬆️"); Spacer(Modifier.width(8.dp))
            Text(t.name, color = P.text, maxLines = 1, modifier = Modifier.weight(1f))
            Text(if (t.failed) "⚠️" else if (t.finished) "✅" else "${(p * 100).toInt()}%", color = P.acc)
            if (t.failed && !t.incoming) Text("  ↻", color = P.acc, fontWeight = FontWeight.Bold, modifier = Modifier.clickable { Hub.retry(id) })
            if (!t.finished) Text("  ✕", color = P.red, modifier = Modifier.clickable { Hub.cancel(id) })
        }
        if (!t.finished && t.speed > 0) Text("${fmt(t.done)} / ${fmt(t.total)}  •  ${fmt(t.speed)}/ث  •  ${eta((t.total - t.done) / t.speed)}", color = P.sub, fontSize = 12.sp)
        Spacer(Modifier.height(8.dp))
        Box(Modifier.fillMaxWidth().height(6.dp).clip(CircleShape).background(P.track)) {
            Box(
                Modifier.fillMaxWidth(p).fillMaxHeight().clip(CircleShape).background(Accent).drawWithContent {
                    drawContent()
                    if (!t.finished && !t.failed) {
                        val w = size.width; val x = sh * w
                        drawRect(Brush.horizontalGradient(listOf(Color.Transparent, Color.White.copy(0.5f), Color.Transparent), startX = x - w * 0.3f, endX = x + w * 0.3f))
                    }
                }
            )
        }
    }
}

fun fmt(b: Long): String = when {
    b >= 1L shl 30 -> "%.2f GB".format(b / 1073741824.0)
    b >= 1L shl 20 -> "%.1f MB".format(b / 1048576.0)
    else -> "${b / 1024} KB"
}

// ---------------- App picker ----------------
data class AppItem(val label: String, val paths: List<String>, val pkg: String, val size: Long)

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun AppPicker(onDismiss: () -> Unit) {
    val pm = LocalContext.current.packageManager
    val apps = remember {
        pm.getInstalledApplications(0).filter { it.flags and ApplicationInfo.FLAG_SYSTEM == 0 }
            .map { AppItem(pm.getApplicationLabel(it).toString(), (listOf(it.sourceDir) + (it.splitSourceDirs ?: emptyArray())), it.packageName,
                (listOf(it.sourceDir) + (it.splitSourceDirs ?: emptyArray())).sumOf { p -> java.io.File(p).length() }) }
            .sortedBy { it.label.lowercase() }
    }
    var q by remember { mutableStateOf("") }
    ModalBottomSheet(onDismissRequest = onDismiss, containerColor = P.sheet) {
        Column(Modifier.padding(horizontal = 16.dp)) {
            OutlinedTextField(q, { q = it }, Modifier.fillMaxWidth(), singleLine = true, shape = RoundedCornerShape(16.dp), placeholder = { Text("🔍 ابحث عن تطبيق") })
            LazyColumn(Modifier.heightIn(max = 460.dp).padding(vertical = 12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                items(apps.filter { it.label.contains(q, true) }, key = { it.pkg }) { a ->
                    val icon = remember(a.pkg) { runCatching { pm.getApplicationIcon(a.pkg).toBitmap(96, 96).asImageBitmap() }.getOrNull() }
                    Row(
                        Modifier.fillMaxWidth().animateItem().pop().cardClick(14.dp, P.card) { Hub.sendApp(a.label, a.paths); onDismiss() }.padding(12.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        if (icon != null) Image(icon, null, Modifier.size(42.dp).clip(RoundedCornerShape(10.dp)))
                        Spacer(Modifier.width(12.dp))
                        Column(Modifier.weight(1f)) { Text(a.label, color = P.text, maxLines = 1); Text(fmt(a.size), color = P.sub, fontSize = 12.sp) }
                        Text("إرسال", color = P.acc)
                    }
                }
            }
        }
    }
}

// ---------------- QR ----------------
@Composable
fun QrDialog(onDismiss: () -> Unit) {
    val img = remember { makeQr(Hub.qrPayload()) }
    AlertDialog(
        onDismissRequest = onDismiss,
        confirmButton = { TextButton(onClick = onDismiss) { Text("إغلاق") } },
        title = { Text("امسح للانضمام") },
        text = { Image(img, null, Modifier.fillMaxWidth().aspectRatio(1f).clip(RoundedCornerShape(12.dp))) }
    )
}

fun makeQr(s: String): androidx.compose.ui.graphics.ImageBitmap {
    val n = 512
    val m = QRCodeWriter().encode(s, BarcodeFormat.QR_CODE, n, n)
    val px = IntArray(n * n) { if (m[it % n, it / n]) 0xFF000000.toInt() else 0xFFFFFFFF.toInt() }
    return Bitmap.createBitmap(px, n, n, Bitmap.Config.ARGB_8888).asImageBitmap()
}

// ---------------- Logo + Splash ----------------
@Composable
fun Logo(size: Dp) {
    val t = rememberInfiniteTransition(label = "logo")
    val ph by t.animateFloat(0f, 1f, infiniteRepeatable(tween(1800, easing = LinearEasing)), label = "ph")
    Canvas(Modifier.size(size)) {
        val s = this.size.minDimension
        val u = s / 72f
        fun p(x: Float, y: Float) = Offset((x - 18f) * u, (y - 18f) * u)
        drawRoundRect(Accent, cornerRadius = CornerRadius(s * 0.26f))
        val st = Stroke(width = 3.2f * u, cap = StrokeCap.Round, join = StrokeJoin.Round)
        // الهاتفان
        drawRoundRect(color = Color.White, topLeft = p(24f, 40f), size = Size(18f * u, 30f * u), cornerRadius = CornerRadius(4f * u), style = st)
        drawRoundRect(color = Color.White, topLeft = p(66f, 40f), size = Size(18f * u, 30f * u), cornerRadius = CornerRadius(4f * u), style = st)
        drawLine(Color.White, p(30f, 65f), p(36f, 65f), strokeWidth = 2.2f * u, cap = StrokeCap.Round)
        drawLine(Color.White, p(72f, 65f), p(78f, 65f), strokeWidth = 2.2f * u, cap = StrokeCap.Round)
        // مساران خافتان
        drawLine(Color.White.copy(alpha = 0.25f), p(46f, 50f), p(62f, 50f), strokeWidth = 1.6f * u, cap = StrokeCap.Round)
        drawLine(Color.White.copy(alpha = 0.25f), p(46f, 60f), p(62f, 60f), strokeWidth = 1.6f * u, cap = StrokeCap.Round)
        // نقطتان تتبادلان البيانات
        val a = ph
        val b = (ph + 0.5f) % 1f
        drawCircle(Color.White.copy(alpha = sin(Math.PI * a).toFloat().coerceIn(0.1f, 1f)), 2.8f * u, p(46f + 16f * a, 50f))
        drawCircle(Color.White.copy(alpha = sin(Math.PI * b).toFloat().coerceIn(0.1f, 1f)), 2.8f * u, p(62f - 16f * b, 60f))
    }
}

@Composable
fun Splash() {
    val sc = remember { Animatable(0.3f) }
    val al = remember { Animatable(0f) }
    LaunchedEffect(Unit) {
        launch { sc.animateTo(1f, spring(Spring.DampingRatioMediumBouncy, Spring.StiffnessLow)) }
        al.animateTo(1f, tween(900))
    }
    Column(Modifier.fillMaxSize(), Arrangement.Center, Alignment.CenterHorizontally) {
        Box(Modifier.scale(sc.value)) { Logo(130.dp) }
        Spacer(Modifier.height(20.dp))
        Text("ShareHub", fontSize = 34.sp, fontWeight = FontWeight.Bold, color = P.text, modifier = Modifier.alpha(al.value))
        Text("شارك بسرعة البرق", color = P.sub, modifier = Modifier.alpha(al.value))
        Spacer(Modifier.height(40.dp))
        Text("تطوير وبرمجة محمد العمري", color = P.acc, fontWeight = FontWeight.SemiBold, modifier = Modifier.alpha(al.value))
    }
}

@Composable
fun Root() {
    var splash by remember { mutableStateOf(true) }
    LaunchedEffect(Unit) { delay(1900); splash = false }
    Crossfade(splash, animationSpec = tween(500), label = "root") { if (it) Splash() else App() }
}

// ---------------- Device chip ----------------
@Composable
fun DeviceChip() {
    var open by remember { mutableStateOf(false) }
    val p = Device.profile
    Row(Modifier.clip(RoundedCornerShape(50)).background(P.card).clickable { open = true }.padding(horizontal = 12.dp, vertical = 8.dp)) {
        Text("${p.mark()}  ${p.name}", color = P.text, fontSize = 13.sp, maxLines = 1)
    }
    if (open) AlertDialog(
        onDismissRequest = { open = false },
        confirmButton = { TextButton(onClick = { open = false }) { Text("تم") } },
        title = { Text(p.name) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text(p.summary())
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Switch(Hub.keepInternet, { Hub.keepInternet = it })
                    Spacer(Modifier.width(8.dp))
                    Text("إبقاء الإنترنت أثناء النقل (أبطأ قليلاً، عند إنشاء المجموعة)", fontSize = 13.sp)
                }
                if (!p.gms) Text("⚠️ خدمات Google Play غير متوفرة، لن تعمل المشاركة على هذا الجهاز.", color = P.red)
                p.tip()?.let { Text(it, fontSize = 13.sp, color = P.sub) }
            }
        }
    )
}

// ---------------- History ----------------
fun openUri(ctx: Context, uri: Uri) {
    runCatching {
        ctx.startActivity(
            Intent(Intent.ACTION_VIEW).setDataAndType(uri, ctx.contentResolver.getType(uri))
                .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
        )
    }
}

@Composable
fun History(onBack: () -> Unit) {
    val ctx = LocalContext.current
    val df = remember { java.text.SimpleDateFormat("d MMM  HH:mm", java.util.Locale.getDefault()) }
    Column(Modifier.fillMaxSize().padding(20.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            TextButton(onClick = onBack) { Text("→ رجوع") }
            Spacer(Modifier.weight(1f))
            if (Hub.history.isNotEmpty()) TextButton(onClick = { Hub.clearHistory() }) { Text("مسح", color = P.red) }
        }
        Text("سجل النقل", fontSize = 26.sp, fontWeight = FontWeight.Bold, color = P.text)
        Spacer(Modifier.height(12.dp))
        if (Hub.history.isEmpty()) Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
            Text("لا توجد عمليات نقل بعد", color = P.sub)
        } else LazyColumn(verticalArrangement = Arrangement.spacedBy(10.dp)) {
            items(Hub.history) { r ->
                Row(
                    Modifier.fillMaxWidth().pop().cardClick(16.dp, P.card, enabled = r.uri.isNotEmpty()) { openUri(ctx, Uri.parse(r.uri)) }.padding(14.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(if (r.incoming) "⬇️" else "⬆️"); Spacer(Modifier.width(10.dp))
                    Column(Modifier.weight(1f)) {
                        Text(r.name, color = P.text, maxLines = 1)
                        Text("${fmt(r.size)}  •  ${df.format(java.util.Date(r.time))}", color = P.sub, fontSize = 12.sp)
                    }
                }
            }
        }
    }
}

// ---------------- Theme ----------------
object P {
    var mode by mutableIntStateOf(0)   // 0 تلقائي، 1 فاتح، 2 داكن
    var sys by mutableStateOf(true)
    val dark get() = mode == 2 || (mode == 0 && sys)
    val bg get() = if (dark) Brush.verticalGradient(listOf(Color(0xFF0F172A), Color(0xFF1E1B4B)))
                   else Brush.verticalGradient(listOf(Color(0xFFF8FAFC), Color(0xFFE0E7FF)))
    val card get() = if (dark) Color(0x1AFFFFFF) else Color.White
    val text get() = if (dark) Color.White else Color(0xFF0F172A)
    val sub get() = if (dark) Color(0xFF94A3B8) else Color(0xFF64748B)
    val acc get() = if (dark) Color(0xFF22D3EE) else Color(0xFF0891B2)
    val red get() = if (dark) Color(0xFFF87171) else Color(0xFFDC2626)
    val green get() = if (dark) Color(0xFF4ADE80) else Color(0xFF16A34A)
    val border get() = if (dark) Color(0x33FFFFFF) else Color(0x260F172A)
    val track get() = if (dark) Color(0x22FFFFFF) else Color(0x1A0F172A)
    val sel get() = if (dark) Color(0x666366F1) else Color(0x336366F1)
    val sheet get() = if (dark) Color(0xFF1E1B4B) else Color(0xFFF1F5F9)
    fun load(c: Context) { mode = c.getSharedPreferences("hub", Context.MODE_PRIVATE).getInt("theme", 0) }
    fun save(c: Context) { c.getSharedPreferences("hub", Context.MODE_PRIVATE).edit().putInt("theme", mode).apply() }
}

@Composable
fun ThemeToggle() {
    val ctx = LocalContext.current
    val rot by animateFloatAsState(P.mode * 120f, spring(Spring.DampingRatioMediumBouncy), label = "rot")
    Box(
        Modifier.size(40.dp).clip(CircleShape).background(P.card).clickable { P.mode = (P.mode + 1) % 3; P.save(ctx) },
        contentAlignment = Alignment.Center
    ) { Text(listOf("🌗", "☀️", "🌙")[P.mode], fontSize = 18.sp, modifier = Modifier.graphicsLayer { rotationZ = rot }) }
}

@Composable
fun SectionTitle(t: String) {
    Text(t, color = P.sub, fontSize = 13.sp, fontWeight = FontWeight.SemiBold, modifier = Modifier.padding(top = 8.dp, bottom = 2.dp))
}

// ---------------- Card animations ----------------
/** Entrance: spring slide-up + scale + fade (plays once per item). */
fun Modifier.pop(delayMs: Int = 0): Modifier = composed {
    var shown by rememberSaveable { mutableStateOf(false) }
    val a = remember { Animatable(if (shown) 1f else 0f) }
    LaunchedEffect(Unit) {
        if (!shown) { delay(delayMs.toLong()); a.animateTo(1f, spring(Spring.DampingRatioLowBouncy, Spring.StiffnessMediumLow)); shown = true }
    }
    graphicsLayer {
        val v = a.value
        alpha = v.coerceIn(0f, 1f); scaleX = 0.9f + 0.1f * v; scaleY = 0.9f + 0.1f * v; translationY = (1f - v) * 48f
    }
}

/** Card with rounded background and a springy press-scale. */
fun Modifier.cardClick(r: Dp, color: Color, enabled: Boolean = true, onClick: () -> Unit): Modifier = composed {
    val src = remember { MutableInteractionSource() }
    val pr by src.collectIsPressedAsState()
    val sc by animateFloatAsState(if (pr && enabled) 0.97f else 1f, spring(Spring.DampingRatioMediumBouncy), label = "press")
    this.graphicsLayer { scaleX = sc; scaleY = sc }.clip(RoundedCornerShape(r)).background(color)
        .clickable(src, null, enabled = enabled, onClick = onClick)
}

// ---------------- NFC tap ----------------
/** send = true: this phone answers the tap with a token; false: this phone reads the other phone's token. */
@Composable
fun NfcTap(send: Boolean, enabled: Boolean) {
    val act = LocalContext.current as? Activity ?: return
    DisposableEffect(enabled, send) {
        val nfc = NfcAdapter.getDefaultAdapter(act)
        if (enabled && nfc != null) {
            if (send) runCatching { CardEmulation.getInstance(nfc).setPreferredService(act, ComponentName(act, TapService::class.java)) }
            else nfc.enableReaderMode(act, { tag ->
                val iso = IsoDep.get(tag)
                if (iso != null) try {
                    iso.connect()
                    val r = iso.transceive(byteArrayOf(0x00, 0xA4.toByte(), 0x04, 0x00, Tap.AID.size.toByte()) + Tap.AID)
                    if (r.size > 2 && r[r.size - 2] == 0x90.toByte()) {
                        val token = String(r, 0, r.size - 2)
                        act.runOnUiThread { Hub.connectToken(token) }
                    }
                } catch (_: Exception) {
                } finally { runCatching { iso.close() } }
            }, NfcAdapter.FLAG_READER_NFC_A or NfcAdapter.FLAG_READER_NFC_B or NfcAdapter.FLAG_READER_SKIP_NDEF_CHECK, null)
        }
        onDispose {
            if (enabled && nfc != null) {
                if (send) runCatching { CardEmulation.getInstance(nfc).unsetPreferredService(act) }
                else runCatching { nfc.disableReaderMode(act) }
            }
        }
    }
}

// ---------------- Speed gauge + ambient background ----------------
fun eta(s: Long) = if (s >= 60) "${s / 60}د ${s % 60}ث" else "${s}ث"

@Composable
fun SpeedGauge(speed: Long, peak: Long) {
    val target = (speed / 1048576f / 60f).coerceIn(0f, 1f)   // العداد الكامل = 60 MB/ث
    val sweep by animateFloatAsState(target * 240f, spring(Spring.DampingRatioNoBouncy, Spring.StiffnessLow), label = "gauge")
    val shown by animateFloatAsState(speed / 1048576f, tween(400), label = "num")
    Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(20.dp)).background(P.card).padding(14.dp), verticalAlignment = Alignment.CenterVertically) {
        Box(Modifier.size(84.dp), contentAlignment = Alignment.Center) {
            Canvas(Modifier.fillMaxSize()) {
                val w = 10.dp.toPx(); val pad = w / 2
                val tl = Offset(pad, pad); val sz = Size(size.width - w, size.height - w)
                drawArc(color = P.track, startAngle = 150f, sweepAngle = 240f, useCenter = false, topLeft = tl, size = sz, style = Stroke(w, cap = StrokeCap.Round))
                drawArc(brush = Accent, startAngle = 150f, sweepAngle = sweep.coerceAtLeast(1f), useCenter = false, topLeft = tl, size = sz, style = Stroke(w, cap = StrokeCap.Round))
            }
            Text("%.1f".format(shown), fontSize = 20.sp, fontWeight = FontWeight.Bold, color = P.text)
        }
        Spacer(Modifier.width(14.dp))
        Column {
            Text("MB/ث", color = P.sub, fontSize = 12.sp)
            Text(if (peak >= 3_000_000) "⚡ Wi-Fi مباشر" else "📶 جارٍ الترقية إلى Wi-Fi…", color = P.acc, fontWeight = FontWeight.SemiBold)
            Text("الأعلى: ${fmt(peak)}/ث", color = P.sub, fontSize = 12.sp)
        }
    }
}

@Composable
fun Ambient() {
    val t = rememberInfiniteTransition(label = "amb")
    val a by t.animateFloat(0f, 1f, infiniteRepeatable(tween(14000, easing = LinearEasing), RepeatMode.Reverse), label = "a")
    Canvas(Modifier.fillMaxSize()) {
        val w = size.width; val h = size.height
        val c1 = Offset(w * (0.2f + 0.5f * a), h * 0.2f)
        val c2 = Offset(w * (0.9f - 0.5f * a), h * 0.85f)
        drawCircle(Brush.radialGradient(listOf(Color(0x556366F1), Color.Transparent), center = c1, radius = w * 0.8f), radius = w * 0.8f, center = c1)
        drawCircle(Brush.radialGradient(listOf(Color(0x4422D3EE), Color.Transparent), center = c2, radius = w * 0.7f), radius = w * 0.7f, center = c2)
    }
}

// ---------------- المطوّر ----------------
const val DEV_NAME = "محمد العمري"
const val DEV_PHONE = "730215825"
const val DEV_WA = "967730215825"   // 00967 + الرقم

@Composable
fun DevFooter() {
    var open by remember { mutableStateOf(false) }
    Row(
        Modifier.clip(RoundedCornerShape(50)).clickable { open = true }.padding(horizontal = 14.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text("</>", color = P.acc, fontSize = 12.sp, fontWeight = FontWeight.Bold)
        Spacer(Modifier.width(8.dp))
        Text("تطوير وبرمجة $DEV_NAME", color = P.sub, fontSize = 12.sp)
    }
    if (open) AboutDialog { open = false }
}

@Composable
fun AboutDialog(onDismiss: () -> Unit) {
    val ctx = LocalContext.current
    val sc = remember { Animatable(0.6f) }
    LaunchedEffect(Unit) { sc.animateTo(1f, spring(Spring.DampingRatioMediumBouncy, Spring.StiffnessLow)) }
    AlertDialog(
        onDismissRequest = onDismiss,
        confirmButton = { TextButton(onClick = onDismiss) { Text("إغلاق") } },
        text = {
            Column(Modifier.fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally) {
                Box(Modifier.scale(sc.value)) { Logo(88.dp) }
                Spacer(Modifier.height(12.dp))
                Text("ShareHub", fontSize = 22.sp, fontWeight = FontWeight.Bold)
                Text("الإصدار 1.0", color = P.sub, fontSize = 12.sp)
                Spacer(Modifier.height(16.dp))
                Text("تطوير وبرمجة", color = P.sub, fontSize = 12.sp)
                Text(DEV_NAME, fontSize = 20.sp, fontWeight = FontWeight.Bold, color = P.acc)
                Spacer(Modifier.height(4.dp))
                Text(DEV_PHONE, fontSize = 18.sp, fontWeight = FontWeight.SemiBold)
                Spacer(Modifier.height(14.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    Box(Modifier.weight(1f)) {
                        BigButton("اتصال", "📞", true) {
                            runCatching { ctx.startActivity(Intent(Intent.ACTION_DIAL, Uri.parse("tel:$DEV_PHONE")).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
                        }
                    }
                    Box(Modifier.weight(1f)) {
                        BigButton("نسخ", "📋", false) {
                            (ctx.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager)
                                .setPrimaryClip(ClipData.newPlainText("phone", DEV_PHONE))
                        }
                    }
                }
                Spacer(Modifier.height(10.dp))
                BigButton("مراسلة عبر واتساب", "💬", true) {
                    runCatching { ctx.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse("https://wa.me/$DEV_WA")).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
                }
            }
        }
    )
}

// ---------------- نص / روابط ----------------
@Composable
fun TextSendDialog(onDismiss: () -> Unit) {
    val ctx = LocalContext.current
    var t by remember { mutableStateOf("") }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("إرسال نص أو رابط") },
        text = {
            Column {
                OutlinedTextField(t, { t = it }, Modifier.fillMaxWidth(), minLines = 3, maxLines = 6, shape = RoundedCornerShape(14.dp))
                TextButton(onClick = {
                    val cm = ctx.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                    t = cm.primaryClip?.getItemAt(0)?.coerceToText(ctx)?.toString() ?: t
                }) { Text("📋 لصق من الحافظة") }
            }
        },
        confirmButton = { TextButton(onClick = { if (t.isNotBlank()) { Hub.sendText(t.trim()); onDismiss() } }) { Text("إرسال") } },
        dismissButton = { TextButton(onClick = onDismiss) { Text("إلغاء") } }
    )
}

@Composable
fun TextCard(m: TextMsg, modifier: Modifier) {
    val ctx = LocalContext.current
    val isUrl = m.text.startsWith("http://") || m.text.startsWith("https://")
    Column(
        modifier.fillMaxWidth().cardClick(16.dp, P.card) {
            (ctx.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager).setPrimaryClip(ClipData.newPlainText("text", m.text))
            Hub.notice = "📋 تم النسخ"
        }.padding(14.dp)
    ) {
        Row(verticalAlignment = Alignment.Top) {
            Text(if (m.incoming) "⬇️" else "⬆️"); Spacer(Modifier.width(10.dp))
            Text(m.text, color = P.text, maxLines = 4, modifier = Modifier.weight(1f))
        }
        Text(if (isUrl) "اضغط للنسخ  •  فتح الرابط ↗" else "اضغط للنسخ", color = P.acc, fontSize = 12.sp,
            modifier = Modifier.padding(top = 6.dp).then(
                if (isUrl) Modifier.clickable {
                    runCatching { ctx.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(m.text.trim())).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
                } else Modifier
            ))
    }
}