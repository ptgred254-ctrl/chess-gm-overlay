package com.chessgm.overlay.overlay

import android.animation.ValueAnimator
import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.RectF
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.view.Gravity
import android.view.LayoutInflater
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import android.view.animation.DecelerateInterpolator
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import com.chessgm.overlay.R
import com.chessgm.overlay.engine.ChessMove
import com.chessgm.overlay.engine.Side
import kotlin.math.abs

/**
 * Quản lý Nút hỗ trợ nổi (Floating Button), thanh menu gọn và lớp phủ 2 mũi tên xuyên chạm.
 * Tuân thủ chặt FLAG_NOT_TOUCHABLE & FLAG_NOT_FOCUSABLE cho lớp phủ Canvas.
 */
class FloatingOverlayController(
    private val context: Context,
    private val callbacks: Callbacks
) {
    interface Callbacks {
        fun onToggleAutoWatch()
        fun onCopyFen()
        fun onToggleTurn()
        fun onToggleArrows()
        fun onCloseOverlay()
    }

    private val windowManager = context.getSystemService(Context.WINDOW_SERVICE) as WindowManager
    private val density = context.resources.displayMetrics.density

    private var arrowOverlayView: DualArrowOverlayView? = null
    private var buttonRootView: View? = null
    private var menuRootView: View? = null

    private var buttonParams: WindowManager.LayoutParams? = null
    private var menuParams: WindowManager.LayoutParams? = null
    private var isMenuOpen = false
    private var isShowing = false

    // View references bên trong nút & menu
    private var statusDotView: View? = null
    private var menuWatchDot: View? = null
    private var menuWatchText: TextView? = null
    private var menuTurnText: TextView? = null
    private var menuArrowsText: TextView? = null

    private val overlayWindowType: Int
        get() = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
        } else {
            @Suppress("DEPRECATION")
            WindowManager.LayoutParams.TYPE_PHONE
        }

    @SuppressLint("ClickableViewAccessibility", "InflateParams")
    fun show() {
        if (isShowing) return
        val inflater = LayoutInflater.from(context)

        // 1) Lớp phủ Canvas vẽ 2 mũi tên — xuyên hoàn toàn thao tác chạm
        val arrowView = DualArrowOverlayView(context)
        val arrowParams = WindowManager.LayoutParams(
            WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.MATCH_PARENT,
            overlayWindowType,
            WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
                WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.START
        }

        // 2) Nút tròn bán trong suốt ở mép màn hình
        val btnView = inflater.inflate(R.layout.overlay_floating_button, null)
        statusDotView = btnView.findViewById(R.id.dot_status)
        val iconBtn = btnView.findViewById<ImageView>(R.id.iv_floating_icon)
        iconBtn.alpha = 0.92f

        val sizePx = (48 * density).toInt()
        val displayW = context.resources.displayMetrics.widthPixels
        val displayH = context.resources.displayMetrics.heightPixels

        val btnLp = WindowManager.LayoutParams(
            sizePx,
            sizePx,
            overlayWindowType,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            x = displayW - sizePx - (8 * density).toInt()
            y = (displayH * 0.38f).toInt()
        }

        attachDragBehavior(btnView, btnLp, sizePx, displayW, displayH)

        // 3) Menu popup gọn khi chạm vào nút nổi
        val menuView = inflater.inflate(R.layout.overlay_floating_menu, null)
        menuWatchDot = menuView.findViewById(R.id.dot_menu_watch)
        menuWatchText = menuView.findViewById(R.id.tv_menu_watch)
        menuTurnText = menuView.findViewById(R.id.tv_menu_turn)
        menuArrowsText = menuView.findViewById(R.id.tv_menu_arrows)

        menuView.findViewById<LinearLayout>(R.id.btn_menu_watch).setOnClickListener {
            callbacks.onToggleAutoWatch()
        }
        menuView.findViewById<LinearLayout>(R.id.btn_menu_copy_fen).setOnClickListener {
            callbacks.onCopyFen()
            setMenuOpen(false)
        }
        menuView.findViewById<LinearLayout>(R.id.btn_menu_turn).setOnClickListener {
            callbacks.onToggleTurn()
        }
        menuView.findViewById<LinearLayout>(R.id.btn_menu_arrows).setOnClickListener {
            callbacks.onToggleArrows()
        }
        menuView.findViewById<LinearLayout>(R.id.btn_menu_close).setOnClickListener {
            setMenuOpen(false)
            callbacks.onCloseOverlay()
        }

        val mLp = WindowManager.LayoutParams(
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.WRAP_CONTENT,
            overlayWindowType,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.START
        }
        menuView.visibility = View.GONE

        windowManager.addView(arrowView, arrowParams)
        windowManager.addView(btnView, btnLp)
        windowManager.addView(menuView, mLp)

        arrowOverlayView = arrowView
        buttonRootView = btnView
        menuRootView = menuView
        buttonParams = btnLp
        menuParams = mLp
        isShowing = true
    }

    @SuppressLint("ClickableViewAccessibility")
    private fun attachDragBehavior(
        view: View,
        lp: WindowManager.LayoutParams,
        sizePx: Int,
        displayW: Int,
        displayH: Int
    ) {
        var initialX = 0
        var initialY = 0
        var touchX = 0f
        var touchY = 0f
        var isDragging = false

        view.setOnTouchListener { _, event ->
            when (event.action) {
                MotionEvent.ACTION_DOWN -> {
                    initialX = lp.x
                    initialY = lp.y
                    touchX = event.rawX
                    touchY = event.rawY
                    isDragging = false
                    true
                }
                MotionEvent.ACTION_MOVE -> {
                    val dx = (event.rawX - touchX).toInt()
                    val dy = (event.rawY - touchY).toInt()
                    if (abs(dx) > 10 || abs(dy) > 10) {
                        isDragging = true
                        if (isMenuOpen) setMenuOpen(false)
                        lp.x = (initialX + dx).coerceIn(0, displayW - sizePx)
                        lp.y = (initialY + dy).coerceIn((32 * density).toInt(), displayH - sizePx - (48 * density).toInt())
                        safeUpdateLayout(view, lp)
                    }
                    true
                }
                MotionEvent.ACTION_UP -> {
                    if (!isDragging) {
                        setMenuOpen(!isMenuOpen)
                    } else {
                        // Tự hút nhẹ vào mép gần nhất để không che bàn cờ
                        val targetX = if (lp.x + sizePx / 2 < displayW / 2) {
                            (8 * density).toInt()
                        } else {
                            displayW - sizePx - (8 * density).toInt()
                        }
                        val startX = lp.x
                        ValueAnimator.ofInt(startX, targetX).apply {
                            duration = 180L
                            interpolator = DecelerateInterpolator()
                            addUpdateListener { va ->
                                lp.x = va.animatedValue as Int
                                safeUpdateLayout(view, lp)
                            }
                            start()
                        }
                    }
                    true
                }
                else -> false
            }
        }
    }

    private fun setMenuOpen(open: Boolean) {
        val menu = menuRootView ?: return
        val mLp = menuParams ?: return
        val bLp = buttonParams ?: return
        isMenuOpen = open
        if (!open) {
            menu.visibility = View.GONE
            return
        }

        val displayW = context.resources.displayMetrics.widthPixels
        val menuWidthPx = (196 * density).toInt()
        val btnSizePx = (48 * density).toInt()

        mLp.x = if (bLp.x > displayW / 2) {
            (bLp.x - menuWidthPx - (8 * density).toInt()).coerceAtLeast((8 * density).toInt())
        } else {
            (bLp.x + btnSizePx + (8 * density).toInt()).coerceAtMost(displayW - menuWidthPx - (8 * density).toInt())
        }
        mLp.y = (bLp.y - (32 * density).toInt()).coerceAtLeast((36 * density).toInt())
        menu.visibility = View.VISIBLE
        safeUpdateLayout(menu, mLp)
    }

    fun updateStateUi(
        autoWatchOn: Boolean,
        activeTurn: Side,
        arrowsVisible: Boolean,
        isBlackPerspective: Boolean
    ) {
        val dotColor = if (autoWatchOn) Color.parseColor("#22C55E") else Color.parseColor("#64748B")
        setCircleDotColor(statusDotView, dotColor)
        setCircleDotColor(menuWatchDot, dotColor)
        menuWatchText?.text = if (autoWatchOn) "Auto-Watch: BẬT" else "Auto-Watch: TẮT"
        menuTurnText?.text = "Lượt đi: ${activeTurn.labelVi}"
        menuArrowsText?.text = if (arrowsVisible) "Ẩn mũi tên" else "Hiện mũi tên"
        arrowOverlayView?.setArrowsVisible(arrowsVisible)
        arrowOverlayView?.setFlipped(isBlackPerspective)
    }

    fun updateBoardAndMoves(
        boardRect: RectF,
        maiaMove: ChessMove?,
        engineMove: ChessMove?,
        showFrame: Boolean = false
    ) {
        arrowOverlayView?.setBoardFrame(boardRect, showFrame)
        arrowOverlayView?.setMoves(maiaMove, engineMove, animate = true)
    }

    fun clearArrows() {
        arrowOverlayView?.clearMoves()
    }

    private fun setCircleDotColor(view: View?, color: Int) {
        if (view == null) return
        val bg = (view.background as? GradientDrawable) ?: GradientDrawable().apply {
            shape = GradientDrawable.OVAL
        }
        bg.setColor(color)
        view.background = bg
    }

    private fun safeUpdateLayout(view: View, lp: WindowManager.LayoutParams) {
        try {
            if (view.isAttachedToWindow) {
                windowManager.updateViewLayout(view, lp)
            }
        } catch (_: Exception) {
        }
    }

    fun hide() {
        if (!isShowing) return
        isMenuOpen = false
        try { arrowOverlayView?.let { windowManager.removeView(it) } } catch (_: Exception) {}
        try { buttonRootView?.let { windowManager.removeView(it) } } catch (_: Exception) {}
        try { menuRootView?.let { windowManager.removeView(it) } } catch (_: Exception) {}
        arrowOverlayView = null
        buttonRootView = null
        menuRootView = null
        buttonParams = null
        menuParams = null
        isShowing = false
    }
}
