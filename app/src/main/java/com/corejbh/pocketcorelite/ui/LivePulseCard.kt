package com.corejbh.pocketcorelite.ui

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.SizeTransform
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.LifecycleResumeEffect
import com.corejbh.pocketcorelite.core.LiteColors
import com.corejbh.pocketcorelite.node.LivePulse
import com.corejbh.pocketcorelite.node.PeerPulse
import com.corejbh.pocketcorelite.node.PulseDirection
import com.corejbh.pocketcorelite.node.PulseEvent
import com.corejbh.pocketcorelite.node.PulseKind
import com.corejbh.pocketcorelite.node.PulseText
import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.sin

/** How long a peer's dot and numbers stay lit after the last packet. */
private const val ACTIVITY_WINDOW_MS = 1_600L

/** The pulse card draws this many lines; the engine keeps a couple more. */
private const val SHOWN_EVENTS = 4

/** How long a figure takes to travel from its old value to the new one. */
private const val RATE_TWEEN_MS = 520

/** How long a new log line takes to push the column down. */
private const val LOG_SLIDE_MS = 240

/** How long a log line takes to appear or leave. */
private const val LOG_FADE_MS = 180

/** The gap between two log lines; also the step the column moves by. */
private val LOG_LINE_GAP = 4.dp

/** A frame longer than this is a pause, not a frame: do not integrate across it. */
private const val MAX_FRAME_MS = 64f

/** The longest a drawn frame may be followed by one, while the thermal guard throttles. */
private const val THERMAL_FRAME_NANOS = 33_000_000L

/**
 * The sea's frame loop, as state.
 *
 * The thermal guard keeps every third frame, holding the water at 30 fps. A
 * frame it skips is still a frame of the loop: it says "not yet", never "stop"
 * - which is why the skip has to return true. Returning the advance's own
 * "settled" answer there would end the loop and freeze the sea flat.
 */
internal class SeaFrames {
    /** No frame drawn yet; the first one always is. */
    private var lastDrawNanos = -1L

    /**
     * One frame: draws it when the guard allows, and answers whether the loop
     * keeps running. [advance] moves the water and says whether it is settled.
     */
    fun step(reducedMotion: Boolean, frameNanos: Long, advance: () -> Boolean): Boolean {
        val due = !reducedMotion || lastDrawNanos < 0L || frameNanos - lastDrawNanos >= THERMAL_FRAME_NANOS
        if (!due) return true
        lastDrawNanos = frameNanos
        return advance()
    }
}

/**
 * `LIVE NODE PULSE`: this node's P2P traffic, one sample a second, and the
 * messages bitcoind logged for it.
 *
 * The card sits between the START / STOP buttons and the peer card because it
 * answers the question those two raise: the node is up - is it doing anything?
 * Every figure comes from the daemon (getnettotals, getpeerinfo, debug.log);
 * nothing here is a placeholder, so an idle node shows an empty log and a flat
 * line rather than an animation.
 */
@Composable
fun LivePulseCard(
    pulse: LivePulse,
    running: Boolean,
    reducedMotion: Boolean = false,
    idleNote: String = "Start the node to see live traffic."
) {
    CardBox {
        Row(verticalAlignment = Alignment.CenterVertically) {
            SectionLabel("Live node pulse", Modifier.weight(1f))
            Text(
                text = "P2P THROUGHPUT",
                color = PocketColors.Faint,
                fontSize = 8.sp,
                fontWeight = FontWeight.SemiBold,
                letterSpacing = 1.sp
            )
        }
        SpacerH(10)
        // The figures ease between samples for the same reason the line slides:
        // a number that is replaced once a second reads as a counter, not as a
        // measurement of something continuous.
        val inBps by animateFloatAsState(
            targetValue = pulse.inBps.toFloat(),
            animationSpec = tween(RATE_TWEEN_MS),
            label = "pulse-in"
        )
        val outBps by animateFloatAsState(
            targetValue = pulse.outBps.toFloat(),
            animationSpec = tween(RATE_TWEEN_MS),
            label = "pulse-out"
        )
        val txPerSecond by animateFloatAsState(
            targetValue = pulse.txPerSecond.toFloat(),
            animationSpec = tween(RATE_TWEEN_MS),
            label = "pulse-tx"
        )
        Row(verticalAlignment = Alignment.CenterVertically) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    text = "IN",
                    color = PocketColors.Accent,
                    fontSize = 9.sp,
                    fontWeight = FontWeight.SemiBold,
                    letterSpacing = 1.sp
                )
                Spacer(Modifier.width(5.dp))
                Text(
                    text = formatRate(inBps.toDouble()),
                    color = PocketColors.Text,
                    fontSize = 10.sp,
                    fontFamily = Mono,
                    maxLines = 1
                )
                Text(
                    text = "  \u00b7  ",
                    color = PocketColors.Faint,
                    fontSize = 10.sp
                )
                Text(
                    text = "OUT",
                    color = PocketColors.Accent,
                    fontSize = 9.sp,
                    fontWeight = FontWeight.SemiBold,
                    letterSpacing = 1.sp
                )
                Spacer(Modifier.width(5.dp))
                Text(
                    text = formatRate(outBps.toDouble()),
                    color = PocketColors.Text,
                    fontSize = 10.sp,
                    fontFamily = Mono,
                    maxLines = 1
                )
            }
            Spacer(Modifier.weight(1f))
            Column(horizontalAlignment = Alignment.End) {
                Text(
                    text = "TX RATE",
                    color = PocketColors.Faint,
                    fontSize = 8.sp,
                    fontWeight = FontWeight.SemiBold,
                    letterSpacing = 1.sp
                )
                SpacerH(2)
                Text(
                    text = "${formatTxRate(txPerSecond.toDouble())} TX/s",
                    color = PocketColors.Text,
                    fontSize = 10.sp,
                    fontFamily = Mono,
                    maxLines = 1
                )
            }
        }
        SpacerH(10)
        SeaWave(pulse, running, reducedMotion)
        SpacerH(10)
        PulseLog(pulse.events.take(SHOWN_EVENTS), running, idleNote)
    }
}

/** How tall the water is inside the pulse card. */
private val SEA_HEIGHT = 76.dp

/** Where the still surface sits in that band, before the wave moves it. */
private const val SEA_BASE = 0.42f

/** How many points the surface is built from: one every few pixels. */
private const val SEA_STEPS = 120

/** Two pi, so the wave numbers below read as "cycles across the card". */
private const val TWO_PI = 6.2831855f

/** How much the water moves when nothing is being transferred, while running. */
private const val SEA_BREATH = 0.045f

/** The extra movement a window of full traffic adds. */
private const val SEA_TRAFFIC = 0.30f

/** The lift a freshly accepted block adds for the life of its swell. */
private const val SEA_IMPULSE = 0.15f

/** The movement a stopped node keeps, frozen: still water, not a dead line. */
private const val SEA_STILL = 0.022f

/** The surface never takes more than this share of the band. */
private const val SEA_CEILING = 0.42f

/** Time constant of the surface easing to a new height, in milliseconds. */
private const val SEA_EASE_MS = 420f

/** Phase speed in radians a second: calm water while idle, quicker when busy. */
private const val SEA_SPEED_IDLE = 0.55f
private const val SEA_SPEED_BUSY = 1.60f

/**
 * `LIVE NODE PULSE`'s water: the node's traffic drawn as open water across the
 * whole card, not as a chart of the last minute.
 *
 * The card used to plot one point per second left to right, so a node that had
 * just started drew a flat line stuck to the left floor and a burst drew a
 * spike, and the right half of the card was always empty. This is a continuous
 * surface instead: one smooth curve built from three sines that spans the card
 * edge to edge, and the measured traffic decides how far it moves and how fast,
 * never where it is.
 *
 *  - The three waves (`sin(2pi t * 1.15 + phase)` plus two smaller ones at other
 *    multiples) are a picture, not a measurement. They carry no figure and claim
 *    no rate; that is what the IN/OUT numbers above them are for.
 *  - [seaEnergy] turns the measured series into one number between 0 and 1: the
 *    same `log1p` compression and asymmetric EMA the old curve used, divided by
 *    the window's own peak. A quiet minute is 0, a 2 MB/s block download is near
 *    1, and no reading of the series can put the surface outside the band.
 *  - [seaAmplitude] is how far the surface may move: a 3-5% breath while the
 *    node runs even at zero traffic, up to ~35% at a full window, plus a swell
 *    for a block this node actually accepted, which decays in 2.6 seconds.
 *  - A stopped node keeps a small frozen ripple and no phase advance at all: the
 *    water stops moving the moment the daemon does, and the card stops asking
 *    for frames.
 *
 * The fill fades out of the crest into the card with no band, no baseline and no
 * hairline under it; only the crest itself is lit. The frame loop follows the
 * card's visibility through [LifecycleResumeEffect] and stops as soon as the tab
 * is gone or the app is behind the home button. Under the thermal guard it runs
 * at 30 fps instead of 60, and every path is remembered, so a long sync does not
 * allocate its way through the battery.
 */
@Composable
private fun SeaWave(pulse: LivePulse, running: Boolean, reducedMotion: Boolean) {
    val motion = remember { SeaMotion() }
    val surface = remember { Path() }
    val fill = remember { Path() }
    val density = LocalDensity.current
    val stroke = remember(density) {
        Stroke(
            width = with(density) { 1.dp.toPx() },
            cap = StrokeCap.Round,
            join = StrokeJoin.Round
        )
    }
    val glow = remember(density) {
        Stroke(
            width = with(density) { 3.dp.toPx() },
            cap = StrokeCap.Round,
            join = StrokeJoin.Round
        )
    }

    // The card's own visibility: the tab leaving and the app going to the
    // background both stop the frame loop, whatever the node is sampling.
    var visible by remember { mutableStateOf(true) }
    LifecycleResumeEffect(Unit) {
        visible = true
        onPauseOrDispose { visible = false }
    }

    // A block this node accepted lifts the sea. Keyed on the block's hash, so
    // re-composition does not restart it and a second block restarts it.
    val impulse = remember { Animatable(0f) }
    val newestBlock = remember(pulse.events) {
        pulse.events.firstOrNull {
            it.kind == PulseKind.BLOCK && it.direction == PulseDirection.ACCEPTED
        }?.hash
    }
    LaunchedEffect(newestBlock) {
        if (newestBlock != null) {
            impulse.snapTo(1f)
            impulse.animateTo(0f, tween(durationMillis = 2_600, easing = LinearEasing))
        }
    }

    val energy = remember(pulse.samples, pulse.scale) { seaEnergy(pulse.samples, pulse.scale) }

    LaunchedEffect(pulse.updatedAt, visible, running, reducedMotion) {
        if (!visible) return@LaunchedEffect
        motion.bind(energy, running)
        var previousFrame = 0L
        val frames = SeaFrames()
        while (true) {
            var animating = false
            withFrameNanos { frameNanos ->
                val step = if (previousFrame == 0L) 0f else (frameNanos - previousFrame) / 1_000_000f
                previousFrame = frameNanos
                // 30 fps while the thermal guard is working: a third of the
                // frames for water nobody is measuring. The skipped frame keeps
                // the loop alive, or the sea would freeze instead of slow.
                animating = frames.step(reducedMotion, frameNanos) {
                    motion.advance(step.coerceIn(0f, MAX_FRAME_MS), impulse.value)
                }
            }
            if (!animating) return@LaunchedEffect
        }
    }

    // The motion's amplitude and phase are snapshot state, and this draw reads
    // both: that is how a frame of the loop reaches the screen, and it is why
    // the loop needs no clock of its own.
    Canvas(
        Modifier
            .fillMaxWidth()
            .height(SEA_HEIGHT)
    ) {
        val width = size.width
        val height = size.height
        if (width <= 0f || height <= 0f) return@Canvas
        val amplitude = height * motion.amplitude
        val base = height * SEA_BASE
        val crestTop = (base - amplitude).coerceAtLeast(0f)

        surface.rewind()
        fill.rewind()
        for (step in 0..SEA_STEPS) {
            val x = width * step / SEA_STEPS
            val y = seaSurfaceY(x, width, base, amplitude, motion.phase)
            if (step == 0) {
                surface.moveTo(x, y)
                fill.moveTo(x, y)
            } else {
                surface.lineTo(x, y)
                fill.lineTo(x, y)
            }
        }
        fill.lineTo(width, height)
        fill.lineTo(0f, height)
        fill.close()

        // The water itself: brightest at the crest, gone before the floor, so
        // there is no band to end and no line to sit on.
        drawPath(path = fill, brush = PocketGradients.sea(crestTop, height))
        // And its lit surface: one hairline along the top of the water.
        drawPath(path = surface, brush = PocketGradients.crest, style = stroke)
        if (impulse.value > 0.01f) {
            drawPath(
                path = surface,
                color = Color(LiteColors.SEA_SWELL).copy(alpha = 0.30f * impulse.value),
                style = glow
            )
        }
    }
}

/**
 * The height of the surface at [x], in the same pixels as [base].
 *
 * Three sines of different lengths and phases, weighted so the sum can never
 * exceed [amplitude]. It is a shape, not a reading: [amplitude] is the only
 * thing the node moves, which is why the drawing cannot imply a rate the card
 * did not measure.
 */
internal fun seaSurfaceY(
    x: Float,
    width: Float,
    base: Float,
    amplitude: Float,
    phase: Float
): Float {
    if (width <= 0f) return base
    val t = x / width
    val wave = sin(t * TWO_PI * 1.15f + phase) * 0.55f +
        sin(t * TWO_PI * 2.35f - phase * 1.35f + 1.7f) * 0.28f +
        sin(t * TWO_PI * 4.10f + phase * 1.80f + 0.6f) * 0.17f
    return base - wave * amplitude
}

/**
 * How much of the window's peak the node is moving right now, from 0 to 1.
 *
 * The series is the one the old curve drew: each sample compressed with `log1p`
 * and smoothed with the asymmetric EMA of [waveSamples], then read as a share of
 * [waveScale] of the window's own peak. An idle window is 0 and a window whose
 * newest second is its busiest is 1, whatever the absolute rate - the surface
 * says "more than usual lately", which is all a height can honestly say.
 */
internal fun seaEnergy(values: List<Double>, scale: Double): Float {
    val smoothed = waveSamples(values)
    val peak = waveScale(scale)
    if (smoothed.isEmpty() || peak <= 0.0) return 0f
    val share = smoothed.last().coerceAtLeast(0.0) / peak
    return share.toFloat().coerceIn(0f, 1f)
}

/**
 * How far the surface may move, as a share of the water band.
 *
 * A running node keeps a 3-5% breath at zero traffic so the card still reads as
 * live, a full window adds up to [SEA_TRAFFIC], and a block this node accepted
 * adds [SEA_IMPULSE] for as long as its swell lasts. A stopped node keeps
 * [SEA_STILL] and nothing else: traffic that is no longer happening cannot make
 * the water rise.
 */
internal fun seaAmplitude(running: Boolean, energy: Float, impulse: Float): Float {
    if (!running) return SEA_STILL
    val lifted = SEA_BREATH +
        SEA_TRAFFIC * energy.coerceIn(0f, 1f) +
        SEA_IMPULSE * impulse.coerceIn(0f, 1f)
    return lifted.coerceAtMost(SEA_CEILING)
}

/**
 * The samples the surface reads: each byte rate compressed with `log1p` and
 * smoothed with an asymmetric EMA.
 *
 * Compression keeps a 2 MB/s block download from pressing every other second of
 * the minute onto the floor, and the asymmetric weights are the shape of water:
 * a rise is followed at 0.55 and a fall at 0.14, so a burst becomes a swell that
 * slides away instead of a mirrored spike. Both are a reading of the measured
 * series, not a replacement for it - an idle node is still flat at zero.
 */
internal fun waveSamples(values: List<Double>): List<Double> {
    if (values.isEmpty()) return values
    val out = ArrayList<Double>(values.size)
    var ema = compressRate(values.first())
    for (value in values) {
        val compressed = compressRate(value)
        val weight = if (compressed > ema) WAVE_ATTACK else WAVE_RELEASE
        ema += weight * (compressed - ema)
        out += ema
    }
    return out
}

/** The compressed axis top, so both sides of the curve are in the same space. */
internal fun waveScale(scale: Double): Double =
    compressRate(scale.coerceAtLeast(LivePulse.MIN_SCALE))

/** Share of a new reading the surface takes on when it rises. */
private const val WAVE_ATTACK = 0.55

/** Share of a new reading the surface takes on when it falls. */
private const val WAVE_RELEASE = 0.14

/**
 * The two numbers the surface keeps between frames: how far it moves, and where
 * its phase is. The targets they ease toward are plain fields, set once per
 * sample.
 */
private class SeaMotion {
    /**
     * Share of the band the surface may move by, eased toward its target.
     *
     * Both figures are snapshot state rather than plain fields: the draw reads
     * them, so writing one is what invalidates the canvas for the next frame.
     * They are read nowhere in the layout, so a frame repaints the water without
     * recomposing the card around it.
     */
    var amplitude by mutableFloatStateOf(0f)
        private set

    /** Position of the wave, in radians; never wraps, so the shape is seamless. */
    var phase by mutableFloatStateOf(0f)
        private set

    private var targetAmplitude = 0f
    private var speed = 0f

    /** Takes the new targets from the latest sample; the surface eases to them. */
    fun bind(energy: Float, running: Boolean) {
        targetAmplitude = seaAmplitude(running, energy, 0f)
        speed = if (running) SEA_SPEED_IDLE + (SEA_SPEED_BUSY - SEA_SPEED_IDLE) * energy else 0f
    }

    /**
     * Moves the surface by one frame; true while it is still moving.
     *
     * [impulse] is the accepted-block swell, which is added on top of the
     * target rather than folded into it so a block lifts the water even when the
     * window's traffic is quiet.
     */
    fun advance(frameMillis: Float, impulse: Float): Boolean {
        val target = (targetAmplitude + SEA_IMPULSE * impulse.coerceIn(0f, 1f))
            .coerceAtMost(SEA_CEILING)
        if (frameMillis <= 0f) return true
        val eased = 1f - exp(-frameMillis / SEA_EASE_MS)
        amplitude += (target - amplitude) * eased
        phase += (frameMillis / 1_000f) * speed
        return speed > 0f || impulse > 0.01f || abs(target - amplitude) > 0.002f
    }
}

/**
 * The four newest lines, as a feed rather than a list.
 *
 * A new line arrives at the top and the column moves down by one row while the
 * oldest fades out at the bottom: what a log does at a speed the eye can follow,
 * instead of four rows of text replaced once a second.
 */
@Composable
private fun PulseLog(events: List<PulseEvent>, running: Boolean, idleNote: String) {
    if (events.isEmpty()) {
        Muted(
            if (running) "Waiting for the next P2P message." else idleNote,
            color = PocketColors.Faint
        )
        return
    }
    val density = LocalDensity.current
    var rowHeight by remember { mutableIntStateOf(0) }
    AnimatedContent(
        targetState = events,
        transitionSpec = {
            // The new list is the old one with a line on top, so sliding it in
            // from above while the old one slides away leaves the three shared
            // lines exactly where they were and only the ends move.
            (
                slideInVertically(tween(LOG_SLIDE_MS)) { -rowHeight } +
                    fadeIn(tween(LOG_FADE_MS))
            ).togetherWith(
                slideOutVertically(tween(LOG_SLIDE_MS)) { rowHeight } +
                    fadeOut(tween(LOG_FADE_MS))
            ).using(SizeTransform(clip = true))
        },
        label = "pulse-log"
    ) { shown ->
        Column(verticalArrangement = Arrangement.spacedBy(LOG_LINE_GAP)) {
            shown.forEach { event ->
                PulseLogRow(
                    event = event,
                    modifier = Modifier.onGloballyPositioned { placed ->
                        val gap = with(density) { LOG_LINE_GAP.roundToPx() }
                        val measured = placed.size.height + gap
                        if (measured != rowHeight) rowHeight = measured
                    }
                )
            }
        }
    }
    SpacerH(8)
    Muted(
        "Each line is a message bitcoind actually sent or received while this card was open " +
            "(debug.log, net + mempool logging); the time is that peer's measured round trip.",
        color = PocketColors.Faint,
        size = 8
    )
}

/** One message line: the mark coloured by direction, the rest in muted mono. */
@Composable
private fun PulseLogRow(event: PulseEvent, modifier: Modifier = Modifier) {
    val markColor = when (event.direction) {
        PulseDirection.ACCEPTED -> PocketColors.Running
        PulseDirection.IN, PulseDirection.ROUND_TRIP -> PocketColors.Accent
        PulseDirection.OUT -> PocketColors.Faint
    }
    Row(modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Text(
            text = PulseText.mark(event),
            color = markColor,
            fontSize = 9.sp,
            fontFamily = Mono,
            fontWeight = FontWeight.SemiBold
        )
        Spacer(Modifier.width(6.dp))
        Text(
            text = PulseText.body(event),
            color = if (event.direction == PulseDirection.ACCEPTED) PocketColors.Text else PocketColors.Muted,
            fontSize = 9.sp,
            fontFamily = Mono,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )
    }
}

/**
 * A peer's live numbers, left of its `IN`/`OUT` mark: what it is sending this
 * phone and what the phone is sending it, with a dot that lights while it is
 * moving something.
 *
 * [now] is the pulse's own clock (monotonic), so the dot goes out by itself if
 * the sampler stops: a figure that stays lit after the node died would be the
 * one thing this card must not do.
 */
@Composable
internal fun PeerPulseCell(peer: PeerPulse?, now: Long) {
    val active = peer != null && peer.lastActivityAt > 0L &&
        now - peer.lastActivityAt in 0..ACTIVITY_WINDOW_MS
    val glow by animateFloatAsState(
        targetValue = if (active) 1f else 0f,
        animationSpec = tween(durationMillis = 450),
        label = "peer-pulse"
    )
    val color by animateColorAsState(
        targetValue = lerp(PocketColors.Muted, PocketColors.Text, glow),
        animationSpec = tween(durationMillis = 450),
        label = "peer-pulse-text"
    )
    // The two rates travel to their new values instead of being swapped: a
    // per-peer figure that blinks every second is the same stutter the card's
    // curve just lost.
    val down by animateFloatAsState(
        targetValue = (peer?.inBps ?: 0.0).toFloat(),
        animationSpec = tween(durationMillis = RATE_TWEEN_MS),
        label = "peer-down"
    )
    val up by animateFloatAsState(
        targetValue = (peer?.outBps ?: 0.0).toFloat(),
        animationSpec = tween(durationMillis = RATE_TWEEN_MS),
        label = "peer-up"
    )
    Text(
        text = "\u2193${formatRateShort(down.toDouble())} \u2191${formatRateShort(up.toDouble())}",
        color = color,
        fontSize = 9.sp,
        fontFamily = Mono,
        maxLines = 1
    )
}

/** The dot beside a peer's `IN`/`OUT` mark, lit for a moment after a packet. */
@Composable
internal fun PeerActivityDot(peer: PeerPulse?, now: Long, size: Int = 5) {
    val active = peer != null && peer.lastActivityAt > 0L &&
        now - peer.lastActivityAt in 0..ACTIVITY_WINDOW_MS
    val glow by animateFloatAsState(
        targetValue = if (active) 1f else 0f,
        animationSpec = tween(durationMillis = 450),
        label = "peer-dot"
    )
    Box(
        Modifier
            .size(size.dp)
            .graphicsLayer {
                // A quarter larger while it is lit, so the dot swells into the
                // colour rather than being recoloured in place.
                val grown = 1f + 0.25f * glow
                scaleX = grown
                scaleY = grown
            }
            .clip(CircleShape)
            .background(lerp(PocketColors.Faint.copy(alpha = 0.35f), PocketColors.Running, glow))
    )
}
