package app.amphora.sdk.internal.session

import android.view.HapticFeedbackConstants
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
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
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.PointerId
import androidx.compose.ui.input.pointer.changedToDownIgnoreConsumed
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalView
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
    scaleFactor: Float = 1.0f,
    surfaceAlpha: Float = 0.55f,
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
    val palette = remember(surfaceAlpha) { PadPalette.of(surfaceAlpha) }
    DisposableEffect(pad) {
        onDispose { pad.reset() }
    }

    // Layout follows Moonlight Android's 72-unit height grid (u = height / 72) with
    // vertical thumb-arc edge clusters so controls feel natural on both phones and 8–11"
    // tablets while keeping the center 3D viewport unobstructed.
    BoxWithConstraints(
        Modifier
            .fillMaxSize()
            .windowInsetsPadding(WindowInsets.safeDrawing)
            .padding(start = 20.dp, end = 20.dp, top = 14.dp, bottom = 28.dp),
    ) {
        val unitDp = ((maxHeight.value / 72f) * scaleFactor).coerceIn(4.6f, 10.6f)
        fun u(units: Float): Dp = (units * unitDp).dp

        // Top-left shoulders: LT / LB (offset below top-left HUD safe area)
        Row(
            modifier = Modifier.align(Alignment.TopStart).padding(top = u(7f)),
            horizontalArrangement = Arrangement.spacedBy(u(1.6f)),
        ) {
            ShoulderButton("LT", unitDp, palette) { pressed -> pad.setLeftTrigger(pressed) }
            ShoulderButton("LB", unitDp, palette) { pressed -> pad.setButton(SessionGamepad.BTN_LB, pressed) }
        }

        // Top-right shoulders: RB / RT
        Row(
            modifier = Modifier.align(Alignment.TopEnd).padding(top = u(7f)),
            horizontalArrangement = Arrangement.spacedBy(u(1.6f)),
        ) {
            ShoulderButton("RB", unitDp, palette) { pressed -> pad.setButton(SessionGamepad.BTN_RB, pressed) }
            ShoulderButton("RT", unitDp, palette) { pressed -> pad.setRightTrigger(pressed) }
        }

        // Left thumb arc: D-pad stacked cleanly above floating Left Analog Stick + L3
        VirtualDpad(
            palette = palette,
            modifier = Modifier.align(Alignment.BottomStart).padding(start = u(2.5f), bottom = u(26.5f)),
            size = u(18.5f),
            onDirection = { hx, hy -> pad.setHat(hx, hy) },
        )
        VirtualAnalogStick(
            label = "L",
            floating = true,
            palette = palette,
            modifier = Modifier.align(Alignment.BottomStart).padding(start = u(0.5f), bottom = u(0.5f)),
            size = u(24.5f),
            labelSp = unitDp * 1.9f,
            onVector = { nx, ny -> pad.setLeftStick(nx, ny) },
        )
        AuxPillButton(
            label = "L3",
            unitDp = unitDp,
            palette = palette,
            modifier = Modifier.align(Alignment.BottomStart).padding(start = u(26f), bottom = u(2f)),
        ) { pressed -> pad.setButton(SessionGamepad.BTN_L3, pressed) }

        // Right thumb arc: ABXY diamond at natural right-thumb rest + Right Stick tucked diagonally inward + R3
        AbxyDiamond(
            unitDp = unitDp,
            palette = palette,
            modifier = Modifier.align(Alignment.BottomEnd).padding(end = u(1f), bottom = u(14f)),
            onButton = { bit, pressed -> pad.setButton(bit, pressed) },
        )
        VirtualAnalogStick(
            label = "R",
            floating = false,
            palette = palette,
            modifier = Modifier.align(Alignment.BottomEnd).padding(end = u(23.5f), bottom = u(0.5f)),
            size = u(21.5f),
            labelSp = unitDp * 1.9f,
            onVector = { nx, ny -> pad.setRightStick(nx, ny) },
        )
        AuxPillButton(
            label = "R3",
            unitDp = unitDp,
            palette = palette,
            modifier = Modifier.align(Alignment.BottomEnd).padding(end = u(9.5f), bottom = u(2f)),
        ) { pressed -> pad.setButton(SessionGamepad.BTN_R3, pressed) }

        // Bottom-center system pills: VIEW / MENU (Moonlight/Winlator convention; keeps top viewport clear)
        Row(
            modifier = Modifier.align(Alignment.BottomCenter).padding(bottom = u(1.5f)),
            horizontalArrangement = Arrangement.spacedBy(u(2.2f)),
        ) {
            CenterPillButton("VIEW", unitDp, palette) { pressed -> pad.setButton(SessionGamepad.BTN_BACK, pressed) }
            CenterPillButton("MENU", unitDp, palette) { pressed -> pad.setButton(SessionGamepad.BTN_START, pressed) }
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
private fun AbxyDiamond(
    unitDp: Float,
    palette: PadPalette,
    onButton: (bit: Int, pressed: Boolean) -> Unit,
    modifier: Modifier = Modifier,
) {
    val colors = Amphora.colors
    val buttonSize = (9.2f * unitDp).dp
    val clusterSize = (27f * unitDp).dp
    val fontSp = unitDp * 2.4f
    Box(modifier.size(clusterSize)) {
        FaceButton("Y", buttonSize, fontSp, palette, colors.warn, Modifier.align(Alignment.TopCenter)) {
            onButton(SessionGamepad.BTN_Y, it)
        }
        FaceButton("X", buttonSize, fontSp, palette, colors.info, Modifier.align(Alignment.CenterStart)) {
            onButton(SessionGamepad.BTN_X, it)
        }
        FaceButton("B", buttonSize, fontSp, palette, colors.danger, Modifier.align(Alignment.CenterEnd)) {
            onButton(SessionGamepad.BTN_B, it)
        }
        FaceButton("A", buttonSize, fontSp, palette, colors.ok, Modifier.align(Alignment.BottomCenter)) {
            onButton(SessionGamepad.BTN_A, it)
        }
    }
}

@Composable
private fun FaceButton(
    label: String,
    size: Dp,
    fontSizeSp: Float,
    palette: PadPalette,
    tint: Color,
    modifier: Modifier = Modifier,
    onPressed: (Boolean) -> Unit,
) {
    VirtualPadButton(
        label = label,
        shape = CircleShape,
        palette = palette,
        fontSizeSp = fontSizeSp,
        accentColor = tint,
        modifier = modifier.size(size),
        onPressed = onPressed,
    )
}

@Composable
private fun ShoulderButton(
    label: String,
    unitDp: Float,
    palette: PadPalette,
    modifier: Modifier = Modifier,
    onPressed: (Boolean) -> Unit,
) {
    VirtualPadButton(
        label = label,
        shape = RoundedCornerShape((1.4f * unitDp).dp),
        palette = palette,
        fontSizeSp = unitDp * 2.1f,
        modifier = modifier.size(width = (11.2f * unitDp).dp, height = (6.4f * unitDp).dp),
        onPressed = onPressed,
    )
}

@Composable
private fun AuxPillButton(
    label: String,
    unitDp: Float,
    palette: PadPalette,
    modifier: Modifier = Modifier,
    onPressed: (Boolean) -> Unit,
) {
    VirtualPadButton(
        label = label,
        shape = RoundedCornerShape(50),
        palette = palette,
        modifier = modifier.size(width = (8.4f * unitDp).dp, height = (5.0f * unitDp).dp),
        fontSizeSp = unitDp * 1.75f,
        onPressed = onPressed,
    )
}

@Composable
private fun CenterPillButton(
    label: String,
    unitDp: Float,
    palette: PadPalette,
    modifier: Modifier = Modifier,
    onPressed: (Boolean) -> Unit,
) {
    VirtualPadButton(
        label = label,
        shape = RoundedCornerShape(50),
        palette = palette,
        modifier = modifier.size(width = (10.2f * unitDp).dp, height = (5.0f * unitDp).dp),
        fontSizeSp = unitDp * 1.7f,
        onPressed = onPressed,
    )
}

@Composable
private fun VirtualPadButton(
    label: String,
    shape: Shape,
    palette: PadPalette,
    modifier: Modifier = Modifier,
    fontSizeSp: Float = 14f,
    accentColor: Color? = null,
    onPressed: (Boolean) -> Unit,
) {
    val colors = Amphora.colors
    val view = LocalView.current
    var pressed by remember { mutableStateOf(false) }

    val activeColor = accentColor ?: colors.accent
    val fill = if (pressed) activeColor.copy(alpha = 0.36f) else palette.surface
    val stroke =
        when {
            pressed -> activeColor
            accentColor != null -> accentColor.copy(alpha = (palette.labelAlpha * 0.42f).coerceIn(0.22f, 0.48f))
            else -> palette.hairline
        }
    val strokeWidth = if (pressed) 1.75.dp else 1.dp
    val fg =
        when {
            pressed -> activeColor
            accentColor != null -> accentColor.copy(alpha = palette.labelAlpha)
            else -> colors.text.copy(alpha = palette.labelAlpha)
        }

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
                                    view.performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP)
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
    palette: PadPalette,
    onVector: (nx: Float, ny: Float) -> Unit,
    modifier: Modifier = Modifier,
    size: Dp = 156.dp,
    labelSp: Float = 12f,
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
            drawCircle(color = palette.surface, radius = outerRadius, center = baseCenter)
            drawCircle(
                color = if (active) colors.accent.copy(alpha = 0.65f) else palette.hairline,
                radius = outerRadius,
                center = baseCenter,
                style = Stroke(width = (if (active) 1.5.dp else 1.dp).toPx()),
            )

            // Cardinal precision ticks inside ring
            val tickInner = outerRadius - 6.dp.toPx()
            val tickOuter = outerRadius - 2.dp.toPx()
            val tickStroke = 1.dp.toPx()
            val tickColor = palette.hairline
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
                color = if (active) colors.accent.copy(alpha = 0.42f) else palette.knobIdle,
                radius = knobRadius,
                center = knobCenter,
            )
            drawCircle(
                color = if (active) colors.accent else colors.textMuted.copy(alpha = palette.labelAlpha * 0.65f),
                radius = knobRadius,
                center = knobCenter,
                style = Stroke(width = 1.5.dp.toPx()),
            )
        }
        if (!active) {
            Text(
                text = label,
                style = Amphora.type.monoSmall.copy(fontSize = labelSp.sp, fontWeight = FontWeight.Medium),
                color = colors.textMuted.copy(alpha = palette.labelAlpha * 0.82f),
            )
        }
    }
}

@Composable
private fun VirtualDpad(
    palette: PadPalette,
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

            fun drawArm(left: Float, top: Float, width: Float, height: Float, lit: Boolean, dirX: Int, dirY: Int) {
                drawRoundRect(
                    color = if (lit) colors.accent.copy(alpha = 0.38f) else palette.surface,
                    topLeft = Offset(left, top),
                    size = Size(width, height),
                    cornerRadius = corner,
                )
                drawRoundRect(
                    color = if (lit) colors.accent else palette.hairline,
                    topLeft = Offset(left, top),
                    size = Size(width, height),
                    cornerRadius = corner,
                    style = Stroke(width = if (lit) 1.5.dp.toPx() else strokePx),
                )
                val mx = left + width / 2f
                val my = top + height / 2f
                val tri = minOf(width, height) * 0.24f
                val arrow = Path().apply {
                    when {
                        dirY < 0 -> {
                            moveTo(mx, my - tri)
                            lineTo(mx - tri * 1.15f, my + tri * 0.7f)
                            lineTo(mx + tri * 1.15f, my + tri * 0.7f)
                        }
                        dirY > 0 -> {
                            moveTo(mx, my + tri)
                            lineTo(mx - tri * 1.15f, my - tri * 0.7f)
                            lineTo(mx + tri * 1.15f, my - tri * 0.7f)
                        }
                        dirX < 0 -> {
                            moveTo(mx - tri, my)
                            lineTo(mx + tri * 0.7f, my - tri * 1.15f)
                            lineTo(mx + tri * 0.7f, my + tri * 1.15f)
                        }
                        else -> {
                            moveTo(mx + tri, my)
                            lineTo(mx - tri * 0.7f, my - tri * 1.15f)
                            lineTo(mx - tri * 0.7f, my + tri * 1.15f)
                        }
                    }
                    close()
                }
                drawPath(
                    path = arrow,
                    color = if (lit) colors.accent else colors.text.copy(alpha = palette.labelAlpha * 0.72f),
                )
            }

            // Up, Down, Left, Right arms
            drawArm(cx - armW / 2f, 2.dp.toPx(), armW, armL, hatY < 0, 0, -1)
            drawArm(cx - armW / 2f, h - armL - 2.dp.toPx(), armW, armL, hatY > 0, 0, 1)
            drawArm(2.dp.toPx(), cy - armW / 2f, armL, armW, hatX < 0, -1, 0)
            drawArm(w - armL - 2.dp.toPx(), cy - armW / 2f, armL, armW, hatX > 0, 1, 0)

            // Center pivot disc
            drawCircle(color = palette.surface, radius = armW * 0.38f, center = Offset(cx, cy))
            drawCircle(
                color = palette.hairline,
                radius = armW * 0.38f,
                center = Offset(cx, cy),
                style = Stroke(width = strokePx),
            )
        }
    }
}

private data class PadPalette(val surface: Color, val knobIdle: Color, val hairline: Color, val labelAlpha: Float) {
    companion object {
        fun of(surfaceAlpha: Float): PadPalette {
            val a = surfaceAlpha.coerceIn(0.20f, 0.85f)
            return PadPalette(
                surface = Color(0xFF131518).copy(alpha = a),
                knobIdle = Color(0xFF1B1E22).copy(alpha = (a + 0.16f).coerceIn(0.32f, 0.92f)),
                hairline = Color.White.copy(alpha = (a * 0.45f).coerceIn(0.14f, 0.45f)),
                labelAlpha = (a + 0.36f).coerceIn(0.60f, 0.96f),
            )
        }
    }
}

private fun clampVector(delta: Offset, maxRadius: Float): Offset {
    if (maxRadius <= 0f) return Offset.Zero
    val dist = hypot(delta.x, delta.y)
    return if (dist <= maxRadius || dist == 0f) delta else delta * (maxRadius / dist)
}

private const val DPAD_SECTOR_THRESHOLD = 0.38f
