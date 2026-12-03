package com.gaslog.app.ui

import android.Manifest
import android.content.Intent
import android.content.pm.ActivityInfo
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.Paint
import android.net.Uri
import android.os.SystemClock
import android.provider.Settings
import android.util.Size
import android.view.ViewGroup
import androidx.activity.compose.BackHandler
import androidx.activity.compose.LocalActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.camera.core.ImageAnalysis
import androidx.camera.core.TorchState
import androidx.camera.core.ZoomState
import androidx.camera.core.resolutionselector.AspectRatioStrategy
import androidx.camera.core.resolutionselector.ResolutionSelector
import androidx.camera.core.resolutionselector.ResolutionStrategy
import androidx.camera.mlkit.vision.MlKitAnalyzer
import androidx.camera.view.CameraController
import androidx.camera.view.LifecycleCameraController
import androidx.camera.view.PreviewView
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.TextAutoSize
import androidx.compose.material3.Button
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInParent
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.content.ContextCompat
import androidx.lifecycle.Observer
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.gaslog.app.GasViewModel
import com.gaslog.app.LiveField
import com.gaslog.app.LiveReader
import com.gaslog.app.LiveVotes
import com.gaslog.app.OcrLine
import com.gaslog.app.Pick
import com.gaslog.app.quarterTurn
import com.gaslog.app.turned
import com.google.mlkit.vision.text.TextRecognition
import com.google.mlkit.vision.text.latin.TextRecognizerOptions
import kotlinx.coroutines.delay

private val LOCKED = Color(0xFF40C057)
private val LOCKED_FILL = Color(0xFF2B8A3E)
private val SEEN = Color(0xFFFFD43B)
private val SOFT = Color(0xFFCED4DA)

/** The fields that have to be found before the scan finishes by itself (octane is a bonus). */
private val CORE = listOf(LiveField.PPG, LiveField.GALLONS, LiveField.COST, LiveField.ODO, LiveField.TRIP_A)

/**
 * Full-screen camera view. Point it at the pump, then at the dash: numbers are recognized on the phone
 * as you move, locked in once they've been read the same way a few times, and sent to the form.
 */
@Composable
fun LiveScanScreen(vm: GasViewModel) {
    val context = LocalContext.current
    // Opened while typing in the form: the keyboard would stay up over the scan.
    val focus = LocalFocusManager.current
    LaunchedEffect(Unit) { focus.clearFocus() }
    fun allowed() = ContextCompat.checkSelfPermission(context, Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED
    var granted by remember { mutableStateOf(allowed()) }
    var denied by remember { mutableStateOf(false) }
    val ask = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { ok ->
        granted = ok
        denied = !ok
    }
    LaunchedEffect(Unit) { if (!granted) ask.launch(Manifest.permission.CAMERA) }
    // Back from Android settings with the camera allowed: start scanning.
    LifecycleResumeEffect(Unit) {
        if (allowed()) granted = true
        onPauseOrDispose {}
    }
    BackHandler { vm.closeLiveScan() }

    Surface(Modifier.fillMaxSize(), color = Color.Black) {
        when {
            granted -> Scanner(vm)
            denied -> Column(
                Modifier.fillMaxSize().padding(24.dp),
                verticalArrangement = Arrangement.Center,
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                Text(
                    "Live scan needs the camera. Allow it here or in Android settings, or add photos from your gallery instead.",
                    color = Color.White,
                    textAlign = TextAlign.Center,
                )
                Spacer(Modifier.height(16.dp))
                Button(onClick = { ask.launch(Manifest.permission.CAMERA) }) { Text("Allow camera") }
                // After "Don't allow" twice Android stops asking, so the button above does nothing.
                TextButton(onClick = {
                    runCatching {
                        context.startActivity(
                            Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.fromParts("package", context.packageName, null)),
                        )
                    }
                }) { Text("Open Android settings", color = Color.White) }
                TextButton(onClick = { vm.closeLiveScan() }) { Text("Back", color = Color.White) }
            }
        }
    }
}

@Composable
private fun Scanner(vm: GasViewModel) {
    val context = LocalContext.current
    val owner = LocalLifecycleOwner.current
    val haptic = LocalHapticFeedback.current
    val votes = remember { LiveVotes() }
    val locked = remember { mutableStateMapOf<LiveField, Double>() }
    // The preview as it was when each number locked; handed on as photos so Gemini can double-check and fill gaps.
    val snaps = remember { mutableMapOf<LiveField, Bitmap>() }
    var picks by remember { mutableStateOf<List<Pick>>(emptyList()) }
    var seen by remember { mutableStateOf<List<OcrLine>>(emptyList()) }
    var noNumbers by remember { mutableStateOf(false) }
    var showSeen by remember { mutableStateOf(false) }
    var torch by remember { mutableStateOf(false) }
    var zoom by remember { mutableFloatStateOf(1f) }
    // Top edge of the bottom panel: what's under it isn't read. A plain holder, so layout doesn't recompose anything.
    val panelTop = remember { floatArrayOf(Float.MAX_VALUE) }

    val preview = remember {
        PreviewView(context).apply {
            layoutParams = ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
            scaleType = PreviewView.ScaleType.FILL_CENTER
            // TextureView: lets us grab the current frame as a bitmap.
            implementationMode = PreviewView.ImplementationMode.COMPATIBLE
            // Pump, then walk to the car, then the dash: longer than most screen timeouts.
            keepScreenOn = true
        }
    }
    val controller = remember { LifecycleCameraController(context) }

    fun finish(includeCurrent: Boolean) {
        // "Aim at it and tap Done": the frame in view is read as a photo when it may show a missing number —
        // not when it shows the side (pump or dash) whose numbers are all locked already.
        val missing = CORE.filter { it !in locked }
        val inView = picks.filter { locked[it.field] == it.value }.map { it.field.pump }.toSet()
        val useful = includeCurrent && missing.isNotEmpty() && (inView.isEmpty() || missing.any { it.pump in inView })
        // Not the frame of a number that was tapped away since.
        vm.applyLive(locked.toMap(), snaps.filterKeys { it in locked }, if (useful) preview.bitmap else null)
    }

    // Back (an edge swipe, easily done by accident) keeps what's locked: the pump display may be gone by now.
    // ✕ and Discard are the ways to drop it.
    BackHandler { if (locked.isEmpty()) vm.closeLiveScan() else finish(includeCurrent = false) }

    // The panel is laid out for portrait. Turned sideways, the phone still reads: see quarterTurn below.
    val activity = LocalActivity.current
    DisposableEffect(activity) {
        val before = activity?.requestedOrientation
        activity?.requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_PORTRAIT
        onDispose { if (before != null) activity.requestedOrientation = before }
    }

    DisposableEffect(owner) {
        val main = ContextCompat.getMainExecutor(context)
        val recognizer = TextRecognition.getClient(TextRecognizerOptions.DEFAULT_OPTIONS)
        var lastNumberAt = SystemClock.elapsedRealtime()
        preview.controller = controller
        controller.setEnabledUseCases(CameraController.IMAGE_ANALYSIS)
        controller.imageAnalysisBackpressureStrategy = ImageAnalysis.STRATEGY_KEEP_ONLY_LATEST
        controller.imageAnalysisResolutionSelector = ResolutionSelector.Builder()
            // 16:9, or the default 4:3 preference caps this at 1440×1080 with more of it off the sides of the screen.
            .setAspectRatioStrategy(AspectRatioStrategy.RATIO_16_9_FALLBACK_AUTO_STRATEGY)
            .setResolutionStrategy(
                ResolutionStrategy(Size(1920, 1080), ResolutionStrategy.FALLBACK_RULE_CLOSEST_LOWER_THEN_HIGHER),
            )
            .build()
        controller.setImageAnalysisAnalyzer(
            main,
            // View-referenced coordinates: the boxes line up with the preview on screen.
            MlKitAnalyzer(listOf(recognizer), ImageAnalysis.COORDINATE_SYSTEM_VIEW_REFERENCED, main) { result ->
                val text = result.getValue(recognizer) ?: return@MlKitAnalyzer
                val now = SystemClock.elapsedRealtime()
                val right = preview.width.toFloat()
                val bottom = minOf(preview.height.toFloat(), panelTop[0])
                fun inView(l: OcrLine) = l.cx in 0f..right && l.cy in 0f..bottom
                val turns = IntArray(4)
                val lines = text.textBlocks.flatMap { it.lines }.mapNotNull { l ->
                    val b = l.boundingBox ?: return@mapNotNull null
                    // Which way the text runs; short scraps (a digit on a dial) don't say.
                    if (l.text.length >= 3) l.cornerPoints?.takeIf { it.size >= 2 }?.let { c ->
                        turns[quarterTurn((c[1].x - c[0].x).toFloat(), (c[1].y - c[0].y).toFloat())]++
                    }
                    OcrLine(l.text, b.left.toFloat(), b.top.toFloat(), b.right.toFloat(), b.bottom.toFloat())
                }
                // Phone held sideways: turn the boxes the way most of the text clearly runs, read, and turn the picks back.
                val q = turns.indices.maxBy { turns[it] }.takeIf { turns[it] * 2 > turns.sum() } ?: 0
                // The recognizer gets the whole camera image, and all of it helps tell the numbers apart (a "TRIP B"
                // just off screen). But only a number in the viewfinder counts: not one cropped off the sides or
                // hidden under the panel, where it would lock unseen.
                val frame = LiveReader.analyze(lines.map { it.turned(q) }, vm.liveHint(votes.locked[LiveField.ODO]))
                    .map { it.copy(line = it.line.turned(4 - q)) }
                    .filter { inView(it.line) }
                seen = lines
                picks = frame
                if (lines.any { l -> inView(l) && l.text.any(Char::isDigit) }) lastNumberAt = now
                noNumbers = now - lastNumberAt > 2500
                val newly = votes.add(frame, now)
                if (newly.isNotEmpty()) {
                    locked.clear()
                    locked.putAll(votes.locked)
                    haptic.performHapticFeedback(HapticFeedbackType.Confirm)
                    preview.bitmap?.let { bmp -> newly.forEach { snaps[it] = bmp } }
                }
            },
        )
        // The camera turns the light off and zooms back out whenever the app is left: show what it's really doing.
        val torchObserver = Observer<Int> { torch = it == TorchState.ON }
        val zoomObserver = Observer<ZoomState> { zoom = it.zoomRatio }
        controller.torchState.observe(owner, torchObserver)
        controller.zoomState.observe(owner, zoomObserver)
        controller.bindToLifecycle(owner)
        onDispose {
            controller.torchState.removeObserver(torchObserver)
            controller.zoomState.removeObserver(zoomObserver)
            controller.clearImageAnalysisAnalyzer()
            controller.unbind()
            recognizer.close()
        }
    }

    // Everything found: show it all green for a moment (time to tap a wrong one), then go back to the form.
    // A number that changes meanwhile (the pump topped off) starts the moment again.
    val complete = CORE.all { it in locked }
    LaunchedEffect(complete, locked.toMap()) {
        if (complete) {
            delay(2000)
            finish(includeCurrent = false)
        }
    }

    Box(Modifier.fillMaxSize()) {
        AndroidView(factory = { preview }, modifier = Modifier.fillMaxSize())
        if (showSeen) SeenOverlay(seen)
        BoxOverlay(picks, locked)

        Row(
            Modifier.fillMaxWidth().statusBarsPadding().padding(8.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            RoundButton("✕", "Close live scan without keeping the numbers") { vm.closeLiveScan() }
            Spacer(Modifier.weight(1f))
            // Small digits (a dash odometer from the driver's seat) read much better at 2×.
            RoundButton(if (zoom < 1.5f) "1×" else "2×", if (zoom < 1.5f) "Zoom in" else "Zoom back out") {
                controller.setZoomRatio(if (zoom < 1.5f) minOf(2f, controller.zoomState.value?.maxZoomRatio ?: 2f) else 1f)
            }
            // Shows all the text the camera picks up, to see why a number isn't being found.
            RoundButton(if (showSeen) "Aa On" else "Aa", "Show all text the camera reads, ${if (showSeen) "on" else "off"}") {
                showSeen = !showSeen
            }
            RoundButton(if (torch) "🔦 On" else "🔦", "Flashlight, ${if (torch) "on" else "off"}") {
                controller.enableTorch(!torch)
            }
        }

        Column(
            Modifier
                .align(Alignment.BottomCenter)
                .fillMaxWidth()
                .onGloballyPositioned { panelTop[0] = it.positionInParent().y }
                .background(Color(0xCC000000))
                // A tap that misses a button must not fall through to the preview and refocus on what's hidden here.
                .pointerInput(Unit) {}
                .navigationBarsPadding()
                .padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            val pumpLeft = CORE.filter { it.pump && it !in locked }
            val dashLeft = CORE.filter { !it.pump && it !in locked }
            Text(
                when {
                    complete -> "Got everything ✓  Opening the form — tap a number if it's wrong."
                    locked.isEmpty() -> "Point at the pump display once it has stopped, or at the dashboard."
                    pumpLeft.isEmpty() -> "Pump ✓  Now the dashboard — ${dashLeft.joinToString(" and ") { it.title }}."
                    dashLeft.isEmpty() -> "Dashboard ✓  Now the pump — ${pumpLeft.joinToString(", ") { it.title }}."
                    else -> "Still looking for ${(pumpLeft + dashLeft).joinToString(", ") { it.title }}."
                },
                color = Color.White,
                fontWeight = FontWeight.SemiBold,
                fontSize = 16.sp,
                modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
            )
            FieldGrid(locked) { f ->
                votes.reject(f)
                locked.clear()
                locked.putAll(votes.locked)
            }
            Text(
                when {
                    noNumbers -> "No numbers in view — move closer, or tap 🔦 if it's dark."
                    locked.isNotEmpty() -> "Wrong number? Tap it to drop it. Missing one? Aim at it and tap Done."
                    else -> "Hold steady. Tap the display if it's blurry or washed out; 2× zooms in."
                },
                color = SOFT,
                fontSize = 12.sp,
                lineHeight = 16.sp,
            )
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                OutlinedButton(onClick = { vm.closeLiveScan() }, modifier = Modifier.weight(1f)) {
                    Text(if (locked.isEmpty()) "Cancel" else "Discard", color = Color.White)
                }
                Button(onClick = { finish(includeCurrent = true) }, modifier = Modifier.weight(1f)) {
                    Text(if (locked.isEmpty()) "Use this frame" else "Done", fontWeight = FontWeight.Bold)
                }
            }
        }
    }
}

/** One cell per field: green with a tick once locked; tap a locked one to drop it. */
@Composable
private fun FieldGrid(locked: Map<LiveField, Double>, onReject: (LiveField) -> Unit) {
    LiveField.entries.chunked(3).forEach { row ->
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            row.forEach { f ->
                val v = locked[f]
                Surface(
                    onClick = { onReject(f) },
                    enabled = v != null,
                    shape = RoundedCornerShape(10.dp),
                    color = if (v != null) LOCKED_FILL else Color(0x33FFFFFF),
                    modifier = Modifier.weight(1f),
                ) {
                    Column(Modifier.padding(horizontal = 10.dp, vertical = 6.dp)) {
                        Text(
                            if (v != null) "${f.title} ✓" else f.title,
                            color = if (v != null) Color.White else SOFT,
                            fontSize = 11.sp,
                            lineHeight = 14.sp,
                            maxLines = 1,
                        )
                        // One line that shrinks to fit: at a large font size "123,456" must not wrap out of sight or lose a digit.
                        Text(
                            when {
                                v != null -> format(f, v)
                                f in CORE -> "…"
                                else -> "optional"
                            },
                            color = if (v != null) Color.White else Color(0xFF868E96),
                            fontWeight = FontWeight.Bold,
                            lineHeight = 20.sp,
                            maxLines = 1,
                            softWrap = false,
                            autoSize = TextAutoSize.StepBased(minFontSize = 8.sp, maxFontSize = 16.sp),
                        )
                    }
                }
            }
        }
    }
}

/**
 * Outlines the numbers the current frame read and says what each was read as ("Gallons 8.021"), so a misread
 * shows before it locks: green with a tick when that value is locked, yellow while still checking.
 */
@Composable
private fun BoxOverlay(picks: List<Pick>, locked: Map<LiveField, Double>) {
    val density = LocalDensity.current
    val textPx = with(density) { 14.sp.toPx() }
    val dp = density.density
    // Labels stay clear of the status bar and the buttons at the top.
    val topSafe = WindowInsets.statusBars.getTop(density) + 64 * dp
    val paint = remember(textPx) { Paint().apply { isAntiAlias = true; textSize = textPx; isFakeBoldText = true } }
    val backing = remember { Paint().apply { isAntiAlias = true; color = 0xD9000000.toInt() } }
    Canvas(Modifier.fillMaxSize()) {
        val canvas = drawContext.canvas.nativeCanvas
        // Two numbers read off one line of text share its box: one outline, one label.
        for ((l, group) in picks.groupBy { it.line }) {
            val ok = group.all { locked[it.field] == it.value }
            val color = if (ok) LOCKED else SEEN
            drawRoundRect(
                color = color,
                topLeft = Offset(l.left - 3 * dp, l.top - 3 * dp),
                size = androidx.compose.ui.geometry.Size(l.right - l.left + 6 * dp, l.bottom - l.top + 6 * dp),
                cornerRadius = CornerRadius(6 * dp, 6 * dp),
                style = Stroke(width = 2.5f * dp),
            )
            val label = (if (ok) "✓ " else "") + group.joinToString(" · ") { "${it.field.title} ${format(it.field, it.value)}" }
            val w = paint.measureText(label) + 12 * dp
            val h = textPx + 8 * dp
            val x = (l.left - 3 * dp).coerceIn(0f, (size.width - w).coerceAtLeast(0f))
            val above = l.top - 6 * dp - h
            val y = if (above >= topSafe) above else l.bottom + 6 * dp
            canvas.drawRoundRect(x, y, x + w, y + h, 4 * dp, 4 * dp, backing)
            paint.color = color.toArgb()
            canvas.drawText(label, x + 6 * dp, y + h - 4 * dp - paint.descent() / 2, paint)
        }
    }
}

/** Every line of text the recognizer read in this frame, written over it in grey. */
@Composable
private fun SeenOverlay(lines: List<OcrLine>) {
    val density = LocalDensity.current
    val textPx = with(density) { 12.sp.toPx() }
    val dp = density.density
    val paint = remember(textPx) { Paint().apply { isAntiAlias = true; textSize = textPx; color = android.graphics.Color.WHITE } }
    val bg = remember { Paint().apply { color = 0xB3000000.toInt() } }
    Canvas(Modifier.fillMaxSize()) {
        for (l in lines) {
            drawRoundRect(
                color = Color(0x99ADB5BD),
                topLeft = Offset(l.left, l.top),
                size = androidx.compose.ui.geometry.Size(l.right - l.left, l.bottom - l.top),
                cornerRadius = CornerRadius(2 * dp, 2 * dp),
                style = Stroke(width = dp),
            )
            val c = drawContext.canvas.nativeCanvas
            val w = paint.measureText(l.text)
            c.drawRect(l.left, l.bottom + dp, l.left + w + 4 * dp, l.bottom + textPx + 5 * dp, bg)
            c.drawText(l.text, l.left + 2 * dp, l.bottom + textPx + dp, paint)
        }
    }
}

@Composable
private fun RoundButton(text: String, description: String, onClick: () -> Unit) {
    Surface(
        onClick = onClick,
        shape = RoundedCornerShape(50),
        color = Color(0x88000000),
        modifier = Modifier.semantics { contentDescription = description },
    ) {
        Text(text, color = Color.White, fontSize = 18.sp, modifier = Modifier.padding(horizontal = 16.dp, vertical = 10.dp))
    }
}

private fun format(f: LiveField, v: Double): String = when (f) {
    LiveField.ODO -> GasViewModel.fmtInt(v)
    else -> String.format(java.util.Locale.US, "%.${f.decimals}f", v)
}
