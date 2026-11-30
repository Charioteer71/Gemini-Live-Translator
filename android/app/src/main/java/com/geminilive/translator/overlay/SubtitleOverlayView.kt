package com.geminilive.translator.overlay

import android.annotation.SuppressLint
import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.text.TextUtils
import android.util.TypedValue
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.geminilive.translator.R
import com.geminilive.translator.model.AppConfig
import com.geminilive.translator.model.AudioSourceMode
import com.geminilive.translator.model.DisplayMode
import com.geminilive.translator.model.SessionStatusKind
import com.geminilive.translator.model.SubtitleEntry
import com.geminilive.translator.model.TranslatorUiState
import kotlin.math.abs
import kotlin.math.roundToInt

/**
 * Window A in the dual-window floating subtitle overlay architecture.
 * Matches the browser extension's dark glassmorphic visual design with pure Android VectorDrawable
 * icons, zero-jank RecyclerView streaming updates, anti-reflow scroll-pinning, draggable header/body,
 * and bottom-left / bottom-right corner resize handles.
 */
@SuppressLint("ViewConstructor")
class SubtitleOverlayView(
    context: Context,
    private val callbacks: Callbacks
) : FrameLayout(context) {

    interface Callbacks {
        fun onTogglePlayPause()
        fun onToggleAudioSource()
        fun onToggleLock()
        fun onToggleFixedFont()
        fun onOpenFullApp()
        fun onCloseOverlay()
        fun onSwitchToMicrophoneHint()
        fun onWindowDragStart()
        fun onWindowDragMove(dx: Int, dy: Int)
        fun onWindowDragEnd()
        fun onCornerResizeStart(corner: ResizeCorner)
        fun onCornerResizeMove(corner: ResizeCorner, dx: Int, dy: Int)
        fun onCornerResizeEnd(corner: ResizeCorner)
    }

    private val density = resources.displayMetrics.density
    private val touchSlop = ViewConfiguration.get(context).scaledTouchSlop

    // Root container & background drawables
    private val cardBackground = GradientDrawable()
    private val headerBackground = GradientDrawable()
    private val contentColumn: LinearLayout

    // Top bar (unlocked controls)
    private val headerBar: LinearLayout
    private val headerDivider: View
    private val dragIcon: ImageView
    private val statusDot: View
    private val playPauseBtn: FrameLayout
    private val playPauseBg: GradientDrawable
    private val playPauseIcon: ImageView
    private val sourceBtn: ImageView
    private val lockBtn: ImageView
    private val fixedFontChip: TextView
    private val fixedFontBg: GradientDrawable
    private val openAppBtn: ImageView
    private val closeBtn: ImageView

    // Locked-but-touchable inline unlock button (shown only when locked && !lockTouchPassthrough)
    private val inlineUnlockBtn: FrameLayout

    // Zero-audio DRM hint bar
    private val zeroAudioBanner: TextView

    // Subtitle body
    private val bodyContainer: FrameLayout
    private val recyclerView: RecyclerView
    private val layoutManager: LinearLayoutManager
    private val adapter: SubtitleAdapter
    private val emptyHintView: TextView
    private val scrollBottomPill: LinearLayout

    // Resize feedback badge & corner handles
    private val resizeBadge: TextView
    private val bottomRightGrip: CornerResizeGripView
    private val bottomLeftGrip: CornerResizeGripView

    // State caches
    private var currentConfig: AppConfig = AppConfig()
    private var currentUiState: TranslatorUiState = TranslatorUiState()
    private var isLockedMode: Boolean = false
    private var isTouchPassthrough: Boolean = true
    private var activeFontSizeSp: Float = currentConfig.fontSizeSp

    // Anti-reflow scroll-pinning state
    private var userScrolledUp: Boolean = false
    private var userInitiatedScroll: Boolean = false
    private var programmaticScroll: Boolean = false

    // Body drag state
    private var bodyDownRawX = 0f
    private var bodyDownRawY = 0f
    private var isBodyDragging = false

    init {
        clipChildren = false
        clipToPadding = false

        cardBackground.apply {
            shape = GradientDrawable.RECTANGLE
            cornerRadius = dpF(14)
            setColor(Color.argb(184, 16, 18, 27))
            setStroke(dp(1), Color.argb(36, 255, 255, 255))
        }
        background = cardBackground
        elevation = dpF(10)

        contentColumn = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            clipChildren = true
            clipToPadding = true
        }
        addView(
            contentColumn,
            LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT)
        )

        // --- Header Bar ---
        headerBackground.apply {
            shape = GradientDrawable.RECTANGLE
            cornerRadii = floatArrayOf(
                dpF(14), dpF(14),
                dpF(14), dpF(14),
                0f, 0f,
                0f, 0f
            )
            setColor(Color.argb(148, 15, 23, 42))
        }

        headerBar = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            background = headerBackground
            setPadding(dp(8), dp(5), dp(8), dp(5))
            minimumHeight = dp(36)
        }
        installHeaderDragListener(headerBar)

        dragIcon = ImageView(context).apply {
            setImageResource(R.drawable.ic_drag)
            imageTintList = ColorStateList.valueOf(Color.parseColor("#94A3B8"))
            scaleType = ImageView.ScaleType.FIT_CENTER
            contentDescription = "拖动悬浮窗"
        }
        headerBar.addView(dragIcon, LinearLayout.LayoutParams(dp(16), dp(16)).apply {
            marginEnd = dp(4)
        })

        statusDot = View(context).apply {
            background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(Color.parseColor("#94A3B8"))
            }
        }
        headerBar.addView(statusDot, LinearLayout.LayoutParams(dp(7), dp(7)).apply {
            marginEnd = dp(6)
        })

        // Play / Pause circular button
        playPauseBg = GradientDrawable().apply {
            shape = GradientDrawable.OVAL
            setColor(Color.parseColor("#EF4444"))
        }
        playPauseIcon = ImageView(context).apply {
            setImageResource(R.drawable.ic_play)
            imageTintList = ColorStateList.valueOf(Color.WHITE)
            scaleType = ImageView.ScaleType.FIT_CENTER
        }
        playPauseBtn = FrameLayout(context).apply {
            background = playPauseBg
            isClickable = true
            contentDescription = "开始或暂停翻译"
            addView(playPauseIcon, LayoutParams(dp(13), dp(13), Gravity.CENTER))
            setOnClickListener { callbacks.onTogglePlayPause() }
        }
        headerBar.addView(playPauseBtn, LinearLayout.LayoutParams(dp(26), dp(26)).apply {
            marginEnd = dp(6)
        })

        // Source toggle (Screen Audio / Microphone)
        sourceBtn = createHeaderIconButton(
            resId = R.drawable.ic_screen_audio,
            tintHex = "#38BDF8",
            description = "切换音频源"
        ) {
            callbacks.onToggleAudioSource()
        }
        headerBar.addView(sourceBtn, LinearLayout.LayoutParams(dp(28), dp(28)).apply {
            marginEnd = dp(4)
        })

        // Fixed Font Size toggle chip ("固定字号")
        fixedFontBg = GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            cornerRadius = dpF(6)
            setColor(Color.argb(24, 255, 255, 255))
            setStroke(dp(1), Color.argb(38, 255, 255, 255))
        }
        fixedFontChip = TextView(context).apply {
            text = "固定字号"
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 10.5f)
            setTextColor(Color.parseColor("#CBD5E1"))
            background = fixedFontBg
            setPadding(dp(7), dp(3), dp(7), dp(3))
            gravity = Gravity.CENTER
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
            isClickable = true
            contentDescription = "仅缩放框体固定字号开关"
            setOnClickListener { callbacks.onToggleFixedFont() }
        }
        headerBar.addView(
            fixedFontChip,
            LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply {
                marginEnd = dp(4)
            }
        )

        // Flexible drag spacer
        val spacer = View(context)
        headerBar.addView(spacer, LinearLayout.LayoutParams(0, dp(20), 1f))

        // Lock button
        lockBtn = createHeaderIconButton(
            resId = R.drawable.ic_unlock,
            tintHex = "#CBD5E1",
            description = "锁定悬浮窗"
        ) {
            callbacks.onToggleLock()
        }
        headerBar.addView(lockBtn, LinearLayout.LayoutParams(dp(28), dp(28)).apply {
            marginEnd = dp(2)
        })

        // Open Full App button
        openAppBtn = createHeaderIconButton(
            resId = R.drawable.ic_open_app,
            tintHex = "#CBD5E1",
            description = "打开主界面"
        ) {
            callbacks.onOpenFullApp()
        }
        headerBar.addView(openAppBtn, LinearLayout.LayoutParams(dp(28), dp(28)).apply {
            marginEnd = dp(2)
        })

        // Close Overlay button
        closeBtn = createHeaderIconButton(
            resId = R.drawable.ic_close,
            tintHex = "#F87171",
            description = "关闭悬浮窗"
        ) {
            callbacks.onCloseOverlay()
        }
        headerBar.addView(closeBtn, LinearLayout.LayoutParams(dp(28), dp(28)))

        contentColumn.addView(
            headerBar,
            LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            )
        )

        // Subtle divider under header
        headerDivider = View(context).apply {
            setBackgroundColor(Color.argb(24, 255, 255, 255))
        }
        contentColumn.addView(
            headerDivider,
            LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, dp(1))
        )

        // Zero-audio warning strip (shown when DRM / blocked internal playback is detected)
        zeroAudioBanner = TextView(context).apply {
            text = "未检测到屏幕音频（可能受 DRM 保护），点此切换麦克风"
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f)
            setTextColor(Color.parseColor("#FDE68A"))
            setBackgroundColor(Color.argb(175, 120, 53, 15))
            setPadding(dp(10), dp(4), dp(10), dp(4))
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
            visibility = View.GONE
            isClickable = true
            setOnClickListener { callbacks.onSwitchToMicrophoneHint() }
        }
        contentColumn.addView(
            zeroAudioBanner,
            LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            )
        )

        // --- Subtitle Body Container ---
        bodyContainer = FrameLayout(context)
        contentColumn.addView(
            bodyContainer,
            LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                0,
                1f
            )
        )

        layoutManager = LinearLayoutManager(context).apply {
            stackFromEnd = false
        }
        adapter = SubtitleAdapter(density)
        recyclerView = object : RecyclerView(context) {
            override fun onInterceptTouchEvent(e: MotionEvent): Boolean {
                if (isLockedMode) {
                    return if (isTouchPassthrough) false else super.onInterceptTouchEvent(e)
                }
                if (handleBodyDragIntercept(e)) return true
                return super.onInterceptTouchEvent(e)
            }

            @SuppressLint("ClickableViewAccessibility")
            override fun onTouchEvent(e: MotionEvent): Boolean {
                if (isLockedMode && isTouchPassthrough) return false
                if (isBodyDragging) {
                    handleBodyDragTouch(e)
                    return true
                }
                return super.onTouchEvent(e)
            }
        }.apply {
            this.layoutManager = this@SubtitleOverlayView.layoutManager
            this.adapter = this@SubtitleOverlayView.adapter
            itemAnimator = null // Zero-flicker live token streaming
            overScrollMode = View.OVER_SCROLL_NEVER
            clipToPadding = false
            setPadding(dp(12), dp(8), dp(12), dp(16))
            addOnScrollListener(object : RecyclerView.OnScrollListener() {
                override fun onScrollStateChanged(rv: RecyclerView, newState: Int) {
                    when (newState) {
                        RecyclerView.SCROLL_STATE_DRAGGING -> {
                            userInitiatedScroll = true
                            programmaticScroll = false
                        }
                        RecyclerView.SCROLL_STATE_IDLE -> {
                            if (userInitiatedScroll) {
                                updateScrollPinnedFromUserGesture()
                            }
                            userInitiatedScroll = false
                            programmaticScroll = false
                        }
                    }
                }

                override fun onScrolled(rv: RecyclerView, dx: Int, dy: Int) {
                    // Immunity against layout-reflow false scroll-up deadlock:
                    // ONLY react to actual user-initiated scrolling, never programmatic or layout passes.
                    if (programmaticScroll || !userInitiatedScroll) return
                    if (dy < 0 && rv.canScrollVertically(1)) {
                        setUserScrolledUp(true)
                    } else if (dy > 0 && isNearBottom(rv)) {
                        setUserScrolledUp(false)
                    }
                }
            })
        }

        bodyContainer.addView(
            recyclerView,
            LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT)
        )

        // Empty / initial status hint
        emptyHintView = TextView(context).apply {
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 13.5f)
            setTextColor(Color.parseColor("#CBD5E1"))
            gravity = Gravity.CENTER
            setPadding(dp(16), dp(12), dp(16), dp(12))
            setShadowLayer(3.5f, 0f, 1.5f, Color.argb(230, 0, 0, 0))
            text = "点击左上角播放按钮开始实时翻译"
        }
        installHeaderDragListener(emptyHintView)
        bodyContainer.addView(
            emptyHintView,
            LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT)
        )

        // Floating "回到最新" pill button (shown when user manually scrolled up)
        scrollBottomPill = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            background = GradientDrawable().apply {
                shape = GradientDrawable.RECTANGLE
                cornerRadius = dpF(16)
                setColor(Color.argb(228, 37, 99, 235))
                setStroke(dp(1), Color.argb(120, 56, 189, 248))
            }
            setPadding(dp(10), dp(4), dp(10), dp(4))
            visibility = View.GONE
            isClickable = true
            contentDescription = "回到最新字幕"
            elevation = dpF(4)

            val arrowIcon = ImageView(context).apply {
                setImageResource(R.drawable.ic_arrow_down)
                imageTintList = ColorStateList.valueOf(Color.WHITE)
                scaleType = ImageView.ScaleType.FIT_CENTER
            }
            addView(arrowIcon, LinearLayout.LayoutParams(dp(12), dp(12)).apply {
                marginEnd = dp(4)
            })

            val pillLabel = TextView(context).apply {
                text = "回到最新"
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f)
                setTextColor(Color.WHITE)
                typeface = Typeface.DEFAULT_BOLD
            }
            addView(pillLabel)

            setOnClickListener {
                setUserScrolledUp(false)
                scrollToBottomImmediately()
            }
        }
        bodyContainer.addView(
            scrollBottomPill,
            LayoutParams(
                LayoutParams.WRAP_CONTENT,
                LayoutParams.WRAP_CONTENT,
                Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL
            ).apply {
                bottomMargin = dp(8)
            }
        )

        // Inline unlock button for locked + non-passthrough mode (top-right inside Window A)
        inlineUnlockBtn = FrameLayout(context).apply {
            background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(Color.argb(180, 15, 23, 42))
                setStroke(dp(1), Color.argb(140, 56, 189, 248))
            }
            isClickable = true
            visibility = View.GONE
            contentDescription = "解锁悬浮窗"
            elevation = dpF(5)
            val icon = ImageView(context).apply {
                setImageResource(R.drawable.ic_lock)
                imageTintList = ColorStateList.valueOf(Color.parseColor("#38BDF8"))
                scaleType = ImageView.ScaleType.FIT_CENTER
            }
            addView(icon, LayoutParams(dp(15), dp(15), Gravity.CENTER))
            setOnClickListener { callbacks.onToggleLock() }
        }
        addView(
            inlineUnlockBtn,
            LayoutParams(dp(30), dp(30), Gravity.TOP or Gravity.END).apply {
                topMargin = dp(6)
                marginEnd = dp(6)
            }
        )

        // Live resize font-size feedback badge
        resizeBadge = TextView(context).apply {
            background = GradientDrawable().apply {
                shape = GradientDrawable.RECTANGLE
                cornerRadius = dpF(10)
                setColor(Color.argb(220, 15, 23, 42))
                setStroke(dp(1), Color.argb(140, 56, 189, 248))
            }
            setTextColor(Color.parseColor("#38BDF8"))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f)
            typeface = Typeface.DEFAULT_BOLD
            setPadding(dp(8), dp(3), dp(8), dp(3))
            visibility = View.GONE
        }
        addView(
            resizeBadge,
            LayoutParams(
                LayoutParams.WRAP_CONTENT,
                LayoutParams.WRAP_CONTENT,
                Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL
            ).apply {
                bottomMargin = dp(8)
            }
        )

        // Bottom-right corner resize grip (pure vector Canvas lines)
        bottomRightGrip = CornerResizeGripView(
            context = context,
            corner = ResizeCorner.BOTTOM_RIGHT,
            onResizeStart = {
                showResizeFeedback(activeFontSizeSp, currentConfig.scaleFontWithResize)
                callbacks.onCornerResizeStart(ResizeCorner.BOTTOM_RIGHT)
            },
            onResizeMove = { dx, dy ->
                callbacks.onCornerResizeMove(ResizeCorner.BOTTOM_RIGHT, dx, dy)
            },
            onResizeEnd = {
                hideResizeFeedback()
                callbacks.onCornerResizeEnd(ResizeCorner.BOTTOM_RIGHT)
            }
        )
        addView(
            bottomRightGrip,
            LayoutParams(dp(30), dp(30), Gravity.BOTTOM or Gravity.END)
        )

        // Bottom-left corner resize grip (pure vector Canvas lines)
        bottomLeftGrip = CornerResizeGripView(
            context = context,
            corner = ResizeCorner.BOTTOM_LEFT,
            onResizeStart = {
                showResizeFeedback(activeFontSizeSp, currentConfig.scaleFontWithResize)
                callbacks.onCornerResizeStart(ResizeCorner.BOTTOM_LEFT)
            },
            onResizeMove = { dx, dy ->
                callbacks.onCornerResizeMove(ResizeCorner.BOTTOM_LEFT, dx, dy)
            },
            onResizeEnd = {
                hideResizeFeedback()
                callbacks.onCornerResizeEnd(ResizeCorner.BOTTOM_LEFT)
            }
        )
        addView(
            bottomLeftGrip,
            LayoutParams(dp(30), dp(30), Gravity.BOTTOM or Gravity.START)
        )
    }

    /**
     * Applies updated configuration (opacity, fontSize, displayMode, lock mode, fixed-font toggle).
     */
    fun applyConfig(config: AppConfig) {
        currentConfig = config
        activeFontSizeSp = ResizeScaler.clampFontSize(config.fontSizeSp)
        isLockedMode = config.overlayLocked
        isTouchPassthrough = config.lockTouchPassthrough

        // Dynamic translucent dark card alpha
        val opacity = config.overlayOpacity.coerceIn(0.15f, 1.0f)
        val cardAlpha = (opacity * 255f).roundToInt().coerceIn(38, 255)
        cardBackground.setColor(Color.argb(cardAlpha, 16, 18, 27))
        val borderAlpha = if (isLockedMode) 22 else 38
        cardBackground.setStroke(dp(1), Color.argb(borderAlpha, 255, 255, 255))

        val headerAlpha = ((opacity * 0.85f).coerceIn(0.28f, 0.94f) * 255f).roundToInt()
        headerBackground.setColor(Color.argb(headerAlpha, 15, 23, 42))

        // Lock visibility adjustments
        if (isLockedMode) {
            headerBar.visibility = View.GONE
            headerDivider.visibility = View.GONE
            bottomRightGrip.visibility = View.GONE
            bottomLeftGrip.visibility = View.GONE
            if (isTouchPassthrough) {
                inlineUnlockBtn.visibility = View.GONE
                setUserScrolledUp(false)
                scrollBottomPill.visibility = View.GONE
            } else {
                inlineUnlockBtn.visibility = View.VISIBLE
            }
        } else {
            headerBar.visibility = View.VISIBLE
            headerDivider.visibility = View.VISIBLE
            bottomRightGrip.visibility = View.VISIBLE
            bottomLeftGrip.visibility = View.VISIBLE
            inlineUnlockBtn.visibility = View.GONE
        }
        zeroAudioBanner.visibility = if (currentUiState.zeroAudioWarning && !isLockedMode) {
            View.VISIBLE
        } else {
            View.GONE
        }

        // Fixed font size toggle chip ("固定字号")
        val isFixedFont = !config.scaleFontWithResize
        if (isFixedFont) {
            fixedFontBg.setColor(Color.argb(48, 56, 189, 248))
            fixedFontBg.setStroke(dp(1), Color.argb(145, 56, 189, 248))
            fixedFontChip.setTextColor(Color.parseColor("#38BDF8"))
            fixedFontChip.typeface = Typeface.DEFAULT_BOLD
        } else {
            fixedFontBg.setColor(Color.argb(20, 255, 255, 255))
            fixedFontBg.setStroke(dp(1), Color.argb(36, 255, 255, 255))
            fixedFontChip.setTextColor(Color.parseColor("#94A3B8"))
            fixedFontChip.typeface = Typeface.DEFAULT
        }

        // Audio source icon
        updateSourceIcon(config.audioSourceMode)

        // Update subtitle typography / display mode
        val needsFullRebind = adapter.updateStyle(
            fontSizeSp = activeFontSizeSp,
            displayMode = config.displayMode
        )
        if (needsFullRebind) {
            refreshVisibleItemTypography()
            adapter.notifyFontSizeChanged()
        }
        if (!userScrolledUp) {
            scrollToBottomImmediately()
        }
    }

    /**
     * Applies live translation session state and subtitle stream with minimal diffing for zero jank.
     */
    fun applyUiState(state: TranslatorUiState) {
        currentUiState = state

        // Play / pause button state & status dot
        when {
            state.statusKind == SessionStatusKind.CONNECTED && !state.isPaused -> {
                playPauseBg.setColor(Color.parseColor("#10B981"))
                playPauseIcon.setImageResource(R.drawable.ic_pause)
                setStatusDotColor("#10B981")
            }
            state.statusKind == SessionStatusKind.CONNECTING ||
                state.statusKind == SessionStatusKind.RECONNECTING ||
                state.statusKind == SessionStatusKind.ROTATING -> {
                playPauseBg.setColor(Color.parseColor("#F59E0B"))
                playPauseIcon.setImageResource(R.drawable.ic_pause)
                setStatusDotColor("#F59E0B")
            }
            state.statusKind == SessionStatusKind.PAUSED -> {
                playPauseBg.setColor(Color.parseColor("#EF4444"))
                playPauseIcon.setImageResource(R.drawable.ic_play)
                setStatusDotColor("#F59E0B")
            }
            state.statusKind == SessionStatusKind.ERROR -> {
                playPauseBg.setColor(Color.parseColor("#EF4444"))
                playPauseIcon.setImageResource(R.drawable.ic_play)
                setStatusDotColor("#F87171")
            }
            else -> {
                playPauseBg.setColor(Color.parseColor("#EF4444"))
                playPauseIcon.setImageResource(R.drawable.ic_play)
                setStatusDotColor("#94A3B8")
            }
        }

        updateSourceIcon(state.audioSourceMode)

        // Zero-audio DRM warning strip
        zeroAudioBanner.visibility = if (state.zeroAudioWarning && !isLockedMode) {
            View.VISIBLE
        } else {
            View.GONE
        }

        // Build bounded overlay item list (tail + active streaming entry)
        val tail = if (state.entries.size > MAX_OVERLAY_ENTRIES) {
            state.entries.subList(state.entries.size - MAX_OVERLAY_ENTRIES, state.entries.size)
        } else {
            state.entries
        }

        val combined = ArrayList<SubtitleEntry>(tail.size + 1)
        combined.addAll(tail)
        val streaming = state.streamingEntry
        if (streaming != null && (streaming.original.isNotBlank() || streaming.translation.isNotBlank())) {
            combined.add(streaming)
        }

        if (combined.isEmpty()) {
            emptyHintView.visibility = View.VISIBLE
            emptyHintView.text = when {
                state.zeroAudioWarning -> "未检测到屏幕音频（可能受 DRM 限制），可点击上方图标切换麦克风"
                state.statusKind == SessionStatusKind.ERROR -> state.errorMessage ?: state.statusMessage
                state.statusKind == SessionStatusKind.CONNECTING -> "正在连接 Gemini Live..."
                state.statusKind == SessionStatusKind.RECONNECTING -> state.statusMessage
                state.statusKind == SessionStatusKind.PAUSED -> "已暂停翻译"
                state.isRunning -> "实时监听中，等待语音输入..."
                else -> "点击左上角播放按钮开始实时翻译"
            }
        } else {
            emptyHintView.visibility = View.GONE
        }

        adapter.submitItems(combined)

        if (!userScrolledUp || (isLockedMode && isTouchPassthrough)) {
            scrollToBottomImmediately()
        }
    }

    /**
     * Ultra-fast 60fps font size update invoked continuously during corner-drag resize.
     */
    fun applyLiveFontSizePreview(fontSizeSp: Float, scaleFontWithResize: Boolean) {
        val clamped = ResizeScaler.clampFontSize(fontSizeSp)
        activeFontSizeSp = clamped
        adapter.updateStyle(clamped, currentConfig.displayMode)
        refreshVisibleItemTypography()
        showResizeFeedback(clamped, scaleFontWithResize)
        if (!userScrolledUp) {
            scrollToBottomImmediately()
        }
    }

    private fun showResizeFeedback(fontSizeSp: Float, scaleFontWithResize: Boolean) {
        val formatted = if (fontSizeSp % 1f == 0f) {
            "${fontSizeSp.toInt()}sp"
        } else {
            String.format(java.util.Locale.US, "%.1fsp", fontSizeSp)
        }
        resizeBadge.text = if (scaleFontWithResize) "字号 $formatted" else "固定字号 $formatted"
        resizeBadge.visibility = View.VISIBLE
    }

    private fun hideResizeFeedback() {
        resizeBadge.visibility = View.GONE
    }

    private fun refreshVisibleItemTypography() {
        for (i in 0 until recyclerView.childCount) {
            val child = recyclerView.getChildAt(i)
            val holder = recyclerView.getChildViewHolder(child) as? SubtitleAdapter.SubtitleViewHolder
            holder?.applyFontSize(activeFontSizeSp)
        }
    }

    private fun updateSourceIcon(mode: AudioSourceMode) {
        if (mode == AudioSourceMode.MICROPHONE) {
            sourceBtn.setImageResource(R.drawable.ic_mic)
            sourceBtn.imageTintList = ColorStateList.valueOf(Color.parseColor("#34D399"))
            sourceBtn.contentDescription = "当前：麦克风（点击切换屏幕音频）"
        } else {
            sourceBtn.setImageResource(R.drawable.ic_screen_audio)
            sourceBtn.imageTintList = ColorStateList.valueOf(Color.parseColor("#38BDF8"))
            sourceBtn.contentDescription = "当前：屏幕音频（点击切换麦克风）"
        }
    }

    private fun setStatusDotColor(hex: String) {
        (statusDot.background as? GradientDrawable)?.setColor(Color.parseColor(hex))
    }

    private fun setUserScrolledUp(scrolledUp: Boolean) {
        val effective = scrolledUp && !(isLockedMode && isTouchPassthrough)
        if (userScrolledUp != effective) {
            userScrolledUp = effective
        }
        scrollBottomPill.visibility = if (effective && adapter.itemCount > 0) {
            View.VISIBLE
        } else {
            View.GONE
        }
    }

    private fun updateScrollPinnedFromUserGesture() {
        if (isNearBottom(recyclerView)) {
            setUserScrolledUp(false)
        } else if (recyclerView.canScrollVertically(1)) {
            setUserScrolledUp(true)
        }
    }

    private fun isNearBottom(rv: RecyclerView): Boolean {
        val range = rv.computeVerticalScrollRange()
        val extent = rv.computeVerticalScrollExtent()
        val offset = rv.computeVerticalScrollOffset()
        if (range <= extent) return true
        val distanceFromBottom = (range - extent) - offset
        return distanceFromBottom <= dp(24)
    }

    private fun scrollToBottomImmediately() {
        val count = adapter.itemCount
        if (count <= 0) return
        recyclerView.post {
            if (userScrolledUp && !(isLockedMode && isTouchPassthrough)) return@post
            val lastIndex = adapter.itemCount - 1
            if (lastIndex < 0) return@post
            programmaticScroll = true
            layoutManager.scrollToPositionWithOffset(lastIndex, -1_000_000)
            recyclerView.post { programmaticScroll = false }
        }
    }

    private fun createHeaderIconButton(
        resId: Int,
        tintHex: String,
        description: String,
        onClick: () -> Unit
    ): ImageView {
        return ImageView(context).apply {
            setImageResource(resId)
            imageTintList = ColorStateList.valueOf(Color.parseColor(tintHex))
            scaleType = ImageView.ScaleType.FIT_CENTER
            setPadding(dp(5), dp(5), dp(5), dp(5))
            isClickable = true
            contentDescription = description
            setOnClickListener { onClick() }
        }
    }

    @SuppressLint("ClickableViewAccessibility")
    private fun installHeaderDragListener(targetView: View) {
        var downX = 0f
        var downY = 0f
        var dragging = false
        targetView.setOnTouchListener { _, event ->
            if (isLockedMode) return@setOnTouchListener false
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    downX = event.rawX
                    downY = event.rawY
                    dragging = false
                    true
                }
                MotionEvent.ACTION_MOVE -> {
                    val dx = (event.rawX - downX).toInt()
                    val dy = (event.rawY - downY).toInt()
                    if (!dragging && (abs(dx) > touchSlop || abs(dy) > touchSlop)) {
                        dragging = true
                        callbacks.onWindowDragStart()
                    }
                    if (dragging) {
                        callbacks.onWindowDragMove(dx, dy)
                    }
                    true
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    if (dragging) {
                        dragging = false
                        callbacks.onWindowDragEnd()
                    }
                    true
                }
                else -> false
            }
        }
    }

    private fun handleBodyDragIntercept(event: MotionEvent): Boolean {
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                bodyDownRawX = event.rawX
                bodyDownRawY = event.rawY
                isBodyDragging = false
            }
            MotionEvent.ACTION_MOVE -> {
                val dx = (event.rawX - bodyDownRawX).toInt()
                val dy = (event.rawY - bodyDownRawY).toInt()
                val canScrollVertically = recyclerView.canScrollVertically(1) || recyclerView.canScrollVertically(-1)
                val movedEnough = abs(dx) > touchSlop || abs(dy) > touchSlop
                val mostlyHorizontal = abs(dx) > touchSlop && abs(dx) > abs(dy) * 1.4f
                if (movedEnough && (!canScrollVertically || mostlyHorizontal)) {
                    isBodyDragging = true
                    callbacks.onWindowDragStart()
                    callbacks.onWindowDragMove(dx, dy)
                    return true
                }
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                if (isBodyDragging) {
                    isBodyDragging = false
                    callbacks.onWindowDragEnd()
                }
            }
        }
        return false
    }

    private fun handleBodyDragTouch(event: MotionEvent) {
        when (event.actionMasked) {
            MotionEvent.ACTION_MOVE -> {
                val dx = (event.rawX - bodyDownRawX).toInt()
                val dy = (event.rawY - bodyDownRawY).toInt()
                callbacks.onWindowDragMove(dx, dy)
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                isBodyDragging = false
                callbacks.onWindowDragEnd()
            }
        }
    }

    private fun dp(value: Int): Int = (value * density).toInt().coerceAtLeast(1)
    private fun dpF(value: Int): Float = value * density

    /**
     * Pure Canvas vector corner resize handle (bottom-right or bottom-left).
     */
    @SuppressLint("ViewConstructor")
    private class CornerResizeGripView(
        context: Context,
        private val corner: ResizeCorner,
        private val onResizeStart: () -> Unit,
        private val onResizeMove: (dx: Int, dy: Int) -> Unit,
        private val onResizeEnd: () -> Unit
    ) : View(context) {

        private val density = resources.displayMetrics.density
        private val strokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeWidth = 2.0f * density
            strokeCap = Paint.Cap.ROUND
            strokeJoin = Paint.Join.ROUND
            color = Color.argb(128, 226, 232, 240)
        }
        private val accentPath = Path()

        private var downRawX = 0f
        private var downRawY = 0f
        private var isResizing = false

        init {
            contentDescription = if (corner == ResizeCorner.BOTTOM_RIGHT) {
                "拖动右下角缩放悬浮窗"
            } else {
                "拖动左下角缩放悬浮窗"
            }
        }

        override fun onDraw(canvas: Canvas) {
            super.onDraw(canvas)
            val pad = 6f * density
            val w = width.toFloat()
            val h = height.toFloat()
            accentPath.reset()

            if (corner == ResizeCorner.BOTTOM_RIGHT) {
                // Crisp vector L-bracket + diagonal grip line
                accentPath.moveTo(w - pad - 10f * density, h - pad)
                accentPath.lineTo(w - pad, h - pad)
                accentPath.lineTo(w - pad, h - pad - 10f * density)
                canvas.drawPath(accentPath, strokePaint)

                canvas.drawLine(
                    w - pad - 9f * density,
                    h - pad - 3f * density,
                    w - pad - 3f * density,
                    h - pad - 9f * density,
                    strokePaint
                )
            } else {
                // Mirrored bottom-left vector L-bracket + diagonal grip line
                accentPath.moveTo(pad + 10f * density, h - pad)
                accentPath.lineTo(pad, h - pad)
                accentPath.lineTo(pad, h - pad - 10f * density)
                canvas.drawPath(accentPath, strokePaint)

                canvas.drawLine(
                    pad + 9f * density,
                    h - pad - 3f * density,
                    pad + 3f * density,
                    h - pad - 9f * density,
                    strokePaint
                )
            }
        }

        @SuppressLint("ClickableViewAccessibility")
        override fun onTouchEvent(event: MotionEvent): Boolean {
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    downRawX = event.rawX
                    downRawY = event.rawY
                    isResizing = true
                    strokePaint.color = Color.parseColor("#38BDF8")
                    invalidate()
                    parent?.requestDisallowInterceptTouchEvent(true)
                    onResizeStart()
                    return true
                }
                MotionEvent.ACTION_MOVE -> {
                    if (isResizing) {
                        val dx = (event.rawX - downRawX).toInt()
                        val dy = (event.rawY - downRawY).toInt()
                        onResizeMove(dx, dy)
                    }
                    return true
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    if (isResizing) {
                        isResizing = false
                        strokePaint.color = Color.argb(128, 226, 232, 240)
                        invalidate()
                        parent?.requestDisallowInterceptTouchEvent(false)
                        onResizeEnd()
                    }
                    return true
                }
            }
            return super.onTouchEvent(event)
        }
    }

    /**
     * Zero-jank RecyclerView adapter for floating subtitles.
     */
    private class SubtitleAdapter(
        private val density: Float
    ) : RecyclerView.Adapter<SubtitleAdapter.SubtitleViewHolder>() {

        private val items = ArrayList<SubtitleEntry>(MAX_OVERLAY_ENTRIES + 1)
        private var fontSizeSp: Float = 16f
        private var displayMode: DisplayMode = DisplayMode.BILINGUAL

        fun updateStyle(fontSizeSp: Float, displayMode: DisplayMode): Boolean {
            val fontChanged = abs(this.fontSizeSp - fontSizeSp) > 0.05f
            val modeChanged = this.displayMode != displayMode
            this.fontSizeSp = fontSizeSp
            this.displayMode = displayMode
            if (modeChanged) {
                notifyDataSetChanged()
                return false
            }
            return fontChanged
        }

        fun notifyFontSizeChanged() {
            if (items.isNotEmpty()) {
                notifyItemRangeChanged(0, items.size, PAYLOAD_TEXT)
            }
        }

        fun submitItems(newItems: List<SubtitleEntry>) {
            val oldSize = items.size
            val newSize = newItems.size

            // Fast path: live streaming update on the last item only
            if (oldSize == newSize && oldSize > 0) {
                val lastIdx = oldSize - 1
                var prefixIdentical = true
                for (i in 0 until lastIdx) {
                    if (items[i] != newItems[i]) {
                        prefixIdentical = false
                        break
                    }
                }
                if (prefixIdentical) {
                    if (items[lastIdx] != newItems[lastIdx]) {
                        items[lastIdx] = newItems[lastIdx]
                        notifyItemChanged(lastIdx, PAYLOAD_TEXT)
                    }
                    return
                }
            }

            // Fast path: appended exactly one new item (e.g., streaming started or committed)
            if (newSize == oldSize + 1 && oldSize > 0) {
                var prefixIdentical = true
                for (i in 0 until oldSize) {
                    if (items[i] != newItems[i]) {
                        prefixIdentical = false
                        break
                    }
                }
                if (prefixIdentical) {
                    items.add(newItems.last())
                    notifyItemInserted(oldSize)
                    return
                }
            }

            items.clear()
            items.addAll(newItems)
            notifyDataSetChanged()
        }

        override fun getItemCount(): Int = items.size

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): SubtitleViewHolder {
            val ctx = parent.context
            val row = LinearLayout(ctx).apply {
                orientation = LinearLayout.HORIZONTAL
                layoutParams = RecyclerView.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT
                ).apply {
                    bottomMargin = (7 * density).toInt()
                }
            }

            val accentBar = View(ctx).apply {
                setBackgroundColor(Color.parseColor("#38BDF8"))
                visibility = View.GONE
            }
            row.addView(
                accentBar,
                LinearLayout.LayoutParams(
                    (3 * density).toInt().coerceAtLeast(2),
                    LinearLayout.LayoutParams.MATCH_PARENT
                ).apply {
                    marginEnd = (7 * density).toInt()
                }
            )

            val textCol = LinearLayout(ctx).apply {
                orientation = LinearLayout.VERTICAL
            }
            row.addView(
                textCol,
                LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
            )

            val origView = TextView(ctx).apply {
                setTextColor(Color.parseColor("#CBD5E1"))
                setLineSpacing(0f, 1.24f)
                setShadowLayer(3.0f, 0f, 1.5f, Color.argb(228, 0, 0, 0))
            }
            textCol.addView(
                origView,
                LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                ).apply {
                    bottomMargin = (2 * density).toInt()
                }
            )

            val transView = TextView(ctx).apply {
                setTextColor(Color.WHITE)
                typeface = Typeface.DEFAULT_BOLD
                setLineSpacing(0f, 1.28f)
                setShadowLayer(4.0f, 0f, 2.0f, Color.argb(235, 0, 0, 0))
            }
            textCol.addView(
                transView,
                LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                )
            )

            return SubtitleViewHolder(row, accentBar, origView, transView)
        }

        override fun onBindViewHolder(holder: SubtitleViewHolder, position: Int) {
            holder.bind(items[position], fontSizeSp, displayMode)
        }

        override fun onBindViewHolder(
            holder: SubtitleViewHolder,
            position: Int,
            payloads: MutableList<Any>
        ) {
            if (payloads.isNotEmpty()) {
                holder.bind(items[position], fontSizeSp, displayMode)
            } else {
                super.onBindViewHolder(holder, position, payloads)
            }
        }

        class SubtitleViewHolder(
            itemView: View,
            private val accentBar: View,
            private val origView: TextView,
            private val transView: TextView
        ) : RecyclerView.ViewHolder(itemView) {

            fun bind(entry: SubtitleEntry, fontSizeSp: Float, displayMode: DisplayMode) {
                val isStreaming = !entry.isFinal
                accentBar.visibility = if (isStreaming) View.VISIBLE else View.GONE
                transView.setTextColor(
                    if (isStreaming) Color.parseColor("#67E8F9") else Color.WHITE
                )

                val hasOrig = entry.original.isNotBlank()
                val hasTrans = entry.translation.isNotBlank()

                when (displayMode) {
                    DisplayMode.BILINGUAL -> {
                        origView.visibility = if (hasOrig) View.VISIBLE else View.GONE
                        origView.text = entry.original
                        transView.visibility = if (hasTrans) View.VISIBLE else View.GONE
                        transView.text = entry.translation
                    }
                    DisplayMode.TRANS_ONLY -> {
                        origView.visibility = View.GONE
                        if (hasTrans) {
                            transView.visibility = View.VISIBLE
                            transView.text = entry.translation
                        } else if (hasOrig) {
                            // While waiting for first translated token on live entry, keep gentle fallback
                            transView.visibility = View.VISIBLE
                            transView.text = entry.original
                        } else {
                            transView.visibility = View.GONE
                        }
                    }
                    DisplayMode.ORIG_ONLY -> {
                        transView.visibility = View.GONE
                        origView.visibility = if (hasOrig) View.VISIBLE else View.GONE
                        origView.text = entry.original
                    }
                }

                applyFontSize(fontSizeSp)
            }

            fun applyFontSize(fontSizeSp: Float) {
                val transSize = ResizeScaler.clampFontSize(fontSizeSp)
                val origSize = (transSize * 0.78f).coerceIn(11f, 26f)
                transView.setTextSize(TypedValue.COMPLEX_UNIT_SP, transSize)
                origView.setTextSize(TypedValue.COMPLEX_UNIT_SP, origSize)
            }
        }

        companion object {
            private const val PAYLOAD_TEXT = "text"
        }
    }

    companion object {
        private const val MAX_OVERLAY_ENTRIES = 40
    }
}
