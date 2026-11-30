package com.geminilive.translator.overlay

import android.content.ComponentCallbacks
import android.content.Context
import android.content.res.Configuration
import android.graphics.PixelFormat
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.util.DisplayMetrics
import android.view.Gravity
import android.view.WindowInsets
import android.view.WindowManager
import com.geminilive.translator.model.AppConfig
import com.geminilive.translator.model.MAX_OVERLAY_HEIGHT_DP
import com.geminilive.translator.model.MAX_OVERLAY_WIDTH_DP
import com.geminilive.translator.model.MIN_OVERLAY_HEIGHT_DP
import com.geminilive.translator.model.MIN_OVERLAY_WIDTH_DP
import com.geminilive.translator.model.TranslatorUiState
import kotlin.math.abs
import kotlin.math.roundToInt

/**
 * Coordinates the dual-window TYPE_APPLICATION_OVERLAY system:
 * - Window A ([SubtitleOverlayView]): translucent dark subtitle card with drag, corner resize,
 *   proportional/fixed font scaling, and FLAG_NOT_TOUCHABLE passthrough when locked.
 * - Window B ([LockPillView]): compact draggable vector padlock pill anchored near Window A's
 *   top-right corner when Window A is locked with touch-passthrough enabled.
 *
 * Faithfully persists and restores all overlay settings (position fractions, dp size, font size,
 * proportional font anchor baseline, fixed-font toggle, opacity, display mode, lock & passthrough)
 * and re-clamps both windows inside display bounds on portrait <-> landscape orientation changes.
 */
class FloatingSubtitleController(
    context: Context,
    private val callbacks: Callbacks
) {
    interface Callbacks {
        fun onTogglePlayPause()
        fun onToggleAudioSource()
        fun onSetOverlayLocked(locked: Boolean)
        fun onToggleFixedFont()
        fun onOpenFullApp()
        fun onCloseOverlay()
        fun onSwitchToMicrophoneHint()
        fun onOverlayShowFailed()
        fun onOverlayPositionCommitted(
            xFraction: Float,
            yFraction: Float
        )
        fun onOverlayResizeCommitted(
            widthDp: Float,
            heightDp: Float,
            xFraction: Float,
            yFraction: Float,
            fontSizeSp: Float,
            resetAnchor: Boolean
        )
    }

    private val appContext = context.applicationContext
    private val windowManager = appContext.getSystemService(Context.WINDOW_SERVICE) as WindowManager
    private val mainHandler = Handler(Looper.getMainLooper())

    private var mainView: SubtitleOverlayView? = null
    private var mainParams: WindowManager.LayoutParams? = null

    private var lockPillView: LockPillView? = null
    private var lockPillParams: WindowManager.LayoutParams? = null
    private var lockPillManuallyMoved: Boolean = false

    private var currentConfig: AppConfig = AppConfig()
    private var currentUiState: TranslatorUiState = TranslatorUiState()
    private var isShowing: Boolean = false

    // Active drag/resize gesture states
    private var isInteracting: Boolean = false
    private var dragStartX: Int = 0
    private var dragStartY: Int = 0
    private var pillDragStartX: Int = 0
    private var pillDragStartY: Int = 0
    private var resizeAnchor: ResizeAnchor? = null
    private var resizeFontBaseline: FontScaleBaseline? = null
    private var liveResizedFontSp: Float = currentConfig.fontSizeSp

    private val componentCallbacks = object : ComponentCallbacks {
        override fun onConfigurationChanged(newConfig: Configuration) {
            handleConfigurationChanged()
        }

        override fun onLowMemory() = Unit
    }

    private var callbacksRegistered: Boolean = false

    val isOverlayShowing: Boolean
        get() = isShowing

    fun canDrawOverlays(): Boolean = Settings.canDrawOverlays(appContext)

    fun show(config: AppConfig, uiState: TranslatorUiState): Boolean {
        val prevConfig = currentConfig
        currentConfig = config
        currentUiState = uiState
        if (!canDrawOverlays()) {
            return false
        }
        if (Looper.myLooper() == Looper.getMainLooper()) {
            showInternal(prevConfig)
            return isShowing
        }
        mainHandler.post {
            showInternal(prevConfig)
            if (!isShowing) {
                callbacks.onOverlayShowFailed()
            }
        }
        return true
    }

    fun hide() {
        runOnMainThread {
            hideInternal()
        }
    }

    fun updateConfig(config: AppConfig) {
        val prevConfig = currentConfig
        currentConfig = config
        runOnMainThread {
            if (!isShowing) return@runOnMainThread
            applyConfigInternal(prevConfig, config)
        }
    }

    fun updateUiState(uiState: TranslatorUiState) {
        currentUiState = uiState
        runOnMainThread {
            if (!isShowing) return@runOnMainThread
            mainView?.applyUiState(uiState)
        }
    }

    fun onConfigurationChanged() {
        runOnMainThread {
            handleConfigurationChanged()
        }
    }

    private fun showInternal(prevConfig: AppConfig) {
        if (!canDrawOverlays()) return
        registerConfigCallbacksIfNeeded()

        if (isShowing && mainView != null) {
            applyConfigInternal(prevConfig, currentConfig)
            mainView?.applyUiState(currentUiState)
            return
        }

        val view = SubtitleOverlayView(
            context = appContext,
            callbacks = object : SubtitleOverlayView.Callbacks {
                override fun onTogglePlayPause() = callbacks.onTogglePlayPause()
                override fun onToggleAudioSource() = callbacks.onToggleAudioSource()
                override fun onToggleLock() = callbacks.onSetOverlayLocked(!currentConfig.overlayLocked)
                override fun onToggleFixedFont() = callbacks.onToggleFixedFont()
                override fun onOpenFullApp() = callbacks.onOpenFullApp()
                override fun onCloseOverlay() = callbacks.onCloseOverlay()
                override fun onSwitchToMicrophoneHint() = callbacks.onSwitchToMicrophoneHint()

                override fun onWindowDragStart() {
                    val params = mainParams ?: return
                    isInteracting = true
                    dragStartX = params.x
                    dragStartY = params.y
                }

                override fun onWindowDragMove(dx: Int, dy: Int) {
                    val params = mainParams ?: return
                    val v = mainView ?: return
                    val (screenW, screenH) = getUsableDisplaySizePx()
                    val marginPx = dp(ResizeScaler.DEFAULT_MARGIN_DP)
                    val (clampedX, clampedY) = ResizeScaler.clampPosition(
                        x = dragStartX + dx,
                        y = dragStartY + dy,
                        width = params.width,
                        height = params.height,
                        screenWidth = screenW,
                        screenHeight = screenH,
                        margin = marginPx
                    )
                    if (params.x != clampedX || params.y != clampedY) {
                        params.x = clampedX
                        params.y = clampedY
                        safeUpdateViewLayout(v, params)
                    }
                }

                override fun onWindowDragEnd() {
                    commitPositionOnly()
                    isInteracting = false
                }

                override fun onCornerResizeStart(corner: ResizeCorner) {
                    val params = mainParams ?: return
                    val density = appContext.resources.displayMetrics.density.coerceAtLeast(1f)
                    isInteracting = true
                    liveResizedFontSp = currentConfig.fontSizeSp
                    resizeAnchor = ResizeAnchor(
                        x = params.x,
                        y = params.y,
                        width = params.width,
                        height = params.height,
                        fontSizeSp = currentConfig.fontSizeSp
                    )
                    val baseW = (currentConfig.overlayAnchorWidthDp * density).roundToInt().coerceAtLeast(1)
                    val baseH = (currentConfig.overlayAnchorHeightDp * density).roundToInt().coerceAtLeast(1)
                    resizeFontBaseline = FontScaleBaseline(
                        anchorWidth = baseW,
                        anchorHeight = baseH,
                        anchorFontSizeSp = ResizeScaler.clampFontSize(currentConfig.overlayAnchorFontSp)
                    )
                }

                override fun onCornerResizeMove(corner: ResizeCorner, dx: Int, dy: Int) {
                    val anchor = resizeAnchor ?: return
                    val params = mainParams ?: return
                    val v = mainView ?: return
                    val (screenW, screenH) = getUsableDisplaySizePx()
                    val minWPx = dp(MIN_OVERLAY_WIDTH_DP.toInt())
                    val minHPx = dp(MIN_OVERLAY_HEIGHT_DP.toInt())
                    val marginPx = dp(ResizeScaler.DEFAULT_MARGIN_DP)

                    val resized = ResizeScaler.computeCornerResize(
                        anchor = anchor,
                        corner = corner,
                        deltaX = dx,
                        deltaY = dy,
                        screenWidth = screenW,
                        screenHeight = screenH,
                        minWidth = minWPx,
                        minHeight = minHPx,
                        margin = marginPx,
                        scaleFontWithResize = currentConfig.scaleFontWithResize,
                        fontBaseline = resizeFontBaseline
                    )

                    params.x = resized.bounds.x
                    params.y = resized.bounds.y
                    params.width = resized.bounds.width
                    params.height = resized.bounds.height
                    liveResizedFontSp = resized.fontSizeSp

                    safeUpdateViewLayout(v, params)
                    v.applyLiveFontSizePreview(resized.fontSizeSp, currentConfig.scaleFontWithResize)
                }

                override fun onCornerResizeEnd(corner: ResizeCorner) {
                    resizeAnchor = null
                    resizeFontBaseline = null
                    commitResizeGeometry()
                    isInteracting = false
                }
            }
        )

        val initialBounds = computeBoundsFromConfig(currentConfig)
        val params = createOverlayLayoutParams(
            bounds = initialBounds,
            touchPassthrough = currentConfig.overlayLocked && currentConfig.lockTouchPassthrough
        )

        val added = runCatching {
            windowManager.addView(view, params)
            true
        }.getOrDefault(false)

        if (!added) {
            return
        }

        mainView = view
        mainParams = params
        isShowing = true
        lockPillManuallyMoved = false

        view.applyConfig(currentConfig)
        view.applyUiState(currentUiState)
        syncLockPillWindow()
    }

    private fun hideInternal() {
        removeLockPillWindow()
        mainView?.let { v ->
            runCatching { windowManager.removeViewImmediate(v) }
        }
        mainView = null
        mainParams = null
        isShowing = false
        isInteracting = false
        resizeAnchor = null
        resizeFontBaseline = null
        unregisterConfigCallbacksIfNeeded()
    }

    private fun applyConfigInternal(prevConfig: AppConfig, newConfig: AppConfig) {
        val view = mainView ?: return
        val params = mainParams ?: return

        view.applyConfig(newConfig)

        val wantsPassthrough = newConfig.overlayLocked && newConfig.lockTouchPassthrough
        val newFlags = computeMainWindowFlags(wantsPassthrough)
        var layoutDirty = false

        if (params.flags != newFlags) {
            params.flags = newFlags
            layoutDirty = true
        }

        val geometryChangedExternally = !isInteracting && (
            abs(prevConfig.overlayWidthDp - newConfig.overlayWidthDp) > 0.5f ||
                abs(prevConfig.overlayHeightDp - newConfig.overlayHeightDp) > 0.5f ||
                abs(prevConfig.overlayXFraction - newConfig.overlayXFraction) > 0.005f ||
                abs(prevConfig.overlayYFraction - newConfig.overlayYFraction) > 0.005f
            )

        if (geometryChangedExternally) {
            val targetBounds = computeBoundsFromConfig(newConfig)
            if (params.x != targetBounds.x ||
                params.y != targetBounds.y ||
                params.width != targetBounds.width ||
                params.height != targetBounds.height
            ) {
                params.x = targetBounds.x
                params.y = targetBounds.y
                params.width = targetBounds.width
                params.height = targetBounds.height
                layoutDirty = true
            }
        }

        if (layoutDirty) {
            safeUpdateViewLayout(view, params)
        }

        if (prevConfig.overlayLocked != newConfig.overlayLocked) {
            lockPillManuallyMoved = false
        }
        syncLockPillWindow()
    }

    private fun syncLockPillWindow() {
        val shouldShowPill = isShowing && currentConfig.overlayLocked && currentConfig.lockTouchPassthrough
        if (!shouldShowPill) {
            removeLockPillWindow()
            return
        }

        val overlayParams = mainParams ?: return
        val (screenW, screenH) = getUsableDisplaySizePx()
        val marginPx = dp(ResizeScaler.DEFAULT_MARGIN_DP)

        val existingPill = lockPillView
        val existingParams = lockPillParams
        if (existingPill != null && existingParams != null) {
            existingPill.applyOpacity(currentConfig.overlayOpacity)
            if (!lockPillManuallyMoved) {
                val (px, py) = ResizeScaler.computeUnlockPillPosition(
                    overlayBounds = OverlayBounds(
                        x = overlayParams.x,
                        y = overlayParams.y,
                        width = overlayParams.width,
                        height = overlayParams.height
                    ),
                    pillWidth = existingPill.pillSizePx,
                    pillHeight = existingPill.pillSizePx,
                    screenWidth = screenW,
                    screenHeight = screenH,
                    margin = marginPx,
                    gap = dp(6)
                )
                if (existingParams.x != px || existingParams.y != py) {
                    existingParams.x = px
                    existingParams.y = py
                    safeUpdateViewLayout(existingPill, existingParams)
                }
            }
            return
        }

        val pill = LockPillView(
            context = appContext,
            onUnlockClick = { callbacks.onSetOverlayLocked(false) },
            onDragStart = {
                val lp = lockPillParams ?: return@LockPillView
                pillDragStartX = lp.x
                pillDragStartY = lp.y
                lockPillManuallyMoved = true
            },
            onDragMove = { dx, dy ->
                val lp = lockPillParams ?: return@LockPillView
                val pv = lockPillView ?: return@LockPillView
                val (sw, sh) = getUsableDisplaySizePx()
                val m = dp(ResizeScaler.DEFAULT_MARGIN_DP)
                val (nx, ny) = ResizeScaler.clampPosition(
                    x = pillDragStartX + dx,
                    y = pillDragStartY + dy,
                    width = pv.pillSizePx,
                    height = pv.pillSizePx,
                    screenWidth = sw,
                    screenHeight = sh,
                    margin = m
                )
                if (lp.x != nx || lp.y != ny) {
                    lp.x = nx
                    lp.y = ny
                    safeUpdateViewLayout(pv, lp)
                }
            },
            onDragEnd = {}
        )
        pill.applyOpacity(currentConfig.overlayOpacity)

        val (pillX, pillY) = ResizeScaler.computeUnlockPillPosition(
            overlayBounds = OverlayBounds(
                x = overlayParams.x,
                y = overlayParams.y,
                width = overlayParams.width,
                height = overlayParams.height
            ),
            pillWidth = pill.pillSizePx,
            pillHeight = pill.pillSizePx,
            screenWidth = screenW,
            screenHeight = screenH,
            margin = marginPx,
            gap = dp(6)
        )

        val pillParams = WindowManager.LayoutParams(
            pill.pillSizePx,
            pill.pillSizePx,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            x = pillX
            y = pillY
        }

        val added = runCatching {
            windowManager.addView(pill, pillParams)
            true
        }.getOrDefault(false)

        if (added) {
            lockPillView = pill
            lockPillParams = pillParams
        }
    }

    private fun removeLockPillWindow() {
        lockPillView?.let { pill ->
            runCatching { windowManager.removeViewImmediate(pill) }
        }
        lockPillView = null
        lockPillParams = null
    }

    private fun handleConfigurationChanged() {
        if (!isShowing) return
        val view = mainView ?: return
        val params = mainParams ?: return
        val (screenW, screenH) = getUsableDisplaySizePx()
        val marginPx = dp(ResizeScaler.DEFAULT_MARGIN_DP)
        val minWPx = dp(MIN_OVERLAY_WIDTH_DP.toInt())
        val minHPx = dp(MIN_OVERLAY_HEIGHT_DP.toInt())

        val clamped = ResizeScaler.clampToScreen(
            bounds = OverlayBounds(
                x = params.x,
                y = params.y,
                width = params.width,
                height = params.height
            ),
            screenWidth = screenW,
            screenHeight = screenH,
            minWidth = minWPx,
            minHeight = minHPx,
            margin = marginPx
        )
        params.x = clamped.x
        params.y = clamped.y
        params.width = clamped.width
        params.height = clamped.height
        safeUpdateViewLayout(view, params)

        // Also re-clamp Window B (unlock padlock pill) inside the new orientation's screen bounds.
        val pill = lockPillView
        val pillParams = lockPillParams
        if (pill != null && pillParams != null) {
            val (px, py) = if (lockPillManuallyMoved) {
                ResizeScaler.clampPosition(
                    x = pillParams.x,
                    y = pillParams.y,
                    width = pill.pillSizePx,
                    height = pill.pillSizePx,
                    screenWidth = screenW,
                    screenHeight = screenH,
                    margin = marginPx
                )
            } else {
                ResizeScaler.computeUnlockPillPosition(
                    overlayBounds = clamped,
                    pillWidth = pill.pillSizePx,
                    pillHeight = pill.pillSizePx,
                    screenWidth = screenW,
                    screenHeight = screenH,
                    margin = marginPx,
                    gap = dp(6)
                )
            }
            pillParams.x = px
            pillParams.y = py
            safeUpdateViewLayout(pill, pillParams)
        }
    }

    private fun commitPositionOnly() {
        val params = mainParams ?: return
        val density = appContext.resources.displayMetrics.density.coerceAtLeast(1f)
        val (screenW, screenH) = getUsableDisplaySizePx()

        val persisted = ResizeScaler.persistBoundsToFractions(
            bounds = OverlayBounds(params.x, params.y, params.width, params.height),
            density = density,
            screenWidth = screenW,
            screenHeight = screenH,
            minWidthDp = MIN_OVERLAY_WIDTH_DP,
            maxWidthDp = MAX_OVERLAY_WIDTH_DP,
            minHeightDp = MIN_OVERLAY_HEIGHT_DP,
            maxHeightDp = MAX_OVERLAY_HEIGHT_DP,
            marginDp = ResizeScaler.DEFAULT_MARGIN_DP,
            fallbackXFraction = currentConfig.overlayXFraction,
            fallbackYFraction = currentConfig.overlayYFraction
        )

        callbacks.onOverlayPositionCommitted(
            xFraction = persisted.xFraction,
            yFraction = persisted.yFraction
        )
    }

    private fun commitResizeGeometry() {
        val params = mainParams ?: return
        val density = appContext.resources.displayMetrics.density.coerceAtLeast(1f)
        val (screenW, screenH) = getUsableDisplaySizePx()

        val persisted = ResizeScaler.persistBoundsToFractions(
            bounds = OverlayBounds(params.x, params.y, params.width, params.height),
            density = density,
            screenWidth = screenW,
            screenHeight = screenH,
            minWidthDp = MIN_OVERLAY_WIDTH_DP,
            maxWidthDp = MAX_OVERLAY_WIDTH_DP,
            minHeightDp = MIN_OVERLAY_HEIGHT_DP,
            maxHeightDp = MAX_OVERLAY_HEIGHT_DP,
            marginDp = ResizeScaler.DEFAULT_MARGIN_DP,
            fallbackXFraction = currentConfig.overlayXFraction,
            fallbackYFraction = currentConfig.overlayYFraction
        )

        val scaleWithResize = currentConfig.scaleFontWithResize
        val finalFont = if (scaleWithResize) {
            ResizeScaler.clampFontSize(liveResizedFontSp)
        } else {
            ResizeScaler.clampFontSize(currentConfig.fontSizeSp)
        }

        // Preserve overlayAnchor* during proportional resize so repeated drags never drift;
        // update overlayAnchor* when resizing in fixed-font mode so toggling back to proportional
        // starts cleanly from the newly resized box at the fixed font size.
        callbacks.onOverlayResizeCommitted(
            widthDp = persisted.widthDp,
            heightDp = persisted.heightDp,
            xFraction = persisted.xFraction,
            yFraction = persisted.yFraction,
            fontSizeSp = finalFont,
            resetAnchor = !scaleWithResize
        )
    }

    private fun computeBoundsFromConfig(config: AppConfig): OverlayBounds {
        val density = appContext.resources.displayMetrics.density.coerceAtLeast(1f)
        val (screenW, screenH) = getUsableDisplaySizePx()
        return ResizeScaler.restoreBoundsFromPersisted(
            widthDp = config.overlayWidthDp,
            heightDp = config.overlayHeightDp,
            xFraction = config.overlayXFraction,
            yFraction = config.overlayYFraction,
            density = density,
            screenWidth = screenW,
            screenHeight = screenH,
            minWidthDp = MIN_OVERLAY_WIDTH_DP,
            maxWidthDp = MAX_OVERLAY_WIDTH_DP,
            minHeightDp = MIN_OVERLAY_HEIGHT_DP,
            maxHeightDp = MAX_OVERLAY_HEIGHT_DP,
            marginDp = ResizeScaler.DEFAULT_MARGIN_DP
        )
    }

    private fun createOverlayLayoutParams(
        bounds: OverlayBounds,
        touchPassthrough: Boolean
    ): WindowManager.LayoutParams {
        return WindowManager.LayoutParams(
            bounds.width,
            bounds.height,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            computeMainWindowFlags(touchPassthrough),
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            x = bounds.x
            y = bounds.y
        }
    }

    private fun computeMainWindowFlags(touchPassthrough: Boolean): Int {
        var flags = WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
            WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL
        if (touchPassthrough) {
            flags = flags or WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE
        }
        return flags
    }

    private fun getUsableDisplaySizePx(): Pair<Int, Int> {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            val metrics = windowManager.currentWindowMetrics
            val bounds = metrics.bounds
            val insets = metrics.windowInsets.getInsetsIgnoringVisibility(
                WindowInsets.Type.systemBars() or WindowInsets.Type.displayCutout()
            )
            val usableW = (bounds.width() - insets.left - insets.right).coerceAtLeast(320)
            val usableH = (bounds.height() - insets.top - insets.bottom).coerceAtLeast(320)
            return usableW to usableH
        }
        @Suppress("DEPRECATION")
        val dm = DisplayMetrics()
        @Suppress("DEPRECATION")
        windowManager.defaultDisplay?.getMetrics(dm)
        val fallbackW = if (dm.widthPixels > 0) dm.widthPixels else appContext.resources.displayMetrics.widthPixels
        val fallbackH = if (dm.heightPixels > 0) dm.heightPixels else appContext.resources.displayMetrics.heightPixels
        return fallbackW.coerceAtLeast(320) to fallbackH.coerceAtLeast(320)
    }

    private fun safeUpdateViewLayout(view: android.view.View, params: WindowManager.LayoutParams) {
        if (!view.isAttachedToWindow) return
        runCatching {
            windowManager.updateViewLayout(view, params)
        }
    }

    private fun registerConfigCallbacksIfNeeded() {
        if (!callbacksRegistered) {
            callbacksRegistered = true
            appContext.registerComponentCallbacks(componentCallbacks)
        }
    }

    private fun unregisterConfigCallbacksIfNeeded() {
        if (callbacksRegistered) {
            callbacksRegistered = false
            runCatching { appContext.unregisterComponentCallbacks(componentCallbacks) }
        }
    }

    private fun runOnMainThread(block: () -> Unit) {
        if (Looper.myLooper() == Looper.getMainLooper()) {
            block()
        } else {
            mainHandler.post(block)
        }
    }

    private fun dp(value: Int): Int {
        val density = appContext.resources.displayMetrics.density.coerceAtLeast(1f)
        return (value * density).toInt().coerceAtLeast(1)
    }
}
