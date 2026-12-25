package com.example.evoke.ui

// "My memories" screen: a shelf of five jars of fireflies above a V-shaped memory book.
//
// How it works
//  - The backend owns the truth. The screen receives `pendingCount` (memories waiting, 0..5),
//    `stage` (what the processor is doing) and `isSaving`.
//  - Pressing the button processes ONE memory (the oldest). The rightmost full jar is released:
//        stage WORKING    lid tips off, fireflies come out and keep wandering
//                         (audio -> transcript -> saved + audio deleted, summary fetched)
//        stage FINISHING  transcript saved and summary received: fireflies fly into the book,
//                         the book closes and glows
//        stage DONE       the summary is saved, the book re-opens, the button works again
//  - While it is running the button says "Stop". Stopping rolls back (each DB step is a transaction)
//    and the fireflies fly back into their jar.
//  - The tick box "save all" processes every waiting memory one after the other with the same animation.
//  - Online state is read from ConnectivityManager (needs ACCESS_NETWORK_STATE in the manifest).
//
// Dependencies: androidx.lifecycle:lifecycle-runtime-compose, kotlinx-coroutines-android.
// Colours all come from AppTheme.colors, so the Green and Blue themes both work.

import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.provider.Settings
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CheckboxDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import com.example.evoke.R
import com.example.evoke.ui.projectviewmodel.MemoriesViewModel
import com.example.evoke.ui.theme.AppColors
import com.example.evoke.ui.theme.AppTheme
import com.example.evoke.transcription.ProcessStage
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin
import kotlin.random.Random
import com.example.evoke.ui.components.HeaderSection
import com.example.evoke.ui.components.rememberBottomNavBarHeight
import androidx.lifecycle.compose.collectAsStateWithLifecycle
// ── Public contract with the backend layer ───────────────────────────────────────────────────

const val MEMORY_SHELF_SIZE = 5

data class MemoriesUiState(
    /** Memories waiting on the backend, clamped to 0..MEMORY_SHELF_SIZE. */
    val pendingCount: Int = 0,
    /** True from the moment processing starts until the book has re-opened. */
    val isSaving: Boolean = false,
    /** Which part of the processing is running (drives the animation). */
    val stage: ProcessStage = ProcessStage.IDLE,
    /** Tick box: process every waiting memory automatically. */
    val autoSave: Boolean = false,
    /** Last error message (no internet, Groq error...), shown under the button. */
    val error: String? = null,
)

// ── Screen ───────────────────────────────────────────────────────────────────────────────────

@Composable
fun MemoriesScreen(
    viewModel: MemoriesViewModel,
    onBack: () -> Unit,
) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    val isOnline by rememberIsOnline()

    LaunchedEffect(Unit) { viewModel.refresh() }
    LaunchedEffect(isOnline) { if (isOnline) viewModel.resumeAutoIfNeeded() }

    MemoriesContent(
        state = state,
        isOnline = isOnline,
        onBack = onBack,
        onClearShelf = viewModel::clearShelf,
        onStop = viewModel::stop,
        onAutoSaveChange = viewModel::setAutoSave,
        onReleaseFinished = viewModel::onReleaseFinished,
    )
}

@Composable
fun MemoriesContent(
    state: MemoriesUiState,
    isOnline: Boolean,
    onBack: () -> Unit,
    onClearShelf: () -> Unit,
    onStop: () -> Unit = {},
    onAutoSaveChange: (Boolean) -> Unit = {},
    /** Called each time a jar has finished its release (lid, fireflies, book close and reopen). */
    onReleaseFinished: () -> Unit = {},
) {
    val colors = AppTheme.colors
    val pending = state.pendingCount.coerceIn(0, MEMORY_SHELF_SIZE)
    val reduceMotion = rememberReduceMotion()

    // Jars currently showing as full. It trails `pending` while a release is still playing.
    var shown by remember { mutableIntStateOf(pending) }
    val animator = remember(reduceMotion) {
        ShelfAnimator(initial = pending, reduce = reduceMotion).also { it.onShownChanged = { n -> shown = n } }
    }
    SideEffect {
        animator.targetCount = pending
        animator.calm = !isOnline
        animator.working = state.isSaving
        animator.stage = state.stage
        animator.onReleaseFinished = onReleaseFinished
    }

    // One frame loop for the whole screen. It stops when the screen is not visible, and idles at
    // about 30 fps when nothing is being released (or sleeps entirely if the user turned animations off).
    var frameTick by remember { mutableLongStateOf(0L) }
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    LaunchedEffect(animator) {
        lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
            var last = androidx.compose.runtime.withFrameNanos { it }
            while (true) {
                val now = androidx.compose.runtime.withFrameNanos { it }
                val dt = ((now - last) / 1_000_000f).coerceAtMost(50f)
                if (!animator.isAnimating && dt < 32f) continue
                last = now
                animator.update(dt)
                frameTick = now
                if (reduceMotion && !animator.isAnimating) delay(250)
            }
        }
    }

    val offline = !isOnline && !state.isSaving
    val offlineWithMemories = offline && pending > 0   // still used by the title/sub `when`
    val title: String
    val sub: String
    val button: String
    when {
        state.isSaving -> {
            title = stringResource(R.string.memories_saving)
            sub = stringResource(R.string.memories_keep_app_open)
            button = stringResource(R.string.memories_stop)
        }
        offlineWithMemories -> {
            title = stringResource(R.string.memories_offline_title)
            sub = stringResource(R.string.memories_offline_sub)
            button = stringResource(R.string.memories_waiting_internet)
        }
        pending == 0 -> {
            title = stringResource(R.string.memories_all_saved)
            sub = stringResource(R.string.memories_shelf_clear)
            button = stringResource(R.string.memories_clear_shelf)
        }
        pending == MEMORY_SHELF_SIZE -> {
            title = stringResource(R.string.memories_shelf_full)
            sub = stringResource(R.string.memories_make_room)
            button = stringResource(R.string.memories_clear_shelf)
        }
        else -> {
            title = stringResource(R.string.memories_time_to_save)
            sub = pluralStringResource(R.plurals.memories_jars_waiting, pending, pending)
            button = stringResource(R.string.memories_clear_shelf)
        }
    }
    val note = when {
        state.error != null -> state.error
        !isOnline -> stringResource(R.string.memories_note_offline)
        pending == 0 && !state.isSaving -> stringResource(R.string.memories_note_saved)
        else -> stringResource(R.string.memories_note_online)
    }
    val buttonLabel = if (offline) stringResource(R.string.memories_waiting_internet) else button
    // While processing the button is the Stop button, so it stays enabled.
    val buttonEnabled = state.isSaving || (isOnline && state.pendingCount > 0)
    val emptyJars = MEMORY_SHELF_SIZE - shown
    val caption = if (emptyJars == 0) stringResource(R.string.memories_shelf_full)
    else pluralStringResource(R.plurals.memories_empty_jars, emptyJars, emptyJars)

    val headerHeight = 218.dp
    val bottomPadding = rememberBottomNavBarHeight()


    Box(Modifier.fillMaxSize().background(colors.background)) {

        // The whole screen scrolls (title, shelf, book AND the button), and it all slides
        // under the header, exactly like the profile screen.
        BoxWithConstraints(Modifier.fillMaxSize()) {
            // Same scene size as before: the space that used to be left between the header and the
            // (formerly fixed) button block.
            val sceneWidth: Dp = minOf(
                maxWidth,
                420.dp,
                ((maxHeight - (headerHeight - 36.dp) - (110.dp + bottomPadding) - 150.dp) * (SCENE_W / SCENE_H))
                    .coerceAtLeast(300.dp),
            )
            Column(
                Modifier.fillMaxSize().verticalScroll(rememberScrollState()),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                Spacer(Modifier.height(headerHeight - 36.dp))   // room for the header

                Text(
                    text = title,
                    color = colors.pagesText,
                    fontSize = 26.sp,
                    lineHeight = 30.sp,
                    textAlign = TextAlign.Center,
                    modifier = Modifier
                        .heightIn(min = 40.dp)
                        .padding(horizontal = 24.dp)
                        .semantics { liveRegion = LiveRegionMode.Polite },
                )
                Text(
                    text = sub,
                    color = colors.pagesText,
                    style = MaterialTheme.typography.bodyLarge,
                    textAlign = TextAlign.Center,
                    modifier = Modifier.padding(horizontal = 24.dp, vertical = 6.dp),
                )
                Spacer(Modifier.height(12.dp))
                Shelf(
                    animator = animator,
                    frameTick = { frameTick },
                    colors = colors,
                    caption = caption,
                    sceneWidth = sceneWidth,
                )
                Spacer(Modifier.height(12.dp))

                // Banner while saving. The space is always reserved so nothing below it jumps.
                Box(
                    Modifier
                        .fillMaxWidth()
                        .heightIn(min = 56.dp)
                        .padding(horizontal = 28.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    if (state.isSaving) {
                        Text(
                            text = stringResource(R.string.memories_keep_screen_open),
                            color = colors.pagesText,
                            fontSize = 15.sp,
                            textAlign = TextAlign.Center,
                            modifier = Modifier
                                .fillMaxWidth()
                                .background(colors.boxInner, RoundedCornerShape(16.dp))
                                .padding(horizontal = 16.dp, vertical = 12.dp)
                                .semantics { liveRegion = LiveRegionMode.Polite },
                        )
                    }
                }

                Column(
                    Modifier
                        .fillMaxWidth()
                        .padding(start = 28.dp, end = 28.dp, top = 12.dp, bottom = bottomPadding + 16.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                ) {
                    // Tick box: process every waiting memory without pressing the button each time.
                    Row(
                        Modifier
                            .fillMaxWidth()
                            .clickable { onAutoSaveChange(!state.autoSave) }
                            .padding(bottom = 8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.Center,
                    ) {
                        Checkbox(
                            checked = state.autoSave,
                            onCheckedChange = onAutoSaveChange,
                            colors = CheckboxDefaults.colors(
                                checkedColor = colors.headerButton,
                                checkmarkColor = colors.headerButtonText,
                                uncheckedColor = colors.pagesText,
                            ),
                        )
                        Text(
                            text = stringResource(R.string.memories_auto_save),
                            color = colors.pagesText,
                            fontSize = 14.sp,
                        )
                    }
                    Button(
                        onClick = if (state.isSaving) onStop else onClearShelf,
                        enabled = buttonEnabled,
                        shape = RoundedCornerShape(28.dp),
                        colors = ButtonDefaults.buttonColors(
                            containerColor = colors.headerButton,
                            contentColor = colors.headerButtonText,
                            disabledContainerColor = colors.boxInner,
                            disabledContentColor = colors.pagesText.copy(alpha = 0.6f),
                        ),
                        modifier = Modifier.fillMaxWidth().height(56.dp),
                    ) { Text(buttonLabel, fontSize = 20.sp) }
                    Spacer(Modifier.height(8.dp))
                    Text(note, color = colors.pagesText.copy(alpha = 0.75f), fontSize = 13.sp, textAlign = TextAlign.Center)
                }
            }
        }


        HeaderSection(
            title = stringResource(R.string.pending_conversations),
            spacing = 45.dp,
            textSize = 41.sp,
            bottomspace = 34.dp,
            leaves = colors.headerDecorOffset2,
            headerHeight = headerHeight,
            onBack = onBack,
        )
    }
}


@Composable
private fun Shelf(
    animator: ShelfAnimator,
    frameTick: () -> Long,
    colors: AppColors,
    caption: String,
    sceneWidth: Dp,
) {
    val density = LocalDensity.current
    val unit = with(density) { sceneWidth.toPx() } / SCENE_W
    val palette = remember(colors) { ShelfPalette(colors) }
    val style = remember(unit) { SceneStyle(unit) }
    val description = stringResource(R.string.memories_scene_description)
    val captionTop = with(density) { ((SHELF_Y + 22f) * unit).toDp() }


    Box(Modifier.width(sceneWidth).height(sceneWidth * (SCENE_H / SCENE_W)).semantics { contentDescription = description }) {
        Canvas(Modifier.fillMaxSize()) {
            frameTick() // reading the tick here redraws only this canvas, it never recomposes the screen
            drawScene(animator, palette, style)
        }
        Text(
            text = caption,
            color = colors.pagesText.copy(alpha = 0.8f),
            fontSize = 14.sp,
            textAlign = TextAlign.Center,
            modifier = Modifier.align(Alignment.TopCenter).padding(top = captionTop),
        )
    }
}

// ── Connectivity and accessibility helpers ───────────────────────────────────────────────────


@Composable
private fun rememberIsOnline(): State<Boolean> {
    val context = LocalContext.current.applicationContext
    val flow = remember(context) { context.onlineFlow() }
    // Lifecycle-aware: stops listening in the background and re-checks when you come back.
    return flow.collectAsStateWithLifecycle(initialValue = remember(context) { context.isOnlineNow() })
}

// "Online" = the system has validated real internet access, not just a Wi-Fi connection.
private fun NetworkCapabilities?.isOnline(): Boolean =
    this != null &&
            hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) &&
            hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED)

private fun Context.isOnlineNow(): Boolean {
    val cm = getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
    return cm.getNetworkCapabilities(cm.activeNetwork).isOnline()
}

private fun Context.onlineFlow(): Flow<Boolean> = callbackFlow {
    val cm = getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
    val callback = object : ConnectivityManager.NetworkCallback() {
        override fun onAvailable(network: Network) { trySend(cm.getNetworkCapabilities(network).isOnline()) }
        override fun onCapabilitiesChanged(network: Network, caps: NetworkCapabilities) { trySend(caps.isOnline()) }
        override fun onLost(network: Network) { trySend(false) }
    }
    cm.registerDefaultNetworkCallback(callback) // API 24+
    trySend(isOnlineNow())
    awaitClose { cm.unregisterNetworkCallback(callback) }
}.distinctUntilChanged()

/** True when the user turned system animations off (Developer options or Remove animations). */
@Composable
private fun rememberReduceMotion(): Boolean {
    val context = LocalContext.current
    return remember {
        Settings.Global.getFloat(context.contentResolver, Settings.Global.ANIMATOR_DURATION_SCALE, 1f) == 0f
    }
}

// ── Scene geometry (design units, scaled by one factor so any width works) ───────────────────

private const val SCENE_W = 340f
private const val SCENE_H = 396f                      // was 360 (room for the lower, bigger book)
private const val JARS = MEMORY_SHELF_SIZE
private val JAR_X = floatArrayOf(40f, 105f, 170f, 235f, 300f)   // spacing 65 for the wider jars
private const val SHELF_Y = 160f
private const val BODY_H = 90f                        // was 84
private const val BODY_Y = SHELF_Y - 2f - BODY_H
private const val LID_Y = BODY_Y - 8f
private const val JAR_W = 58f                         // was 54
private const val LID_W = 56f                         // was 52
private const val BOOK_Y = 312f                       // was 282 (book moves down)
private const val BOOK_SCALE = 0.77f                  // was 0.7
private val HOME_X = floatArrayOf(-12f, 12f, -2f)
private val HOME_Y = floatArrayOf(26f, 48f, 68f)      // fireflies spread out in the taller jar
private const val TH_OPEN = 52f   // angle of each book half from vertical when open
private const val TH_SHUT = 4f
private const val TILT_SHUT = 8f  // the shut book leans a little

private class ShelfPalette(c: AppColors) {
    val dark = c.pagesText
    val coverLeft = c.pagesText
    val coverRight = lerp(c.pagesText, Color.Black, 0.15f)
    val page = c.boxOuter
    val pageLine = c.boxInner
    val jarFill = c.boxOuter
    val lidEmpty = c.boxInner
    val dash = c.staticwave
    val shelfBase = c.boxInner
    val glow = c.iconSelected
    val fireflyCore = c.popupText
    val thread = c.popupText
}

private class SceneStyle(val u: Float) {
    val dashStroke = Stroke(width = 2.5f * u, pathEffect = PathEffect.dashPathEffect(floatArrayOf(4f * u, 4f * u)))
    val jarStroke = Stroke(width = 3f * u)
}

// Strokes inside the book are in book units (the canvas is scaled), so they are plain constants.
private val StrokePage = Stroke(width = 1.5f, join = StrokeJoin.Round)
private val StrokeCap2 = Stroke(width = 2f, join = StrokeJoin.Round)
private val StrokeArc = Stroke(width = 1.4f)
private val StrokeString = Stroke(width = 2.4f, cap = StrokeCap.Round)
private val StrokeThread by lazy {
    Stroke(width = 2f, cap = StrokeCap.Round, pathEffect = PathEffect.dashPathEffect(floatArrayOf(5f, 4f)))
}

// ── Animation state (plain Kotlin, no allocations per frame) ─────────────────────────────────

// HOLD = reduced-motion version of ROAM: the firefly waits where it is until the summary is ready.
private enum class FireflyState { JAR, WAIT, OUT, ROAM, HOLD, IN, GONE }

private class Firefly(val jar: Int, val homeX: Float, val homeY: Float, val phase: Float) {
    var state = FireflyState.JAR
    var x = 0f; var y = 0f; var alpha = 0f; var scale = 1f
    var p1 = phase; var p2 = phase * 0.7f; var pb = phase
    var goAt = 0.0; var t0 = 0.0; var duration = 1f
    var ax = 0f; var ay = 0f; var bx = 0f; var by = 0f; var cx = 0f; var cy = 0f
    val wx = FloatArray(2); val wy = FloatArray(2)
    var seg = 0
}

private class ShelfAnimator(initial: Int, private val reduce: Boolean) {
    var calm = false           // offline: fireflies drift slowly
    var working = false        // saving: fireflies glow a little faster while the backend is busy
    var targetCount = initial
    /** Set from the UI state every recomposition; this is what starts / continues / aborts a release. */
    var stage = ProcessStage.IDLE
    var shown = initial
        private set
    var onShownChanged: ((Int) -> Unit)? = null
    var onReleaseFinished: (() -> Unit)? = null

    private val rng = Random(7)
    private var clock = 0.0
    private var nextFillAt = 0.0

    val fill = FloatArray(JARS) { if (it < initial) 1f else 0f }
    private val fillTarget = fill.copyOf()
    val lid = FloatArray(JARS)
    private val lidTarget = FloatArray(JARS)
    private val openAt = DoubleArray(JARS)
    private val left = IntArray(JARS)
    private val arrived = IntArray(JARS)
    val flies = Array(JARS * 3) { Firefly(it / 3, HOME_X[it % 3], HOME_Y[it % 3], rng.nextFloat() * 6.28f) }

    private var releaseJar = -1
    private var running = false     // a release is playing (from lid-off until the book has re-opened)
    private var committed = false   // transcript saved + summary received: fireflies may fly into the book
    private var aborted = false     // the run was stopped / failed: the book re-opens silently
    private var awake = false
    var awakeT = 0f; private set
    private var glowFlash = 0f
    var hazeV = 0f; private set
    private var hazeTarget = 0f
    var pulse = 0f; private set
    private var kick = 0f
    private var bookPhase = 0   // 0 open, 1 closing, 2 shut (held until the DB is done), 3 opening
    private var bookT0 = 0.0
    private var closeAt = -1.0
    var th = TH_OPEN; private set
    var tilt = 0f; private set
    var sway = 0f; private set
    val specks = arrayOf(
        floatArrayOf(-72f, -128f, 0f), floatArrayOf(-98f, -40f, 1.3f), floatArrayOf(88f, -78f, 2.6f),
        floatArrayOf(34f, -156f, 3.9f), floatArrayOf(-34f, -168f, 5.2f), floatArrayOf(104f, -132f, 6.5f),
    )
    val speckX = FloatArray(6); val speckY = FloatArray(6); val speckA = FloatArray(6)
    val capPath = Path(); val arcPath = Path()

    val hazeBase get() = max(hazeV, max(0.35f * awakeT, 0.6f * glowFlash))

    val isAnimating: Boolean
        get() {
            if (releaseJar != -1 || running || shown != targetCount) return true
            if (stage == ProcessStage.WORKING || stage == ProcessStage.FINISHING) return true
            if (awakeT > 0.01f || hazeV > 0.01f || glowFlash > 0.01f) return true
            for (i in 0 until JARS) {
                if (abs(fill[i] - fillTarget[i]) > 0.01f || abs(lid[i] - lidTarget[i]) > 0.01f) return true
            }
            return false
        }

    private fun rnd(a: Float, b: Float) = a + rng.nextFloat() * (b - a)
    private fun ease(t: Float) = t * t * (3f - 2f * t)
    private fun mix(a: Float, b: Float, t: Float) = a + (b - a) * t
    private fun damp(v: Float, t: Float, k: Float) = v + (t - v) * k

    fun update(dt: Float) {
        if (dt <= 0f) return
        clock += dt
        reconcile()
        val kLid = 1f - exp(-dt / 90f)
        val kFill = 1f - exp(-dt / 140f)
        for (i in 0 until JARS) {
            if (openAt[i] > 0.0 && clock >= openAt[i]) lidTarget[i] = 1f
            lid[i] = damp(lid[i], lidTarget[i], kLid)
            fill[i] = damp(fill[i], fillTarget[i], kFill)
        }
        for (f in flies) updateFly(f, dt)
        updateBook(dt)
    }

    // Jars are always contiguous from the left: jar i is full while i < count.
    private fun reconcile() {
        // The processor stopped or failed before the summary was ready: put the fireflies back.
        if (running && stage == ProcessStage.IDLE) abort()

        // Processing started: release the rightmost full jar. The fireflies wander until `committed`.
        val active = stage == ProcessStage.WORKING || stage == ProcessStage.FINISHING
        if (active && !running && releaseJar == -1 && shown > 0) startRelease(shown - 1)

        // Summary received + saved: the fireflies may fly into the book now.
        if (running && (stage == ProcessStage.FINISHING || stage == ProcessStage.DONE)) committed = true

        if (releaseJar != -1) return                                 // the release owns the jars
        if (shown > targetCount) closeJar(shown - 1)                 // count dropped without a release: just remove
        else if (shown < targetCount && clock >= nextFillAt) {        // fill left to right
            fillJar(shown); nextFillAt = clock + 180.0
        }
    }

    private fun fillJar(i: Int) {
        fillTarget[i] = 1f; lidTarget[i] = 0f; openAt[i] = 0.0
        for (k in 0 until 3) flies[i * 3 + k].apply { state = FireflyState.JAR; alpha = 0f }
        shown = i + 1
        onShownChanged?.invoke(shown)
    }

    private fun startRelease(i: Int) {
        releaseJar = i; left[i] = 0; arrived[i] = 0
        running = true; committed = false; aborted = false
        openAt[i] = clock + 400.0; awake = true
        for (k in 0 until 3) flies[i * 3 + k].apply { state = FireflyState.WAIT; goAt = openAt[i] + 280.0 + k * 170.0 }
    }

    private fun closeJar(i: Int) {
        openAt[i] = 0.0; lidTarget[i] = 0f; fillTarget[i] = 0f
        shown = i
        onShownChanged?.invoke(shown)
    }

    /** Stopped / failed: fireflies go back into the jar, the book (if it already closed) re-opens. */
    private fun abort() {
        val j = releaseJar
        running = false; committed = false; awake = false; closeAt = -1.0
        if (j != -1) {
            fillTarget[j] = 1f; lidTarget[j] = 0f; openAt[j] = 0.0
            for (k in 0 until 3) flies[j * 3 + k].apply { state = FireflyState.JAR; alpha = 0f }
            shown = j + 1
            onShownChanged?.invoke(shown)
        }
        if (bookPhase == 1 || bookPhase == 2) {
            aborted = true; bookPhase = 3; bookT0 = clock
        } else {
            releaseJar = -1
        }
    }

    private fun startIn(f: Firefly) {
        f.state = FireflyState.IN; f.t0 = clock; f.duration = if (reduce) 350f else rnd(900f, 1100f)
        f.ax = f.x; f.ay = f.y; f.bx = 170f + rnd(-18f, 18f); f.by = (BOOK_Y - 30f) + rnd(-6f, 6f)
        f.cx = (f.ax + f.bx) / 2f + (if (f.ax < 170f) -1f else 1f) * rnd(30f, 80f)
        f.cy = (f.ay + f.by) / 2f + rnd(-30f, 10f)
    }

    private fun newWaypoints(f: Firefly) {
        f.seg = 0
        for (n in 0 until 2) { f.wx[n] = rnd(24f, 316f); f.wy[n] = rnd(14f, 150f) }
    }

    private fun updateFly(f: Firefly, dt: Float) {
        val j = f.jar
        val drift = if (reduce) 0f else if (calm) 0.35f else 1f
        val blink = if (reduce) 0f else if (calm) 0.5f else if (working) 1.6f else 1f
        f.p1 += dt * 0.0012f * drift; f.p2 += dt * 0.0009f * drift; f.pb += dt * 0.0028f * blink
        when (f.state) {
            FireflyState.GONE -> return
            FireflyState.JAR, FireflyState.WAIT -> {
                f.x = JAR_X[j] + f.homeX + sin(f.p1 + f.phase) * 6f
                f.y = BODY_Y + f.homeY + cos(f.p2 + f.phase * 1.7f) * 4.5f
                f.alpha = fill[j] * (if (reduce) 0.95f else 0.6f + 0.4f * sin(f.pb + f.phase))
                f.scale = 1f
                if (f.state == FireflyState.WAIT && clock >= f.goAt) {
                    f.state = FireflyState.OUT; f.t0 = clock; f.duration = 450f
                    f.ax = f.x; f.ay = f.y; f.bx = JAR_X[j] + rnd(-4f, 4f); f.by = BODY_Y - 18f
                }
            }
            FireflyState.OUT -> {
                val u = ((clock - f.t0) / f.duration).toFloat().coerceIn(0f, 1f); val e = ease(u)
                f.x = mix(f.ax, f.bx, e); f.y = mix(f.ay, f.by, e); f.alpha = 1f; f.scale = 1f
                if (u >= 1f) {
                    left[j]++
                    if (left[j] == 3) closeJar(j)
                    if (reduce) {
                        f.state = FireflyState.HOLD
                    } else {
                        f.state = FireflyState.ROAM
                        newWaypoints(f)
                        f.ax = f.x; f.ay = f.y; f.t0 = clock; f.duration = rnd(650f, 900f)
                    }
                }
            }
            FireflyState.ROAM -> {
                // Wanders until the transcript is saved and the summary has arrived (committed).
                val u = ((clock - f.t0) / f.duration).toFloat().coerceIn(0f, 1f); val e = ease(u)
                val t = clock.toFloat()
                f.x = mix(f.ax, f.wx[f.seg], e) + sin(t * 0.008f + f.phase) * 3f
                f.y = mix(f.ay, f.wy[f.seg], e) + cos(t * 0.007f + f.phase) * 3f
                f.alpha = 1f; f.scale = 1f
                if (u >= 1f) {
                    f.ax = f.wx[f.seg]; f.ay = f.wy[f.seg]; f.seg++; f.t0 = clock; f.duration = rnd(650f, 900f)
                    if (committed) startIn(f)
                    else if (f.seg >= 2) newWaypoints(f)
                }
            }
            FireflyState.HOLD -> {
                f.alpha = if (reduce) 1f else 0.6f + 0.4f * sin(f.pb + f.phase)
                f.scale = 1f
                if (committed) startIn(f)
            }
            FireflyState.IN -> {
                val u = ((clock - f.t0) / f.duration).toFloat().coerceIn(0f, 1f); val e = ease(u); val m = 1f - e
                f.x = m * m * f.ax + 2f * m * e * f.cx + e * e * f.bx
                f.y = m * m * f.ay + 2f * m * e * f.cy + e * e * f.by
                f.scale = 1f - 0.4f * u; f.alpha = if (u > 0.85f) (1f - u) / 0.15f else 1f
                if (u >= 1f) {
                    f.state = FireflyState.GONE
                    arrived[j]++; glowFlash = min(1f, glowFlash + 0.3f)
                    if (arrived[j] == 3 && j == releaseJar) { awake = false; closeAt = clock + 250.0 }
                }
            }
        }
    }

    private fun updateBook(dt: Float) {
        if (closeAt >= 0.0 && clock >= closeAt) { closeAt = -1.0; bookPhase = 1; bookT0 = clock; kick = 9f }
        when (bookPhase) {
            1 -> {
                val u = ((clock - bookT0) / 650.0).toFloat().coerceIn(0f, 1f); val e = ease(u)
                th = mix(TH_OPEN, TH_SHUT, e); tilt = mix(0f, TILT_SHUT, e); hazeTarget = 1f
                if (u >= 1f) { bookPhase = 2; bookT0 = clock }
            }
            2 -> {
                // Shut and glowing until the summary is saved and the pending row is removed (stage DONE).
                val elapsed = (clock - bookT0).toFloat()
                th = TH_SHUT; tilt = TILT_SHUT; hazeTarget = 1f
                pulse = 0.5f + 0.5f * sin(elapsed * 0.004f)
                if (stage == ProcessStage.DONE && elapsed >= 800f) { bookPhase = 3; bookT0 = clock }
            }
            3 -> {
                val u = ((clock - bookT0) / 700.0).toFloat().coerceIn(0f, 1f); val e = ease(u)
                th = mix(TH_SHUT, TH_OPEN, e); tilt = mix(TILT_SHUT, 0f, e); hazeTarget = 0f; pulse = 0f
                if (u >= 1f) {
                    bookPhase = 0; th = TH_OPEN; tilt = 0f
                    releaseJar = -1; running = false; committed = false
                    if (aborted) aborted = false else onReleaseFinished?.invoke()
                }
            }
        }
        hazeV = damp(hazeV, hazeTarget, 1f - exp(-dt / 260f))
        awakeT = damp(awakeT, if (awake) 1f else 0f, 1f - exp(-dt / 200f))
        glowFlash = max(0f, glowFlash - dt * 0.0005f)
        kick = damp(kick, 0f, 1f - exp(-dt / 380f))
        val t = clock.toFloat()
        sway = if (reduce) 0f else sin(t * 0.0016f) * 2.2f + kick * cos(t * 0.012f)
        if (hazeV > 0.02f) {
            for (i in 0 until 6) {
                val s = specks[i]
                val swing = if (reduce) 0f else 1f
                speckX[i] = s[0] + sin(t * 0.0009f + s[2]) * 5f * swing
                speckY[i] = s[1] + cos(t * 0.0011f + s[2]) * 4f * swing
                speckA[i] = hazeV * (if (reduce) 0.9f else 0.6f + 0.4f * sin(t * 0.003f + s[2]))
            }
        }
    }
}

// ── Drawing ──────────────────────────────────────────────────────────────────────────────────

private fun DrawScope.drawScene(a: ShelfAnimator, p: ShelfPalette, s: SceneStyle) {
    val u = s.u
    drawRoundRect(p.dark, Offset(2f * u, SHELF_Y * u), Size(336f * u, 11f * u), CornerRadius(5.5f * u))
    drawRoundRect(p.shelfBase, Offset(10f * u, (SHELF_Y + 13f) * u), Size(320f * u, 5f * u), CornerRadius(2.5f * u))

    for (i in 0 until JARS) drawJar(a, p, s, i)
    drawBook(a, p, u)
    for (f in a.flies) {
        if (f.state == FireflyState.GONE || f.alpha <= 0.02f) continue
        val c = Offset(f.x * u, f.y * u)
        // Two soft rings and a core: no blur, no gradients, cheap on old GPUs.
        drawCircle(p.glow.copy(alpha = 0.16f * f.alpha), 9f * u * f.scale, c)
        drawCircle(p.glow.copy(alpha = 0.32f * f.alpha), 5.5f * u * f.scale, c)
        drawCircle(p.fireflyCore.copy(alpha = f.alpha), 3f * u * f.scale, c)
    }
}

private fun DrawScope.drawJar(a: ShelfAnimator, p: ShelfPalette, s: SceneStyle, i: Int) {
    val u = s.u
    val cx = JAR_X[i] * u
    val full = a.fill[i]
    val empty = 1f - full
    val topLeft = Offset(cx - (JAR_W / 2f) * u, BODY_Y * u)
    val size = Size(JAR_W * u, BODY_H * u)
    val radius = CornerRadius(13f * u)
    if (empty > 0.01f) drawRoundRect(p.dash.copy(alpha = empty), topLeft, size, radius, style = s.dashStroke)
    if (full > 0.01f) {
        drawRoundRect(p.jarFill.copy(alpha = full), topLeft, size, radius)
        drawRoundRect(p.dark.copy(alpha = full), topLeft, size, radius, style = s.jarStroke)
    }
    val l = a.lid[i]
    val canvas = drawContext.canvas
    canvas.save()
    canvas.translate(cx + 12f * u * l, (LID_Y + 5f) * u - 20f * u * l)
    canvas.rotate(30f * l)
    val lidTopLeft = Offset(-(LID_W / 2f) * u, -5f * u)
    val lidSize = Size(LID_W * u, 10f * u)
    val lidRadius = CornerRadius(5f * u)
    if (empty > 0.01f) drawRoundRect(p.lidEmpty.copy(alpha = empty), lidTopLeft, lidSize, lidRadius)
    if (full > 0.01f) drawRoundRect(p.dark.copy(alpha = full), lidTopLeft, lidSize, lidRadius)
    canvas.restore()
}

private fun DrawScope.drawHalf(p: ShelfPalette, cover: Color) {
    drawRoundRect(cover, Offset(-21f, -120f), Size(7f, 120f), CornerRadius(3.5f))
    drawRect(p.page, Offset(-14f, -113f), Size(14f, 113f))
    drawRect(p.dark, Offset(-14f, -113f), Size(14f, 113f), style = StrokePage)
    drawLine(p.pageLine, Offset(-9.5f, -106f), Offset(-9.5f, -6f), 1.2f)
    drawLine(p.pageLine, Offset(-5f, -106f), Offset(-5f, -6f), 1.2f)
}

// The book is drawn in its own units (origin at the spine, 0.55 scale) so it always keeps its shape.
private fun DrawScope.drawBook(a: ShelfAnimator, p: ShelfPalette, u: Float) {
    val canvas = drawContext.canvas
    canvas.save()
    canvas.translate(170f * u, BOOK_Y * u)
    canvas.scale(BOOK_SCALE * u, BOOK_SCALE * u)

    // Haze: stacked translucent circles, brighter toward the middle.
    val base = a.hazeBase
    if (base > 0.01f) {
        val r = 175f * (1f + 0.12f * a.pulse)
        val c = Offset(0f, -60f)
        drawCircle(p.glow.copy(alpha = 0.07f * base), r, c)
        drawCircle(p.glow.copy(alpha = 0.10f * base), r * 0.8f, c)
        drawCircle(p.glow.copy(alpha = 0.14f * base), r * 0.6f, c)
        drawCircle(p.glow.copy(alpha = 0.20f * base), r * 0.4f, c)
    }
    if (a.hazeV > 0.02f) {
        for (i in 0 until 6) {
            val c = Offset(a.speckX[i], a.speckY[i])
            drawCircle(p.glow.copy(alpha = 0.25f * a.speckA[i]), 9f, c)
            drawCircle(p.fireflyCore.copy(alpha = a.speckA[i]), 2.4f, c)
        }
    }

    // Book body: both halves swing about the spine like clock hands; the whole book leans when shut.
    canvas.save()
    canvas.rotate(a.tilt)
    val rad = a.th * PI.toFloat() / 180f
    val x1 = 21f * cos(rad)
    val y1 = 21f * sin(rad)
    a.capPath.reset()
    a.capPath.moveTo(0f, -2f); a.capPath.lineTo(-x1, y1)
    a.capPath.quadraticTo(0f, y1 + 18f, x1, y1); a.capPath.close()
    drawPath(a.capPath, p.page)
    drawPath(a.capPath, p.dark, style = StrokeCap2)
    for (n in 0 until 2) {   // exposed folds at the spine
        val k = if (n == 0) 0.72f else 0.46f
        val bulge = if (n == 0) 12f else 8f
        a.arcPath.reset()
        a.arcPath.moveTo(-x1 * k, y1 * k); a.arcPath.quadraticTo(0f, y1 * k + bulge, x1 * k, y1 * k)
        drawPath(a.arcPath, p.pageLine, style = StrokeArc)
    }
    a.arcPath.reset()    // one running stitch of thread
    a.arcPath.moveTo(-x1 * 0.86f, y1 * 0.86f); a.arcPath.quadraticTo(0f, y1 * 0.86f + 15f, x1 * 0.86f, y1 * 0.86f)
    drawPath(a.arcPath, p.thread, style = StrokeThread)

    canvas.save(); canvas.rotate(-a.th); drawHalf(p, p.coverLeft); canvas.restore()
    canvas.save(); canvas.scale(-1f, 1f); canvas.rotate(-a.th); drawHalf(p, p.coverRight); canvas.restore()
    canvas.restore()

    // Bookmark string: always hangs straight down and swings a little when the book snaps shut.
    canvas.save()
    canvas.translate(0f, 8f); canvas.rotate(a.sway)
    a.arcPath.reset()
    a.arcPath.moveTo(0f, 0f); a.arcPath.cubicTo(4f, 22f, -3f, 44f, 1f, 70f)
    drawPath(a.arcPath, p.thread, style = StrokeString)
    drawCircle(p.glow, 3.6f, Offset(1f, 72f))
    drawLine(p.glow, Offset(-1f, 76f), Offset(-4f, 92f), 2.4f, StrokeCap.Round)
    drawLine(p.glow, Offset(1f, 76f), Offset(1f, 94f), 2.4f, StrokeCap.Round)
    drawLine(p.glow, Offset(3f, 76f), Offset(6f, 92f), 2.4f, StrokeCap.Round)
    canvas.restore()

    canvas.restore()
}

// ── Preview ──────────────────────────────────────────────────────────────────────────────────

@Preview(showBackground = true, widthDp = 360, heightDp = 740)
@Composable
private fun MemoriesPreview() {
    com.example.evoke.ui.theme.GreenTheme {
        MemoriesContent(
            state = MemoriesUiState(pendingCount = 3),
            isOnline = true,
            onBack = {}, onClearShelf = {},
        )
    }
}