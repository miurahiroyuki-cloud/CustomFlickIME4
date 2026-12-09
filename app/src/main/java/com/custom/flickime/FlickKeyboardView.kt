package com.custom.flickime

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.Typeface
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.VibrationEffect
import android.os.Vibrator
import android.os.VibratorManager
import android.view.HapticFeedbackConstants
import android.view.MotionEvent
import android.view.View
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min

class FlickKeyboardView(context: Context) : View(context) {

    enum class Mode { JA, EN, NUM, SYM, CLIP }

    enum class FlickState {
        NONE,
        CENTER,
        TOP_RIGHT,
        LEFT,
        UP,
        RIGHT,
        DOWN,
        CURVE_DAKUTEN
    }

    data class KeyDef(
        val row: Int,
        val col: Int,
        val label: String,
        val subHint: String = "",
        val isUtility: Boolean = false,
        val action: String = "CHAR",
        val chars: List<String> = emptyList(),
        val dakuten: List<String> = emptyList(),
        val hasDakuten: Boolean = false,
        val isEnDigitDown: Boolean = false
    )

    var onJapaneseCharInput: ((String) -> Unit)? = null
    var onDirectCommitText: ((String) -> Unit)? = null
    var onConvertTap: (() -> Unit)? = null
    var onCandidateSelected: ((Int) -> Unit)? = null
    var onBackspace: (() -> Unit)? = null
    var onBulkDeleteStep: (() -> String?)? = null
    var onBulkDeleteFinished: ((String) -> Unit)? = null
    var onUndo: (() -> Unit)? = null
    var onMoveCursor: ((Int) -> Unit)? = null
    var onEnterKey: (() -> Unit)? = null
    var onModifierTap: (() -> Unit)? = null
    var onCaseToggleTap: (() -> Boolean)? = null
    var onClearClipboardHistory: (() -> Unit)? = null
    var onHeightChanged: (() -> Unit)? = null

    private val prefs = context.getSharedPreferences("custom_flick_ime_prefs", Context.MODE_PRIVATE)

    private var customHeightDp: Float = 296f
    private var flickThreshDp: Float = 24f
    private var longPressMs: Long = 300L
    private var vibrationMs: Int = 18

    private val vibrator: Vibrator? by lazy {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            (context.getSystemService(Context.VIBRATOR_MANAGER_SERVICE) as? VibratorManager)?.defaultVibrator
        } else {
            @Suppress("DEPRECATION")
            context.getSystemService(Context.VIBRATOR_SERVICE) as? Vibrator
        }
    }

    private var mode: Mode = Mode.JA
    private var prevNonOverlayMode: Mode = Mode.JA
    private var symCategory: Int = 0
    private var clipTab: Int = 0
    private var shiftNext: Boolean = false

    private var candidates: List<String> = emptyList()
    private var selectedCandidateIdx: Int = 0
    private val isComposing: Boolean get() = candidates.isNotEmpty()

    private var clipboardItems: List<String> = emptyList()
    private val customSnippets = mutableListOf<String>()

    private var topBarTouching: Boolean = false
    private var isResizingHeight: Boolean = false
    private var resizeHoldProgress: Float = 0f
    private var resizeStartRawY: Float = 0f
    private var resizeStartHeightDp: Float = customHeightDp
    private val handler = Handler(Looper.getMainLooper())
    private var resizeHoldRunnable: Runnable? = null
    private var resizeProgressTicker: Runnable? = null
    private var resizeHoldStartTime: Long = 0L

    private var activeKey: KeyDef? = null
    private var downX: Float = 0f
    private var downY: Float = 0f
    private var currX: Float = 0f
    private var currY: Float = 0f
    private var pivotX: Float = 0f
    private var pivotY: Float = 0f
    private var flickState: FlickState = FlickState.NONE
    private var prevPrimaryDir: FlickState = FlickState.CENTER

    private var sokuonSwipeActive: Boolean = false

    private var bulkHoldProgress: Float = 0f
    private var bulkDeleteReady: Boolean = false
    private var bulkDeleteActive: Boolean = false
    private var lastBulkStepX: Float = 0f
    private val bulkDeletedAccum = StringBuilder()
    private var bulkHoldRunnable: Runnable? = null
    private var bulkProgressTicker: Runnable? = null
    private var bulkHoldStartTime: Long = 0L

    private var spaceCursorActive: Boolean = false
    private var lastCursorStepX: Float = 0f

    private val trailPath = Path()
    private var repeatRunnable: Runnable? = null

    private val bgPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.parseColor("#0F172A") }
    private val topBarBgPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.parseColor("#131C31") }
    private val topBarResizePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.parseColor("#0E7490") }
    private val topBarProgressPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.parseColor("#22D3EE") }
    private val keyCharPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.parseColor("#1E293B") }
    private val keyUtilPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.parseColor("#162032") }
    private val keyConvertPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.parseColor("#0369A1") }
    private val keyBulkReadyPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.parseColor("#7F1D1D") }
    private val keyPressedPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.parseColor("#334155") }
    private val keyBorderPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = dp(1f)
        color = Color.parseColor("#334155")
    }
    private val convertBorderPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = dp(1.5f)
        color = Color.parseColor("#38BDF8")
    }
    private val bulkReadyBorderPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = dp(1.8f)
        color = Color.parseColor("#F87171")
    }
    private val sokuonGlowPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = dp(3f)
        color = Color.parseColor("#06B6D4")
    }
    private val sokuonFillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#2606B6D4")
    }
    private val gripPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = dp(2f)
        strokeCap = Paint.Cap.ROUND
        color = Color.parseColor("#94A3B8")
    }
    private val mainTextPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.WHITE
        textAlign = Paint.Align.CENTER
        typeface = Typeface.DEFAULT_BOLD
    }
    private val subTextPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#94A3B8")
        textAlign = Paint.Align.CENTER
    }
    private val cyanBadgePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#22D3EE")
        textAlign = Paint.Align.RIGHT
        typeface = Typeface.DEFAULT_BOLD
    }
    private val trailPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = dp(4f)
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
    }
    private val popupBgPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.parseColor("#0F172A") }
    private val popupActivePaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val popupStrokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = dp(1.5f)
        color = Color.parseColor("#475569")
    }
    private val popupTextPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.WHITE
        textAlign = Paint.Align.CENTER
        typeface = Typeface.DEFAULT_BOLD
    }
    private val popupHintPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        textAlign = Paint.Align.CENTER
        typeface = Typeface.DEFAULT_BOLD
    }

    private val topBarRect = RectF()
    private val topGripZoneRect = RectF()
    private val clipToggleRect = RectF()
    private val candidateChipRects = mutableListOf<Pair<Int, RectF>>()
    private val keyRects = mutableListOf<Pair<KeyDef, RectF>>()
    private val symCatRects = mutableListOf<Pair<Int, RectF>>()
    private val symItemRects = mutableListOf<Pair<String, RectF>>()
    private var symBackRect = RectF()
    private val clipTabRects = mutableListOf<Pair<Int, RectF>>()
    private val clipItemRects = mutableListOf<Pair<String, RectF>>()
    private var clipActionBtnRect = RectF()
    private var clipBackRect = RectF()
    private val centerPadRect = RectF()

    init {
        reloadSettings()
    }

    fun reloadSettings() {
        customHeightDp = prefs.getFloat("kb_height_dp", 296f).coerceIn(210f, 420f)
        flickThreshDp = prefs.getFloat("flick_thresh_dp", 24f).coerceIn(14f, 38f)
        longPressMs = prefs.getLong("long_press_ms", 300L).coerceIn(200L, 500L)
        vibrationMs = prefs.getInt("vibration_ms", 18).coerceIn(0, 45)

        customSnippets.clear()
        val saved = prefs.getString("custom_snippets", null)
        if (!saved.isNullOrEmpty()) {
            customSnippets.addAll(saved.split("\u001F").filter { it.isNotEmpty() })
        } else {
            customSnippets.addAll(
                listOf(
                    "お世話になっております。",
                    "よろしくお願いいたします。",
                    "ありがとうございます！",
                    "承知いたしました。",
                    "確認いたします。",
                    "お疲れ様です。",
                    "少々お待ちください。",
                    "@gmail.com"
                )
            )
        }
        requestLayout()
        invalidate()
    }

    private fun triggerHaptic(multiplier: Float = 1.0f) {
        if (vibrationMs <= 0) return
        val dur = (vibrationMs * multiplier).toLong().coerceIn(5L, 80L)
        val vib = vibrator
        if (vib != null && vib.hasVibrator()) {
            vib.vibrate(VibrationEffect.createOneShot(dur, VibrationEffect.DEFAULT_AMPLITUDE))
        } else {
            performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP)
        }
    }

    fun setComposingCandidates(list: List<String>, selectedIdx: Int) {
        candidates = list
        selectedCandidateIdx = selectedIdx
        invalidate()
    }

    fun updateClipboardHistory(items: List<String>) {
        clipboardItems = items
        invalidate()
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val width = MeasureSpec.getSize(widthMeasureSpec)
        val height = dp(customHeightDp).toInt()
        setMeasuredDimension(width, height)
    }

    fun resetTransientState() {
        cancelRepeat()
        cancelResizeTimers()
        cancelBulkHoldTimers()
        topBarTouching = false
        isResizingHeight = false
        resizeHoldProgress = 0f
        activeKey = null
        flickState = FlickState.NONE
        sokuonSwipeActive = false
        bulkHoldProgress = 0f
        bulkDeleteReady = false
        bulkDeleteActive = false
        bulkDeletedAccum.clear()
        spaceCursorActive = false
        trailPath.reset()
        invalidate()
    }

    private fun currentKeys(): List<KeyDef> = when (mode) {
        Mode.JA -> JA_KEYS
        Mode.EN -> EN_KEYS
        Mode.NUM -> NUM_KEYS
        Mode.SYM, Mode.CLIP -> emptyList()
    }

    private fun computeLayout() {
        keyRects.clear()
        candidateChipRects.clear()
        symCatRects.clear()
        symItemRects.clear()
        clipTabRects.clear()
        clipItemRects.clear()

        val w = width.toFloat()
        val h = height.toFloat()
        val pad = dp(5f)
        val gap = dp(4f)
        val topBarH = dp(34f)

        topBarRect.set(0f, 0f, w, topBarH)
        val clipBtnW = dp(54f)
        clipToggleRect.set(w - pad - clipBtnW, dp(3f), w - pad, topBarH - dp(3f))
        topGripZoneRect.set(pad, dp(3f), clipToggleRect.left - gap, topBarH - dp(3f))

        if (candidates.isNotEmpty()) {
            val gripSpace = dp(32f)
            var curLeft = topGripZoneRect.left + gripSpace
            val maxRight = topGripZoneRect.right
            for (i in candidates.indices) {
                val cand = candidates[i]
                val chipW = max(dp(44f), cand.length * dp(15f) + dp(18f))
                if (curLeft + chipW > maxRight) break
                candidateChipRects.add(i to RectF(curLeft, dp(4f), curLeft + chipW, topBarH - dp(4f)))
                curLeft += chipW + dp(4f)
            }
        }

        val bodyTop = topBarH + dp(2f)

        if (mode == Mode.SYM) {
            val subBarH = dp(36f)
            val catCount = SYM_CATEGORIES.size
            val totalBarW = w - pad * 2
            val backW = totalBarW * 0.20f
            val catW = (totalBarW - backW - gap * catCount) / catCount
            for (i in 0 until catCount) {
                val left = pad + i * (catW + gap)
                symCatRects.add(i to RectF(left, bodyTop, left + catW, bodyTop + subBarH))
            }
            symBackRect.set(w - pad - backW, bodyTop, w - pad, bodyTop + subBarH)

            val items = SYM_ITEMS[symCategory]
            val cols = 6
            val rows = 4
            val gridTop = bodyTop + subBarH + dp(5f)
            val cellW = (w - pad * 2 - gap * (cols - 1)) / cols
            val cellH = (h - gridTop - pad - gap * (rows - 1)) / rows
            for (idx in items.indices) {
                val r = idx / cols
                val c = idx % cols
                if (r >= rows) break
                val l = pad + c * (cellW + gap)
                val t = gridTop + r * (cellH + gap)
                symItemRects.add(items[idx] to RectF(l, t, l + cellW, t + cellH))
            }
            return
        }

        if (mode == Mode.CLIP) {
            val subBarH = dp(36f)
            val totalBarW = w - pad * 2
            val tabW = totalBarW * 0.26f
            val actionW = totalBarW * 0.24f
            val backW = totalBarW * 0.18f
            clipTabRects.add(0 to RectF(pad, bodyTop, pad + tabW, bodyTop + subBarH))
            clipTabRects.add(1 to RectF(pad + tabW + gap, bodyTop, pad + tabW * 2 + gap, bodyTop + subBarH))
            clipBackRect.set(w - pad - backW, bodyTop, w - pad, bodyTop + subBarH)
            clipActionBtnRect.set(clipBackRect.left - gap - actionW, bodyTop, clipBackRect.left - gap, bodyTop + subBarH)

            val sourceList = if (clipTab == 0) clipboardItems else customSnippets
            val cols = 2
            val rows = 4
            val gridTop = bodyTop + subBarH + dp(5f)
            val cellW = (w - pad * 2 - gap) / cols
            val cellH = (h - gridTop - pad - gap * (rows - 1)) / rows
            for (idx in sourceList.indices) {
                val r = idx / cols
                val c = idx % cols
                if (r >= rows) break
                val l = pad + c * (cellW + gap)
                val t = gridTop + r * (cellH + gap)
                clipItemRects.add(sourceList[idx] to RectF(l, t, l + cellW, t + cellH))
            }
            return
        }

        val cols = 5
        val rows = 4
        val cellW = (w - pad * 2 - gap * (cols - 1)) / cols
        val cellH = (h - bodyTop - pad - gap * (rows - 1)) / rows

        centerPadRect.set(
            pad + 1 * (cellW + gap) - dp(2f),
            bodyTop - dp(2f),
            pad + 4 * (cellW + gap) - gap + dp(2f),
            bodyTop + 4 * (cellH + gap) - gap + dp(2f)
        )

        for (k in currentKeys()) {
            val l = pad + k.col * (cellW + gap)
            val t = bodyTop + k.row * (cellH + gap)
            keyRects.add(k to RectF(l, t, l + cellW, t + cellH))
        }
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        computeLayout()
        canvas.drawRect(0f, 0f, width.toFloat(), height.toFloat(), bgPaint)

        drawTopHandleAndCandidateBar(canvas)

        if (mode == Mode.SYM) {
            drawSymbolPanel(canvas)
            return
        }
        if (mode == Mode.CLIP) {
            drawClipboardPanel(canvas)
            return
        }

        for ((k, rect) in keyRects) {
            val isPressed = activeKey == k
            val isSpaceToConvert = (mode == Mode.JA && k.action == "SPACE" && isComposing)
            val isBsBulkState = (k.action == "BS" && (bulkDeleteReady || bulkDeleteActive))

            val paint = when {
                isBsBulkState -> keyBulkReadyPaint
                isPressed -> keyPressedPaint
                isSpaceToConvert -> keyConvertPaint
                k.isUtility -> keyUtilPaint
                else -> keyCharPaint
            }
            val border = when {
                isBsBulkState -> bulkReadyBorderPaint
                isSpaceToConvert -> convertBorderPaint
                else -> keyBorderPaint
            }

            val radius = dp(9f)
            canvas.drawRoundRect(rect, radius, radius, paint)
            canvas.drawRoundRect(rect, radius, radius, border)

            if (k.action == "BS" && isPressed && bulkHoldProgress > 0f && !bulkDeleteReady && !bulkDeleteActive && !sokuonSwipeActive) {
                val barRect = RectF(
                    rect.left + dp(4f),
                    rect.bottom - dp(4f),
                    rect.left + dp(4f) + (rect.width() - dp(8f)) * bulkHoldProgress,
                    rect.bottom - dp(1.5f)
                )
                popupActivePaint.color = Color.parseColor("#F87171")
                canvas.drawRoundRect(barRect, dp(2f), dp(2f), popupActivePaint)
            }

            val cx = rect.centerX()
            val cy = rect.centerY()

            var displayLabel = k.label
            var displaySub = k.subHint
            if (isBsBulkState) {
                displaySub = "◀ 一括待機"
            } else if (isSpaceToConvert) {
                displayLabel = "変換"
            } else if (mode == Mode.EN && !k.isUtility && k.chars.isNotEmpty()) {
                val base = k.chars.take(4).joinToString("")
                displayLabel = if (shiftNext) base.uppercase() else base
            } else if (mode == Mode.EN && k.action == "CASE") {
                displayLabel = if (shiftNext) "A/a ▲" else "a/A"
            }

            val maxLabelWidth = rect.width() - dp(10f)
            if (displaySub.isNotEmpty() && !isSpaceToConvert) {
                val baseSize = if (k.isUtility) dp(14f) else dp(19f)
                mainTextPaint.textSize = baseSize
                val measured = mainTextPaint.measureText(displayLabel)
                if (measured > maxLabelWidth && maxLabelWidth > 0f) {
                    mainTextPaint.textSize = baseSize * (maxLabelWidth / measured)
                }
                mainTextPaint.color = when {
                    isBsBulkState -> Color.parseColor("#FCA5A5")
                    k.action == "ENTER" -> Color.parseColor("#38BDF8")
                    else -> Color.WHITE
                }
                canvas.drawText(displayLabel, cx, cy + dp(1f), mainTextPaint)

                subTextPaint.textSize = dp(9.5f)
                subTextPaint.color = if (isBsBulkState) Color.parseColor("#FCA5A5") else Color.parseColor("#94A3B8")
                canvas.drawText(displaySub, cx, cy + dp(15f), subTextPaint)
            } else {
                val baseSize = if (k.isUtility) dp(14.5f) else dp(20f)
                mainTextPaint.textSize = baseSize
                val measured = mainTextPaint.measureText(displayLabel)
                if (measured > maxLabelWidth && maxLabelWidth > 0f) {
                    mainTextPaint.textSize = baseSize * (maxLabelWidth / measured)
                }
                mainTextPaint.color = when {
                    isSpaceToConvert -> Color.WHITE
                    k.action == "ENTER" -> Color.parseColor("#38BDF8")
                    k.action == "MODE" -> Color.parseColor("#A7F3D0")
                    else -> Color.WHITE
                }
                val baselineY = cy - (mainTextPaint.descent() + mainTextPaint.ascent()) / 2f
                canvas.drawText(displayLabel, cx, baselineY, mainTextPaint)
            }

            if (mode == Mode.EN && k.isEnDigitDown && k.chars.size >= 5) {
                cyanBadgePaint.textSize = dp(9.5f)
                canvas.drawText("↓${k.chars[4]}", rect.right - dp(5f), rect.bottom - dp(5f), cyanBadgePaint)
            }
        }

        if (sokuonSwipeActive) {
            canvas.drawRoundRect(centerPadRect, dp(12f), dp(12f), sokuonFillPaint)
            canvas.drawRoundRect(centerPadRect, dp(12f), dp(12f), sokuonGlowPaint)
            drawFloatingBanner(canvas, centerPadRect.centerX(), centerPadRect.top + dp(18f), "「っ」スワイプ入力", "#0891B2")
        } else if (bulkDeleteActive) {
            drawFloatingBanner(
                canvas,
                width / 2f,
                centerPadRect.top + dp(18f),
                "一括削除中: ${bulkDeletedAccum.length}文字（「戻す」で復元）",
                "#DC2626"
            )
        } else if (bulkDeleteReady) {
            drawFloatingBanner(
                canvas,
                width / 2f,
                centerPadRect.top + dp(18f),
                "◀ そのまま左へスワイプで一括削除",
                "#B91C1C"
            )
        } else if (spaceCursorActive) {
            drawFloatingBanner(
                canvas,
                width / 2f,
                centerPadRect.top + dp(18f),
                "◀ 左右スワイプでカーソル移動 ▶",
                "#0284C7"
            )
        }

        if (activeKey != null && (!activeKey!!.isUtility || sokuonSwipeActive || bulkDeleteActive || spaceCursorActive)) {
            trailPaint.color = when {
                bulkDeleteActive -> Color.parseColor("#F87171")
                sokuonSwipeActive || spaceCursorActive -> Color.parseColor("#22D3EE")
                flickState == FlickState.TOP_RIGHT || flickState == FlickState.CURVE_DAKUTEN -> Color.parseColor("#F59E0B")
                mode == Mode.EN && flickState == FlickState.DOWN -> Color.parseColor("#22D3EE")
                else -> Color.parseColor("#38BDF8")
            }
            canvas.drawPath(trailPath, trailPaint)
        }

        val ak = activeKey
        if (ak != null && !ak.isUtility && ak.chars.isNotEmpty()) {
            drawFlowerPopup(canvas, ak)
        }
    }

    private fun drawFloatingBanner(canvas: Canvas, cx: Float, cy: Float, text: String, bgHex: String) {
        val badgeW = max(dp(150f), text.length * dp(11.5f) + dp(24f))
        val badgeH = dp(28f)
        val rect = RectF(cx - badgeW / 2f, cy - badgeH / 2f, cx + badgeW / 2f, cy + badgeH / 2f)
        popupActivePaint.color = Color.parseColor(bgHex)
        canvas.drawRoundRect(rect, dp(14f), dp(14f), popupActivePaint)
        popupTextPaint.textSize = dp(12.5f)
        canvas.drawText(text, cx, cy + dp(4.5f), popupTextPaint)
    }

    private fun drawTopHandleAndCandidateBar(canvas: Canvas) {
        canvas.drawRect(topBarRect, if (isResizingHeight) topBarResizePaint else topBarBgPaint)

        if (topBarTouching && !isResizingHeight && resizeHoldProgress > 0f) {
            val progRect = RectF(
                topGripZoneRect.left,
                topBarRect.bottom - dp(3f),
                topGripZoneRect.left + topGripZoneRect.width() * resizeHoldProgress,
                topBarRect.bottom
            )
            canvas.drawRect(progRect, topBarProgressPaint)
        }

        val clipActive = mode == Mode.CLIP
        canvas.drawRoundRect(clipToggleRect, dp(7f), dp(7f), if (clipActive) keyConvertPaint else keyUtilPaint)
        canvas.drawRoundRect(clipToggleRect, dp(7f), dp(7f), if (clipActive) convertBorderPaint else keyBorderPaint)
        mainTextPaint.textSize = dp(11.5f)
        mainTextPaint.color = if (clipActive) Color.WHITE else Color.parseColor("#38BDF8")
        canvas.drawText("定型/貼付", clipToggleRect.centerX(), clipToggleRect.centerY() + dp(4f), mainTextPaint)

        if (isResizingHeight) {
            mainTextPaint.textSize = dp(12.5f)
            mainTextPaint.color = Color.WHITE
            canvas.drawText(
                "↕ 上下ドラッグでキーボード高さ調整 (${customHeightDp.toInt()}dp)",
                topGripZoneRect.centerX(),
                topBarRect.centerY() + dp(4.5f),
                mainTextPaint
            )
            return
        }

        if (candidates.isNotEmpty()) {
            val gx = topGripZoneRect.left + dp(14f)
            val gy = topBarRect.centerY()
            drawTripleLineGrip(canvas, gx, gy, dp(14f))

            for ((idx, rect) in candidateChipRects) {
                val isSel = idx == selectedCandidateIdx
                canvas.drawRoundRect(rect, dp(7f), dp(7f), if (isSel) keyConvertPaint else keyCharPaint)
                canvas.drawRoundRect(rect, dp(7f), dp(7f), if (isSel) convertBorderPaint else keyBorderPaint)
                mainTextPaint.textSize = dp(13.5f)
                mainTextPaint.color = Color.WHITE
                canvas.drawText(candidates[idx], rect.centerX(), rect.centerY() + dp(4.5f), mainTextPaint)
            }
        } else {
            val gx = topGripZoneRect.centerX() - dp(44f)
            val gy = topBarRect.centerY()
            drawTripleLineGrip(canvas, gx, gy, dp(18f))

            subTextPaint.textSize = dp(10.5f)
            subTextPaint.color = Color.parseColor("#64748B")
            canvas.drawText("長押しで高さ調整", topGripZoneRect.centerX() + dp(12f), gy + dp(3.5f), subTextPaint)
        }
    }

    private fun drawTripleLineGrip(canvas: Canvas, cx: Float, cy: Float, widthPx: Float) {
        val half = widthPx / 2f
        val dy = dp(4f)
        canvas.drawLine(cx - half, cy - dy, cx + half, cy - dy, gripPaint)
        canvas.drawLine(cx - half, cy, cx + half, cy, gripPaint)
        canvas.drawLine(cx - half, cy + dy, cx + half, cy + dy, gripPaint)
    }

    private fun drawSymbolPanel(canvas: Canvas) {
        val radius = dp(8f)
        for ((idx, rect) in symCatRects) {
            val selected = idx == symCategory
            canvas.drawRoundRect(rect, radius, radius, if (selected) keyPressedPaint else keyUtilPaint)
            canvas.drawRoundRect(rect, radius, radius, if (selected) sokuonGlowPaint else keyBorderPaint)
            mainTextPaint.textSize = dp(11.5f)
            mainTextPaint.color = if (selected) Color.parseColor("#38BDF8") else Color.WHITE
            canvas.drawText(SYM_CATEGORIES[idx], rect.centerX(), rect.centerY() + dp(4f), mainTextPaint)
        }

        canvas.drawRoundRect(symBackRect, radius, radius, keyUtilPaint)
        canvas.drawRoundRect(symBackRect, radius, radius, keyBorderPaint)
        mainTextPaint.textSize = dp(12.5f)
        mainTextPaint.color = Color.parseColor("#FBBF24")
        canvas.drawText("戻る", symBackRect.centerX(), symBackRect.centerY() + dp(4.5f), mainTextPaint)

        for ((sym, rect) in symItemRects) {
            canvas.drawRoundRect(rect, radius, radius, keyCharPaint)
            canvas.drawRoundRect(rect, radius, radius, keyBorderPaint)
            mainTextPaint.textSize = if (sym.length >= 3) dp(12f) else dp(17f)
            mainTextPaint.color = Color.WHITE
            canvas.drawText(sym, rect.centerX(), rect.centerY() + dp(5f), mainTextPaint)
        }
    }

    private fun drawClipboardPanel(canvas: Canvas) {
        val radius = dp(8f)
        val tabNames = listOf("クリップ履歴", "定型文")
        for ((idx, rect) in clipTabRects) {
            val selected = idx == clipTab
            canvas.drawRoundRect(rect, radius, radius, if (selected) keyPressedPaint else keyUtilPaint)
            canvas.drawRoundRect(rect, radius, radius, if (selected) sokuonGlowPaint else keyBorderPaint)
            mainTextPaint.textSize = dp(11.5f)
            mainTextPaint.color = if (selected) Color.parseColor("#38BDF8") else Color.WHITE
            canvas.drawText(tabNames[idx], rect.centerX(), rect.centerY() + dp(4f), mainTextPaint)
        }

        canvas.drawRoundRect(clipActionBtnRect, radius, radius, keyUtilPaint)
        canvas.drawRoundRect(clipActionBtnRect, radius, radius, keyBorderPaint)
        mainTextPaint.textSize = dp(11f)
        mainTextPaint.color = if (clipTab == 0) Color.parseColor("#F87171") else Color.parseColor("#34D399")
        canvas.drawText(if (clipTab == 0) "履歴クリア" else "コピー追加", clipActionBtnRect.centerX(), clipActionBtnRect.centerY() + dp(4f), mainTextPaint)

        canvas.drawRoundRect(clipBackRect, radius, radius, keyUtilPaint)
        canvas.drawRoundRect(clipBackRect, radius, radius, keyBorderPaint)
        mainTextPaint.textSize = dp(12f)
        mainTextPaint.color = Color.parseColor("#FBBF24")
        canvas.drawText("戻る", clipBackRect.centerX(), clipBackRect.centerY() + dp(4.5f), mainTextPaint)

        if (clipItemRects.isEmpty()) {
            subTextPaint.textSize = dp(13f)
            subTextPaint.color = Color.parseColor("#94A3B8")
            canvas.drawText("コピーしたテキストがここに自動保存されます", width / 2f, height * 0.62f, subTextPaint)
            return
        }

        for ((item, rect) in clipItemRects) {
            canvas.drawRoundRect(rect, radius, radius, keyCharPaint)
            canvas.drawRoundRect(rect, radius, radius, keyBorderPaint)
            val label = if (item.length > 14) item.take(13) + "…" else item
            mainTextPaint.textSize = dp(12.5f)
            mainTextPaint.color = Color.WHITE
            canvas.drawText(label, rect.centerX(), rect.centerY() + dp(4.5f), mainTextPaint)
        }
    }

    private fun drawFlowerPopup(canvas: Canvas, k: KeyDef) {
        val anchorRect = keyRects.firstOrNull { it.first == k }?.second ?: return
        val slotW = dp(44f)
        val slotH = dp(40f)
        val gap = dp(3f)

        val cx = anchorRect.centerX().coerceIn(slotW * 1.6f, width - slotW * 1.6f)
        val cy = max(anchorRect.centerY() - dp(38f), slotH * 1.6f)

        fun formatChar(ch: String): String {
            return if (mode == Mode.EN && shiftNext) ch.uppercase() else ch
        }

        drawSlot(
            canvas, cx, cy, slotW, slotH,
            label = formatChar(k.chars.getOrElse(0) { "" }),
            hint = "",
            active = flickState == FlickState.CENTER,
            accentHex = "#0284C7"
        )
        if (k.chars.getOrElse(1) { "" }.isNotEmpty()) {
            val isDak = k.hasDakuten && flickState == FlickState.CURVE_DAKUTEN && k.dakuten.size > 1 && prevPrimaryDir == FlickState.LEFT
            drawSlot(
                canvas, cx - slotW - gap, cy, slotW, slotH,
                label = if (isDak) k.dakuten[1] else formatChar(k.chars[1]),
                hint = if (k.hasDakuten) "↓${k.dakuten[1]}" else "",
                active = flickState == FlickState.LEFT || isDak,
                accentHex = if (isDak) "#D97706" else "#0284C7"
            )
        }
        if (k.chars.getOrElse(2) { "" }.isNotEmpty()) {
            val isDak = k.hasDakuten && flickState == FlickState.CURVE_DAKUTEN && k.dakuten.size > 2 && prevPrimaryDir == FlickState.UP
            drawSlot(
                canvas, cx, cy - slotH - gap, slotW, slotH,
                label = if (isDak) k.dakuten[2] else formatChar(k.chars[2]),
                hint = if (k.hasDakuten) "←${k.dakuten[2]}" else "",
                active = flickState == FlickState.UP || isDak,
                accentHex = if (isDak) "#D97706" else "#0284C7"
            )
        }
        if (k.chars.getOrElse(3) { "" }.isNotEmpty()) {
            val isDak = k.hasDakuten && flickState == FlickState.CURVE_DAKUTEN && k.dakuten.size > 3 && prevPrimaryDir == FlickState.RIGHT
            drawSlot(
                canvas, cx + slotW + gap, cy, slotW, slotH,
                label = if (isDak) k.dakuten[3] else formatChar(k.chars[3]),
                hint = if (k.hasDakuten) "↓${k.dakuten[3]}" else "",
                active = flickState == FlickState.RIGHT || isDak,
                accentHex = if (isDak) "#D97706" else "#0284C7"
            )
        }
        if (k.chars.getOrElse(4) { "" }.isNotEmpty()) {
            val isDak = k.hasDakuten && flickState == FlickState.CURVE_DAKUTEN && k.dakuten.size > 4 && prevPrimaryDir == FlickState.DOWN
            val isEnDig = mode == Mode.EN && k.isEnDigitDown
            drawSlot(
                canvas, cx, cy + slotH + gap, slotW, slotH,
                label = if (isDak) k.dakuten[4] else formatChar(k.chars[4]),
                hint = if (k.hasDakuten) "→${k.dakuten[4]}" else "",
                active = flickState == FlickState.DOWN || isDak,
                accentHex = when {
                    isDak -> "#D97706"
                    isEnDig -> "#0891B2"
                    else -> "#0284C7"
                },
                hintColorHex = if (isEnDig) "#22D3EE" else "#FBBF24"
            )
        }
        if (k.hasDakuten && k.dakuten.isNotEmpty()) {
            drawSlot(
                canvas, cx + slotW + gap, cy - slotH - gap, slotW, slotH,
                label = k.dakuten[0],
                hint = "↗濁音",
                active = flickState == FlickState.TOP_RIGHT,
                accentHex = "#D97706",
                hintColorHex = "#FBBF24"
            )
        }
    }

    private fun drawSlot(
        canvas: Canvas,
        cx: Float,
        cy: Float,
        w: Float,
        h: Float,
        label: String,
        hint: String,
        active: Boolean,
        accentHex: String,
        hintColorHex: String = "#FBBF24"
    ) {
        val rect = RectF(cx - w / 2f, cy - h / 2f, cx + w / 2f, cy + h / 2f)
        val r = dp(8f)
        if (active) {
            popupActivePaint.color = Color.parseColor(accentHex)
            canvas.drawRoundRect(rect, r, r, popupActivePaint)
        } else {
            canvas.drawRoundRect(rect, r, r, popupBgPaint)
            canvas.drawRoundRect(rect, r, r, popupStrokePaint)
        }
        popupTextPaint.textSize = dp(17f)
        canvas.drawText(label, cx, cy + (if (hint.isNotEmpty()) dp(2f) else dp(6f)), popupTextPaint)
        if (hint.isNotEmpty()) {
            popupHintPaint.textSize = dp(8.5f)
            popupHintPaint.color = if (active) Color.WHITE else Color.parseColor(hintColorHex)
            canvas.drawText(hint, cx, cy + dp(14f), popupHintPaint)
        }
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        val x = event.x
        val y = event.y

        if (isResizingHeight) {
            when (event.actionMasked) {
                MotionEvent.ACTION_MOVE -> {
                    val deltaRawY = resizeStartRawY - event.rawY
                    val deltaDp = deltaRawY / resources.displayMetrics.density
                    val nextHeight = (resizeStartHeightDp + deltaDp).coerceIn(210f, 420f)
                    if (abs(nextHeight - customHeightDp) >= 1f) {
                        customHeightDp = nextHeight
                        requestLayout()
                        onHeightChanged?.invoke()
                        invalidate()
                    }
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    isResizingHeight = false
                    topBarTouching = false
                    resizeHoldProgress = 0f
                    prefs.edit().putFloat("kb_height_dp", customHeightDp).apply()
                    invalidate()
                }
            }
            return true
        }

        if (event.actionMasked == MotionEvent.ACTION_DOWN && topBarRect.contains(x, y)) {
            if (clipToggleRect.contains(x, y)) {
                triggerHaptic()
                if (mode == Mode.CLIP) {
                    mode = prevNonOverlayMode
                } else {
                    prevNonOverlayMode = if (mode == Mode.SYM) Mode.JA else mode
                    mode = Mode.CLIP
                }
                invalidate()
                return true
            }
            topBarTouching = true
            resizeStartRawY = event.rawY
            resizeStartHeightDp = customHeightDp
            startResizeHoldTimer()
            invalidate()
            return true
        }

        if (topBarTouching) {
            when (event.actionMasked) {
                MotionEvent.ACTION_MOVE -> {
                    if (abs(event.rawY - resizeStartRawY) > dp(18f)) {
                        cancelResizeTimers()
                        topBarTouching = false
                        resizeHoldProgress = 0f
                        invalidate()
                    }
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    cancelResizeTimers()
                    topBarTouching = false
                    resizeHoldProgress = 0f
                    if (event.actionMasked == MotionEvent.ACTION_UP) {
                        for ((idx, rect) in candidateChipRects) {
                            if (rect.contains(x, y)) {
                                triggerHaptic()
                                onCandidateSelected?.invoke(idx)
                                break
                            }
                        }
                    }
                    invalidate()
                }
            }
            return true
        }

        if (mode == Mode.SYM) {
            if (event.actionMasked == MotionEvent.ACTION_UP) {
                for ((idx, rect) in symCatRects) {
                    if (rect.contains(x, y)) {
                        symCategory = idx
                        triggerHaptic()
                        invalidate()
                        return true
                    }
                }
                if (symBackRect.contains(x, y)) {
                    mode = prevNonOverlayMode
                    triggerHaptic()
                    invalidate()
                    return true
                }
                for ((sym, rect) in symItemRects) {
                    if (rect.contains(x, y)) {
                        triggerHaptic()
                        onDirectCommitText?.invoke(sym)
                        return true
                    }
                }
            }
            return true
        }

        if (mode == Mode.CLIP) {
            if (event.actionMasked == MotionEvent.ACTION_UP) {
                for ((idx, rect) in clipTabRects) {
                    if (rect.contains(x, y)) {
                        clipTab = idx
                        triggerHaptic()
                        invalidate()
                        return true
                    }
                }
                if (clipBackRect.contains(x, y)) {
                    mode = prevNonOverlayMode
                    triggerHaptic()
                    invalidate()
                    return true
                }
                if (clipActionBtnRect.contains(x, y)) {
                    triggerHaptic()
                    if (clipTab == 0) {
                        onClearClipboardHistory?.invoke()
                    } else if (clipboardItems.isNotEmpty()) {
                        val latest = clipboardItems[0]
                        if (!customSnippets.contains(latest)) {
                            customSnippets.add(0, latest)
                            prefs.edit().putString("custom_snippets", customSnippets.joinToString("\u001F")).apply()
                        }
                    }
                    invalidate()
                    return true
                }
                for ((item, rect) in clipItemRects) {
                    if (rect.contains(x, y)) {
                        triggerHaptic()
                        onDirectCommitText?.invoke(item)
                        return true
                    }
                }
            }
            return true
        }

        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                cancelRepeat()
                cancelBulkHoldTimers()
                val hit = keyRects.firstOrNull { it.second.contains(x, y) }?.first ?: return true
                activeKey = hit
                downX = x
                downY = y
                currX = x
                currY = y
                pivotX = x
                pivotY = y
                flickState = FlickState.CENTER
                prevPrimaryDir = FlickState.CENTER
                sokuonSwipeActive = false
                bulkHoldProgress = 0f
                bulkDeleteReady = false
                bulkDeleteActive = false
                bulkDeletedAccum.clear()
                spaceCursorActive = false
                trailPath.reset()
                trailPath.moveTo(x, y)
                triggerHaptic()

                if (hit.isUtility) {
                    when (hit.action) {
                        "BS" -> startBulkDeleteHoldTimer()
                        "LEFT", "RIGHT" -> startRepeat(hit.action)
                    }
                }
                invalidate()
            }

            MotionEvent.ACTION_MOVE -> {
                val ak = activeKey ?: return true
                currX = x
                currY = y
                trailPath.lineTo(x, y)

                val flickThresh = dp(flickThreshDp)
                val curveThresh = dp(flickThreshDp * 0.92f)

                if (ak.isUtility) {
                    val dx = x - downX
                    val dy = y - downY

                    if (ak.action == "BS") {
                        if (!bulkDeleteReady && !bulkDeleteActive) {
                            val enteredCenter = centerPadRect.contains(x, y)
                            if (enteredCenter && !sokuonSwipeActive) {
                                sokuonSwipeActive = true
                                cancelBulkHoldTimers()
                                triggerHaptic()
                            } else if (!enteredCenter && sokuonSwipeActive) {
                                sokuonSwipeActive = false
                            }
                            invalidate()
                            return true
                        }

                        if (bulkDeleteReady && !bulkDeleteActive && dx < -dp(14f)) {
                            bulkDeleteActive = true
                            lastBulkStepX = x
                            triggerHaptic(1.2f)
                        }
                        if (bulkDeleteActive) {
                            val stepPx = dp(16f)
                            while (lastBulkStepX - x >= stepPx) {
                                val deleted = onBulkDeleteStep?.invoke()
                                if (deleted != null) {
                                    bulkDeletedAccum.insert(0, deleted)
                                    triggerHaptic(0.8f)
                                }
                                lastBulkStepX -= stepPx
                            }
                        }
                        invalidate()
                        return true
                    }

                    if (ak.action == "SPACE") {
                        if (!spaceCursorActive && abs(dx) > dp(18f) && abs(dx) > abs(dy)) {
                            spaceCursorActive = true
                            lastCursorStepX = x
                            triggerHaptic()
                        }
                        if (spaceCursorActive) {
                            val stepPx = dp(16f)
                            while (x - lastCursorStepX >= stepPx) {
                                onMoveCursor?.invoke(1)
                                triggerHaptic(0.7f)
                                lastCursorStepX += stepPx
                            }
                            while (lastCursorStepX - x >= stepPx) {
                                onMoveCursor?.invoke(-1)
                                triggerHaptic(0.7f)
                                lastCursorStepX -= stepPx
                            }
                        }
                        invalidate()
                        return true
                    }

                    if (ak.col == 0 || ak.col == 4) {
                        val enteredCenter = centerPadRect.contains(x, y)
                        if (enteredCenter && !sokuonSwipeActive) {
                            sokuonSwipeActive = true
                            cancelRepeat()
                            triggerHaptic()
                        } else if (!enteredCenter && sokuonSwipeActive) {
                            sokuonSwipeActive = false
                        }
                    }
                    invalidate()
                    return true
                }

                val dx = x - downX
                val dy = y - downY
                val dist = hypot(dx, dy)

                if (dist < flickThresh) {
                    flickState = FlickState.CENTER
                    prevPrimaryDir = FlickState.CENTER
                    invalidate()
                    return true
                }

                if (flickState == FlickState.CURVE_DAKUTEN && ak.hasDakuten) {
                    val stillBent = when (prevPrimaryDir) {
                        FlickState.LEFT -> (y - pivotY) >= curveThresh * 0.45f
                        FlickState.UP -> (pivotX - x) >= curveThresh * 0.45f
                        FlickState.RIGHT -> (y - pivotY) >= curveThresh * 0.45f
                        FlickState.DOWN -> (x - pivotX) >= curveThresh * 0.45f
                        else -> false
                    }
                    if (!stillBent) {
                        flickState = prevPrimaryDir
                        triggerHaptic()
                    }
                    invalidate()
                    return true
                }

                if (ak.hasDakuten) {
                    when (flickState) {
                        FlickState.LEFT -> {
                            pivotX = min(pivotX, x)
                            if (y - pivotY >= curveThresh) {
                                flickState = FlickState.CURVE_DAKUTEN
                                triggerHaptic(1.25f)
                                invalidate()
                                return true
                            }
                        }
                        FlickState.UP -> {
                            pivotY = min(pivotY, y)
                            if (pivotX - x >= curveThresh) {
                                flickState = FlickState.CURVE_DAKUTEN
                                triggerHaptic(1.25f)
                                invalidate()
                                return true
                            }
                        }
                        FlickState.RIGHT -> {
                            pivotX = max(pivotX, x)
                            if (y - pivotY >= curveThresh) {
                                flickState = FlickState.CURVE_DAKUTEN
                                triggerHaptic(1.25f)
                                invalidate()
                                return true
                            }
                        }
                        FlickState.DOWN -> {
                            pivotY = max(pivotY, y)
                            if (x - pivotX >= curveThresh) {
                                flickState = FlickState.CURVE_DAKUTEN
                                triggerHaptic(1.25f)
                                invalidate()
                                return true
                            }
                        }
                        else -> {}
                    }
                }

                val angleDeg = Math.toDegrees(atan2(dy.toDouble(), dx.toDouble()))
                val nextDir = if (ak.hasDakuten && angleDeg in -72.0..-18.0) {
                    FlickState.TOP_RIGHT
                } else if (abs(dx) >= abs(dy)) {
                    if (dx < 0) FlickState.LEFT else FlickState.RIGHT
                } else {
                    if (dy < 0) FlickState.UP else FlickState.DOWN
                }

                if (nextDir != flickState) {
                    flickState = nextDir
                    if (nextDir in listOf(FlickState.LEFT, FlickState.UP, FlickState.RIGHT, FlickState.DOWN)) {
                        prevPrimaryDir = nextDir
                        pivotX = x
                        pivotY = y
                    }
                    triggerHaptic(if (nextDir == FlickState.TOP_RIGHT) 1.25f else 0.9f)
                }
                invalidate()
            }

            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                cancelRepeat()
                cancelBulkHoldTimers()
                val ak = activeKey
                if (ak != null && event.actionMasked == MotionEvent.ACTION_UP) {
                    when {
                        bulkDeleteActive -> {
                            onBulkDeleteFinished?.invoke(bulkDeletedAccum.toString())
                        }
                        bulkDeleteReady -> {
                            onBackspace?.invoke()
                        }
                        spaceCursorActive -> {
                        }
                        sokuonSwipeActive -> {
                            if (mode == Mode.JA) {
                                onJapaneseCharInput?.invoke("っ")
                            } else {
                                onDirectCommitText?.invoke("っ")
                            }
                        }
                        ak.isUtility -> {
                            handleUtilityAction(ak.action)
                        }
                        else -> {
                            val out = resolveCharacterOutput(ak)
                            if (out.isNotEmpty()) {
                                if (mode == Mode.JA && isComposingHiraganaChar(out)) {
                                    onJapaneseCharInput?.invoke(out)
                                } else {
                                    onDirectCommitText?.invoke(out)
                                }
                            }
                        }
                    }
                }
                activeKey = null
                flickState = FlickState.NONE
                sokuonSwipeActive = false
                bulkHoldProgress = 0f
                bulkDeleteReady = false
                bulkDeleteActive = false
                bulkDeletedAccum.clear()
                spaceCursorActive = false
                trailPath.reset()
                invalidate()
            }
        }
        return true
    }

    private fun isComposingHiraganaChar(ch: String): Boolean {
        if (ch.length != 1) return false
        val c = ch[0]
        return (c in '\u3041'..'\u3096') || c == 'ー'
    }

    private fun resolveCharacterOutput(k: KeyDef): String {
        if (k.chars.isEmpty()) return ""
        var ch = when (flickState) {
            FlickState.TOP_RIGHT -> if (k.hasDakuten && k.dakuten.isNotEmpty()) k.dakuten[0] else k.chars[0]
            FlickState.CURVE_DAKUTEN -> {
                val idx = when (prevPrimaryDir) {
                    FlickState.LEFT -> 1
                    FlickState.UP -> 2
                    FlickState.RIGHT -> 3
                    FlickState.DOWN -> 4
                    else -> 0
                }
                if (k.hasDakuten && k.dakuten.size > idx) k.dakuten[idx] else k.chars.getOrElse(idx) { k.chars[0] }
            }
            FlickState.LEFT -> k.chars.getOrElse(1) { k.chars[0] }
            FlickState.UP -> k.chars.getOrElse(2) { k.chars[0] }
            FlickState.RIGHT -> k.chars.getOrElse(3) { k.chars[0] }
            FlickState.DOWN -> k.chars.getOrElse(4) { k.chars[0] }
            else -> k.chars[0]
        }
        if (mode == Mode.EN && ch.length == 1 && ch[0] in 'a'..'z' && shiftNext) {
            ch = ch.uppercase()
            shiftNext = false
        }
        return ch
    }

    private fun handleUtilityAction(action: String) {
        when (action) {
            "UNDO" -> onUndo?.invoke()
            "BS" -> onBackspace?.invoke()
            "LEFT" -> onMoveCursor?.invoke(-1)
            "RIGHT" -> onMoveCursor?.invoke(1)
            "SYM" -> {
                prevNonOverlayMode = mode
                mode = Mode.SYM
            }
            "SPACE" -> {
                if (mode == Mode.JA && isComposing) {
                    onConvertTap?.invoke()
                } else {
                    onDirectCommitText?.invoke(if (mode == Mode.JA) "　" else " ")
                }
            }
            "MODE" -> {
                mode = when (mode) {
                    Mode.JA -> Mode.EN
                    Mode.EN -> Mode.NUM
                    Mode.NUM -> Mode.JA
                    Mode.SYM, Mode.CLIP -> Mode.JA
                }
            }
            "MOD" -> onModifierTap?.invoke()
            "CASE" -> {
                val toggledExisting = onCaseToggleTap?.invoke() ?: false
                if (!toggledExisting) {
                    shiftNext = !shiftNext
                }
            }
            "ENTER" -> onEnterKey?.invoke()
        }
    }

    private fun startBulkDeleteHoldTimer() {
        cancelBulkHoldTimers()
        bulkHoldStartTime = System.currentTimeMillis()
        bulkHoldProgress = 0f

        val holdDuration = longPressMs
        val holdTask = Runnable {
            if (activeKey?.action == "BS" && !sokuonSwipeActive) {
                bulkDeleteReady = true
                bulkHoldProgress = 1f
                triggerHaptic(1.4f)
                invalidate()
            }
        }
        val ticker = object : Runnable {
            override fun run() {
                if (activeKey?.action == "BS" && !bulkDeleteReady && !sokuonSwipeActive) {
                    val elapsed = System.currentTimeMillis() - bulkHoldStartTime
                    bulkHoldProgress = (elapsed.toFloat() / holdDuration).coerceIn(0f, 1f)
                    invalidate()
                    if (bulkHoldProgress < 1f) {
                        handler.postDelayed(this, 16L)
                    }
                }
            }
        }
        bulkHoldRunnable = holdTask
        bulkProgressTicker = ticker
        handler.postDelayed(holdTask, holdDuration)
        handler.post(ticker)
    }

    private fun cancelBulkHoldTimers() {
        bulkHoldRunnable?.let { handler.removeCallbacks(it) }
        bulkProgressTicker?.let { handler.removeCallbacks(it) }
        bulkHoldRunnable = null
        bulkProgressTicker = null
    }

    private fun startResizeHoldTimer() {
        cancelResizeTimers()
        resizeHoldStartTime = System.currentTimeMillis()
        resizeHoldProgress = 0f

        val holdDurationMs = max(320L, longPressMs)
        val holdTask = Runnable {
            if (topBarTouching) {
                isResizingHeight = true
                resizeHoldProgress = 1f
                triggerHaptic(1.5f)
                invalidate()
            }
        }
        val ticker = object : Runnable {
            override fun run() {
                if (topBarTouching && !isResizingHeight) {
                    val elapsed = System.currentTimeMillis() - resizeHoldStartTime
                    resizeHoldProgress = (elapsed.toFloat() / holdDurationMs).coerceIn(0f, 1f)
                    invalidate()
                    if (resizeHoldProgress < 1f) {
                        handler.postDelayed(this, 16L)
                    }
                }
            }
        }
        resizeHoldRunnable = holdTask
        resizeProgressTicker = ticker
        handler.postDelayed(holdTask, holdDurationMs)
        handler.post(ticker)
    }

    private fun cancelResizeTimers() {
        resizeHoldRunnable?.let { handler.removeCallbacks(it) }
        resizeProgressTicker?.let { handler.removeCallbacks(it) }
        resizeHoldRunnable = null
        resizeProgressTicker = null
    }

    private fun startRepeat(action: String) {
        val r = object : Runnable {
            override fun run() {
                if (activeKey != null && !sokuonSwipeActive && !bulkDeleteActive && !spaceCursorActive) {
                    when (action) {
                        "LEFT" -> onMoveCursor?.invoke(-1)
                        "RIGHT" -> onMoveCursor?.invoke(1)
                    }
                    handler.postDelayed(this, 65L)
                }
            }
        }
        repeatRunnable = r
        handler.postDelayed(r, 380L)
    }

    private fun cancelRepeat() {
        repeatRunnable?.let { handler.removeCallbacks(it) }
        repeatRunnable = null
    }

    private fun dp(v: Float): Float = v * resources.displayMetrics.density

    companion object {
        val JA_KEYS = listOf(
            KeyDef(0, 0, "戻す", isUtility = true, action = "UNDO"),
            KeyDef(0, 1, "あ", chars = listOf("あ", "い", "う", "え", "お")),
            KeyDef(0, 2, "か", subHint = "が↗ ぎ←↓", chars = listOf("か", "き", "く", "け", "こ"), dakuten = listOf("が", "ぎ", "ぐ", "げ", "ご"), hasDakuten = true),
            KeyDef(0, 3, "さ", subHint = "ざ↗ じ←↓", chars = listOf("さ", "し", "す", "せ", "そ"), dakuten = listOf("ざ", "じ", "ず", "ぜ", "ぞ"), hasDakuten = true),
            KeyDef(0, 4, "削除 ⌫", isUtility = true, action = "BS"),

            KeyDef(1, 0, "←", isUtility = true, action = "LEFT"),
            KeyDef(1, 1, "た", subHint = "だ↗ ぢ←↓", chars = listOf("た", "ち", "つ", "て", "と"), dakuten = listOf("だ", "ぢ", "づ", "で", "ど"), hasDakuten = true),
            KeyDef(1, 2, "な", chars = listOf("な", "に", "ぬ", "ね", "の")),
            KeyDef(1, 3, "は", subHint = "ば↗ び←↓", chars = listOf("は", "ひ", "ふ", "へ", "ほ"), dakuten = listOf("ば", "び", "ぶ", "べ", "ぼ"), hasDakuten = true),
            KeyDef(1, 4, "→", isUtility = true, action = "RIGHT"),

            KeyDef(2, 0, "記号", isUtility = true, action = "SYM"),
            KeyDef(2, 1, "ま", chars = listOf("ま", "み", "む", "め", "も")),
            KeyDef(2, 2, "や", chars = listOf("や", "（", "ゆ", "）", "よ")),
            KeyDef(2, 3, "ら", chars = listOf("ら", "り", "る", "れ", "ろ")),
            KeyDef(2, 4, "空白", isUtility = true, action = "SPACE"),

            KeyDef(3, 0, "あA1", isUtility = true, action = "MODE"),
            KeyDef(3, 1, "゛゜小", isUtility = true, action = "MOD"),
            KeyDef(3, 2, "わ", chars = listOf("わ", "を", "ん", "ー", "〜")),
            KeyDef(3, 3, "、。？！", chars = listOf("、", "。", "？", "！", "・")),
            KeyDef(3, 4, "確定 ↵", isUtility = true, action = "ENTER")
        )

        val EN_KEYS = listOf(
            KeyDef(0, 0, "戻す", isUtility = true, action = "UNDO"),
            KeyDef(0, 1, "@#/_", chars = listOf("@", "#", "/", "_", "1"), isEnDigitDown = true),
            KeyDef(0, 2, "abc", chars = listOf("a", "b", "c", "-", "2"), isEnDigitDown = true),
            KeyDef(0, 3, "def", chars = listOf("d", "e", "f", "+", "3"), isEnDigitDown = true),
            KeyDef(0, 4, "削除 ⌫", isUtility = true, action = "BS"),

            KeyDef(1, 0, "←", isUtility = true, action = "LEFT"),
            KeyDef(1, 1, "ghi", chars = listOf("g", "h", "i", "&", "4"), isEnDigitDown = true),
            KeyDef(1, 2, "jkl", chars = listOf("j", "k", "l", ":", "5"), isEnDigitDown = true),
            KeyDef(1, 3, "mno", chars = listOf("m", "n", "o", ";", "6"), isEnDigitDown = true),
            KeyDef(1, 4, "→", isUtility = true, action = "RIGHT"),

            KeyDef(2, 0, "記号", isUtility = true, action = "SYM"),
            KeyDef(2, 1, "pqrs", chars = listOf("p", "q", "r", "s", "7"), isEnDigitDown = true),
            KeyDef(2, 2, "tuv", chars = listOf("t", "u", "v", "*", "8"), isEnDigitDown = true),
            KeyDef(2, 3, "wxyz", chars = listOf("w", "x", "y", "z", "9"), isEnDigitDown = true),
            KeyDef(2, 4, "空白", isUtility = true, action = "SPACE"),

            KeyDef(3, 0, "あA1", isUtility = true, action = "MODE"),
            KeyDef(3, 1, "a/A", isUtility = true, action = "CASE"),
            KeyDef(3, 2, "'\"()", chars = listOf("'", "\"", "(", ")", "0"), isEnDigitDown = true),
            KeyDef(3, 3, ".,?!", chars = listOf(".", ",", "?", "!", "~")),
            KeyDef(3, 4, "確定 ↵", isUtility = true, action = "ENTER")
        )

        val NUM_KEYS = listOf(
            KeyDef(0, 0, "戻す", isUtility = true, action = "UNDO"),
            KeyDef(0, 1, "1", chars = listOf("1")),
            KeyDef(0, 2, "2", chars = listOf("2")),
            KeyDef(0, 3, "3", chars = listOf("3")),
            KeyDef(0, 4, "削除 ⌫", isUtility = true, action = "BS"),

            KeyDef(1, 0, "←", isUtility = true, action = "LEFT"),
            KeyDef(1, 1, "4", chars = listOf("4")),
            KeyDef(1, 2, "5", chars = listOf("5")),
            KeyDef(1, 3, "6", chars = listOf("6")),
            KeyDef(1, 4, "→", isUtility = true, action = "RIGHT"),

            KeyDef(2, 0, "記号", isUtility = true, action = "SYM"),
            KeyDef(2, 1, "7", chars = listOf("7")),
            KeyDef(2, 2, "8", chars = listOf("8")),
            KeyDef(2, 3, "9", chars = listOf("9")),
            KeyDef(2, 4, "空白", isUtility = true, action = "SPACE"),

            KeyDef(3, 0, "あA1", isUtility = true, action = "MODE"),
            KeyDef(3, 1, "+-*/", chars = listOf("+", "-", "*", "/", "=")),
            KeyDef(3, 2, "0", chars = listOf("0", "", "00", "", "000")),
            KeyDef(3, 3, ".,:", chars = listOf(".", ",", ":", ";", "-")),
            KeyDef(3, 4, "確定 ↵", isUtility = true, action = "ENTER")
        )

        val SYM_CATEGORIES = listOf("よく使う", "括弧・記号", "矢印・数学", "顔文字")

        val SYM_ITEMS = listOf(
            listOf("！", "？", "・", "〜", "ー", "…", "＠", "＃", "％", "＆", "＊", "／", "：；", "＿", "￥", "＄", "〒", "※", "♪", "★", "☆", "♥", "♡", "・ω・"),
            listOf("「", "」", "『", "』", "（", "）", "【", "】", "［", "］", "｛", "｝", "〈", "〉", "《", "》", "＜", "＞", "“", "”", "‘", "’", "〔", "〕"),
            listOf("→", "←", "↑", "↓", "↗", "↘", "↙", "↖", "⇒", "⇔", "＋", "－", "×", "÷", "＝", "≠", "≒", "≦", "≧", "∞", "±", "√", "°", "℃"),
            listOf("(´・ω・`)", "(^o^)", "(*^^*)", "(T_T)", "(>_<)", "(・∀・)", "m(_ _)m", "\\(^o^)/", "(^_^;)", "(-_-;)", "(o^^o)", "(・_・;)", "(*´ω`*)", "(>_<)ノ", "(^_−)−☆", "(^o^)v", "(-.-)zzZ", "(*_*)", "(・o・)", "(^^♪", "(*´∀｀)", "(；´Д｀)", "(ﾉД`)", "(^O^)／")
        )
    }
}
