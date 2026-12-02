package app.amphora.sdk.internal.session

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.PointerId
import androidx.compose.ui.input.pointer.changedToDownIgnoreConsumed
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.amphora.ui.theme.Amphora
import kotlin.math.abs
import kotlin.math.hypot

/**
 * Layer 2 — On-screen virtual Xbox controller overlay wired to [SessionHost]'s D17
 * virtual gamepad backend. Each control tracks its own pointer ID via [pointerInput]
 * so multi-touch across sticks/buttons works simultaneously while untouched areas
 * pass straight through to the game surface underneath.
 */
@Composable
internal fun VirtualGamepadOverlay(
    onUpdate: (
        buttons: Int,
        lx: Int,
        ly: Int,
        rx: Int,
        ry: Int,
        lt: Int,
        rt: Int,
        hatX: Int,
        hatY: Int,
    ) -> Unit,
) {
    val pad = remember(onUpdate) { VirtualPadState(onUpdate) }
    DisposableEffect(pad) {
        onDispose { pad.reset() }
    }

    Box(
        Modifier
            .fillMaxSize()
            .windowInsetsPadding(WindowInsets.safeDrawing)
            .padding(horizontal = 16.dp, vertical = 12.dp),
    ) {
        // Top-left shoulders: LT / LB (offset below top-left HUD safe area)
        Row(
            modifier = Modifier.align(Alignment.TopStart).padding(top = 42.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            ShoulderButton("LT") { pressed -> pad.setLeftTrigger(pressed) }
            ShoulderButton("LB") { pressed -> pad.setButton(SessionGamepad.BTN_LB, pressed) }
        }

        // Top-right shoulders: RB / RT
        Row(
            modifier = Modifier.align(Alignment.TopEnd).padding(top = 42.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            ShoulderButton("RB") { pressed -> pad.setButton(SessionGamepad.BTN_RB, pressed) }
            ShoulderButton("RT") { pressed -> pad.setRightTrigger(pressed) }
        }

        // Top-center system pills: VIEW / MENU
        Row(
            modifier = Modifier.align(Alignment.TopCenter),
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            CenterPillButton("VIEW") { pressed -> pad.setButton(SessionGamepad.BTN_BACK, pressed) }
            CenterPillButton("MENU") { pressed -> pad.setButton(SessionGamepad.BTN_START, pressed) }
        }

        // Bottom-left cluster: Floating left analog stick + 8-way D-pad
        Row(
            modifier = Modifier.align(Alignment.BottomStart),
            verticalAlignment = Alignment.Bottom,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            VirtualAnalogStick(
                label = "L",
                floating = true,
                onVector = { nx, ny -> pad.setLeftStick(nx, ny) },
            )
            VirtualDpad(
                modifier = Modifier.padding(bottom = 8.dp),
                onDirection = { hx, hy -> pad.setHat(hx, hy) },
            )
        }

        // Bottom-right cluster: Right analog stick + ABXY diamond
        Row(
            modifier = Modifier.align(Alignment.BottomEnd),
            verticalAlignment = Alignment.Bottom,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            VirtualAnalogStick(
                label = "R",
                floating = false,
                modifier = Modifier.padding(bottom = 6.dp),
                size = 120.dp,
                onVector = { nx, ny -> pad.setRightStick(nx, ny) },
            )
            AbxyDiamond(
                onButton = { bit, pressed -> pad.setButton(bit, pressed) },
            )
        }
    }
}

private class VirtualPadState(private val emit: (Int, Int, Int, Int, Int, Int, Int, Int, Int) -> Unit) {
    private var buttonMask = 0
    private var dpadMask = 0
    private var lx = 0
    private var ly = 0
    private var rx = 0
    private var ry = 0
    private var lt = 0
    private var rt = 0
    private var hatX = 0
    private var hatY = 0

    fun setButton(bit: Int, pressed: Boolean) {
        val next = if (pressed) buttonMask or bit else buttonMask and bit.inv()
        if (next == buttonMask) return
        buttonMask = next
        push()
    }

    fun setLeftTrigger(pressed: Boolean) {
        val next = if (pressed) TRIGGER_MAX else 0
        if (next == lt) return
        lt = next
        push()
    }

    fun setRightTrigger(pressed: Boolean) {
        val next = if (pressed) TRIGGER_MAX else 0
        if (next == rt) return
        rt = next
        push()
    }

    fun setLeftStick(nx: Float, ny: Float) {
        val nextX = SessionGamepad.scaleStick(nx, STICK_FLAT, invert = false)
        val nextY = SessionGamepad.scaleStick(ny, STICK_FLAT, invert = true)
        if (nextX == lx && nextY == ly) return
        lx = nextX
        ly = nextY
        push()
    }

    fun setRightStick(nx: Float, ny: Float) {
        val nextX = SessionGamepad.scaleStick(nx, STICK_FLAT, invert = false)
        val nextY = SessionGamepad.scaleStick(ny, STICK_FLAT, invert = true)
        if (nextX == rx && nextY == ry) return
        rx = nextX
        ry = nextY
        push()
    }

    fun setHat(hx: Int, hy: Int) {
        if (hx == hatX && hy == hatY) return
        hatX = hx
        hatY = hy
        dpadMask = SessionGamepad.dpadMaskFromHat(hx, hy)
        push()
    }

    fun reset() {
        buttonMask = 0
        dpadMask = 0
        lx = 0
        ly = 0
        rx = 0
        ry = 0
        lt = 0
        rt = 0
        hatX = 0
        hatY = 0
        push()
    }

    private fun push() {
        emit(buttonMask or dpadMask, lx, ly, rx, ry, lt, rt, hatX, hatY)
    }

    private companion object {
        const val TRIGGER_MAX = 32767
        const val STICK_FLAT = 0.06f
    }
}

@Composable
private fun AbxyDiamond(onButton: (bit: Int, pressed: Boolean) -> Unit, modifier: Modifier = Modifier) {
    val buttonSize = 48.dp
    val clusterSize = 148.dp
    Box(modifier.size(clusterSize)) {
        FaceButton("Y", buttonSize, Modifier.align(Alignment.TopCenter)) { onButton(SessionGamepad.BTN_Y, it) }
        FaceButton("X", buttonSize, Modifier.align(Alignment.CenterStart)) { onButton(SessionGamepad.BTN_X, it) }
        FaceButton("B", buttonSize, Modifier.align(Alignment.CenterEnd)) { onButton(SessionGamepad.BTN_B, it) }
        FaceButton("A", buttonSize, Modifier.align(Alignment.BottomCenter)) { onButton(SessionGamepad.BTN_A, it) }
    }
}

@Composable
private fun FaceButton(label: String, size: Dp, modifier: Modifier = Modifier, onPressed: (Boolean) -> Unit) {
    VirtualPadButton(
        label = label,
        shape = CircleShape,
        modifier = modifier.size(size),
        onPressed = onPressed,
    )
}

@Composable
private fun ShoulderButton(label: String, modifier: Modifier = Modifier, onPressed: (Boolean) -> Unit) {
    VirtualPadButton(
        label = label,
        shape = RoundedCornerShape(10.dp),
        modifier = modifier.size(width = 62.dp, height = 34.dp),
        onPressed = onPressed,
    )
}

@Composable
private fun CenterPillButton(label: String, modifier: Modifier = Modifier, onPressed: (Boolean) -> Unit) {
    VirtualPadButton(
        label = label,
        shape = RoundedCornerShape(50),
        modifier = modifier.size(width = 58.dp, height = 28.dp),
        fontSizeSp = 10f,
        onPressed = onPressed,
    )
}

@Composable
private fun VirtualPadButton(
    label: String,
    shape: Shape,
    modifier: Modifier = Modifier,
    fontSizeSp: Float = 12f,
    onPressed: (Boolean) -> Unit,
) {
    val colors = Amphora.colors
    var pressed by remember { mutableStateOf(false) }

    val fill = if (pressed) colors.accent.copy(alpha = 0.34f) else PAD_SURFACE
    val stroke = if (pressed) colors.accent else PAD_HAIRLINE
    val strokeWidth = if (pressed) 1.5.dp else 1.dp
    val fg = if (pressed) colors.accent else colors.text.copy(alpha = 0.86f)

    val currentOnPressed by rememberUpdatedState(onPressed)

    Box(
        modifier =
        modifier
            .clip(shape)
            .background(fill)
            .border(strokeWidth, stroke, shape)
            .pointerInput(Unit) {
                awaitPointerEventScope {
                    var activeId: PointerId? = null
                    try {
                        while (true) {
                            val event = awaitPointerEvent()
                            if (activeId == null) {
                                val down =
                                    event.changes.firstOrNull {
                                        it.changedToDownIgnoreConsumed() && !it.isConsumed
                                    }
                                if (down != null) {
                                    down.consume()
                                    activeId = down.id
                                    pressed = true
                                    currentOnPressed(true)
                                }
                            } else {
                                val change = event.changes.firstOrNull { it.id == activeId }
                                if (change == null || !change.pressed) {
                                    change?.consume()
                                    activeId = null
                                    pressed = false
                                    currentOnPressed(false)
                                } else {
                                    change.consume()
                                }
                            }
                        }
                    } finally {
                        if (activeId != null || pressed) {
                            pressed = false
                            currentOnPressed(false)
                        }
                    }
                }
            },
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text = label,
            style = Amphora.type.monoSmall.copy(
                fontSize = fontSizeSp.sp,
                fontWeight = FontWeight.SemiBold,
                letterSpacing = 0.06.sp,
            ),
            color = fg,
        )
    }
}

@Composable
private fun VirtualAnalogStick(
    label: String,
    floating: Boolean,
    onVector: (nx: Float, ny: Float) -> Unit,
    modifier: Modifier = Modifier,
    size: Dp = 140.dp,
) {
    val colors = Amphora.colors
    var active by remember { mutableStateOf(false) }
    var originOffset by remember { mutableStateOf(Offset.Zero) }
    var knobOffset by remember { mutableStateOf(Offset.Zero) }
    val currentFloating by rememberUpdatedState(floating)
    val currentOnVector by rememberUpdatedState(onVector)

    Box(
        modifier =
        modifier
            .size(size)
            .pointerInput(Unit) {
                awaitPointerEventScope {
                    var activeId: PointerId? = null
                    var origin = Offset.Zero

                    fun reset() {
                        activeId = null
                        active = false
                        originOffset = Offset.Zero
                        knobOffset = Offset.Zero
                        currentOnVector(0f, 0f)
                    }

                    try {
                        while (true) {
                            val event = awaitPointerEvent()
                            val center = Offset(this.size.width / 2f, this.size.height / 2f)
                            val maxTravel = (this.size.width * 0.30f).coerceAtLeast(1f)
                            val maxFloatShift = if (currentFloating) this.size.width * 0.14f else 0f
                            if (activeId == null) {
                                val down =
                                    event.changes.firstOrNull {
                                        it.changedToDownIgnoreConsumed() && !it.isConsumed
                                    }
                                if (down != null) {
                                    down.consume()
                                    activeId = down.id
                                    active = true
                                    origin =
                                        if (currentFloating) {
                                            val shift = down.position - center
                                            val dist = hypot(shift.x, shift.y)
                                            if (dist > maxFloatShift && dist > 0f) {
                                                center + shift * (maxFloatShift / dist)
                                            } else {
                                                down.position
                                            }
                                        } else {
                                            center
                                        }
                                    originOffset = origin - center
                                    val clamped = clampVector(down.position - origin, maxTravel)
                                    knobOffset = clamped
                                    currentOnVector(clamped.x / maxTravel, clamped.y / maxTravel)
                                }
                            } else {
                                val change = event.changes.firstOrNull { it.id == activeId }
                                if (change == null || !change.pressed) {
                                    change?.consume()
                                    reset()
                                } else {
                                    change.consume()
                                    val clamped = clampVector(change.position - origin, maxTravel)
                                    knobOffset = clamped
                                    currentOnVector(clamped.x / maxTravel, clamped.y / maxTravel)
                                }
                            }
                        }
                    } finally {
                        if (activeId != null || active) reset()
                    }
                }
            },
        contentAlignment = Alignment.Center,
    ) {
        Canvas(Modifier.fillMaxSize()) {
            val baseCenter = Offset(this.size.width / 2f, this.size.height / 2f) + originOffset
            val outerRadius = this.size.minDimension * 0.37f
            val knobRadius = this.size.minDimension * 0.16f

            // Base ring
            drawCircle(color = PAD_SURFACE, radius = outerRadius, center = baseCenter)
            drawCircle(
                color = if (active) colors.accent.copy(alpha = 0.65f) else PAD_HAIRLINE,
                radius = outerRadius,
                center = baseCenter,
                style = Stroke(width = (if (active) 1.5.dp else 1.dp).toPx()),
            )

            // Cardinal precision ticks inside ring
            val tickInner = outerRadius - 6.dp.toPx()
            val tickOuter = outerRadius - 2.dp.toPx()
            val tickStroke = 1.dp.toPx()
            val tickColor = PAD_HAIRLINE
            drawLine(
                tickColor,
                Offset(baseCenter.x, baseCenter.y - tickOuter),
                Offset(baseCenter.x, baseCenter.y - tickInner),
                tickStroke,
            )
            drawLine(
                tickColor,
                Offset(baseCenter.x, baseCenter.y + tickInner),
                Offset(baseCenter.x, baseCenter.y + tickOuter),
                tickStroke,
            )
            drawLine(
                tickColor,
                Offset(baseCenter.x - tickOuter, baseCenter.y),
                Offset(baseCenter.x - tickInner, baseCenter.y),
                tickStroke,
            )
            drawLine(
                tickColor,
                Offset(baseCenter.x + tickInner, baseCenter.y),
                Offset(baseCenter.x + tickOuter, baseCenter.y),
                tickStroke,
            )

            // Thumbstick knob
            val knobCenter = baseCenter + knobOffset
            if (active) {
                drawCircle(
                    color = colors.accent.copy(alpha = 0.24f),
                    radius = knobRadius * 1.25f,
                    center = knobCenter,
                )
            }
            drawCircle(
                color = if (active) colors.accent.copy(alpha = 0.42f) else PAD_KNOB_IDLE,
                radius = knobRadius,
                center = knobCenter,
            )
            drawCircle(
                color = if (active) colors.accent else colors.textMuted.copy(alpha = 0.55f),
                radius = knobRadius,
                center = knobCenter,
                style = Stroke(width = 1.5.dp.toPx()),
            )
        }
        if (!active) {
            Text(
                text = label,
                style = Amphora.type.monoSmall.copy(fontSize = 10.sp, fontWeight = FontWeight.Medium),
                color = colors.textMuted.copy(alpha = 0.72f),
            )
        }
    }
}

@Composable
private fun VirtualDpad(
    onDirection: (hatX: Int, hatY: Int) -> Unit,
    modifier: Modifier = Modifier,
    size: Dp = 114.dp,
) {
    val colors = Amphora.colors
    var hatX by remember { mutableIntStateOf(0) }
    var hatY by remember { mutableIntStateOf(0) }
    val currentOnDirection by rememberUpdatedState(onDirection)

    Box(
        modifier =
        modifier
            .size(size)
            .pointerInput(Unit) {
                awaitPointerEventScope {
                    var activeId: PointerId? = null

                    fun updateFrom(pos: Offset) {
                        val center = Offset(this.size.width / 2f, this.size.height / 2f)
                        val radius = minOf(this.size.width, this.size.height) / 2f
                        val deadzone = radius * 0.18f
                        val dx = pos.x - center.x
                        val dy = pos.y - center.y
                        val dist = hypot(dx, dy)
                        val (nx, ny) =
                            if (dist < deadzone) {
                                0 to 0
                            } else {
                                val unitX = dx / dist
                                val unitY = dy / dist
                                val hx = if (abs(unitX) >= DPAD_SECTOR_THRESHOLD) (if (unitX > 0f) 1 else -1) else 0
                                val hy = if (abs(unitY) >= DPAD_SECTOR_THRESHOLD) (if (unitY > 0f) 1 else -1) else 0
                                hx to hy
                            }
                        if (nx != hatX || ny != hatY) {
                            hatX = nx
                            hatY = ny
                            currentOnDirection(nx, ny)
                        }
                    }

                    fun reset() {
                        activeId = null
                        if (hatX != 0 || hatY != 0) {
                            hatX = 0
                            hatY = 0
                            currentOnDirection(0, 0)
                        }
                    }

                    try {
                        while (true) {
                            val event = awaitPointerEvent()
                            if (activeId == null) {
                                val down =
                                    event.changes.firstOrNull {
                                        it.changedToDownIgnoreConsumed() && !it.isConsumed
                                    }
                                if (down != null) {
                                    down.consume()
                                    activeId = down.id
                                    updateFrom(down.position)
                                }
                            } else {
                                val change = event.changes.firstOrNull { it.id == activeId }
                                if (change == null || !change.pressed) {
                                    change?.consume()
                                    reset()
                                } else {
                                    change.consume()
                                    updateFrom(change.position)
                                }
                            }
                        }
                    } finally {
                        if (activeId != null || hatX != 0 || hatY != 0) reset()
                    }
                }
            },
    ) {
        Canvas(Modifier.fillMaxSize()) {
            val w = this.size.width
            val h = this.size.height
            val armW = w * 0.32f
            val armL = h * 0.34f
            val cx = w / 2f
            val cy = h / 2f
            val corner = CornerRadius(6.dp.toPx(), 6.dp.toPx())
            val strokePx = 1.dp.toPx()

            fun drawArm(left: Float, top: Float, width: Float, height: Float, lit: Boolean) {
                drawRoundRect(
                    color = if (lit) colors.accent.copy(alpha = 0.38f) else PAD_SURFACE,
                    topLeft = Offset(left, top),
                    size = Size(width, height),
                    cornerRadius = corner,
                )
                drawRoundRect(
                    color = if (lit) colors.accent else PAD_HAIRLINE,
                    topLeft = Offset(left, top),
                    size = Size(width, height),
                    cornerRadius = corner,
                    style = Stroke(width = if (lit) 1.5.dp.toPx() else strokePx),
                )
            }

            // Up, Down, Left, Right arms
            drawArm(cx - armW / 2f, 2.dp.toPx(), armW, armL, hatY < 0)
            drawArm(cx - armW / 2f, h - armL - 2.dp.toPx(), armW, armL, hatY > 0)
            drawArm(2.dp.toPx(), cy - armW / 2f, armL, armW, hatX < 0)
            drawArm(w - armL - 2.dp.toPx(), cy - armW / 2f, armL, armW, hatX > 0)

            // Center pivot disc
            drawCircle(color = PAD_SURFACE, radius = armW * 0.38f, center = Offset(cx, cy))
            drawCircle(
                color = PAD_HAIRLINE,
                radius = armW * 0.38f,
                center = Offset(cx, cy),
                style = Stroke(width = strokePx),
            )
        }
    }
}

private fun clampVector(delta: Offset, maxRadius: Float): Offset {
    if (maxRadius <= 0f) return Offset.Zero
    val dist = hypot(delta.x, delta.y)
    return if (dist <= maxRadius || dist == 0f) delta else delta * (maxRadius / dist)
}

private val PAD_SURFACE = Color(0x8C131518) // #131518 @ 55%
private val PAD_KNOB_IDLE = Color(0xB31B1E22) // #1B1E22 @ 70%
private val PAD_HAIRLINE = Color(0x2EFFFFFF) // #FFFFFF @ 18%
private const val DPAD_SECTOR_THRESHOLD = 0.38f
