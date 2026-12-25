package dev.porthub

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.util.TypedValue
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import android.widget.Button
import android.widget.LinearLayout
import android.widget.TextView

/**
 * A small card that floats over a semi-automatic port and shows the next step to finish its setup
 * ("Pick Internal storage › PortHub › Celeste"), so the player doesn't have to remember them. Needs Android's
 * "Display over other apps" permission; the player turns it on from the game page. Drag it anywhere; it goes
 * away with Done or ×.
 */
object StepOverlay {
    private const val PREFS = "step_overlay"
    private const val KEY_ON = "on"

    private var view: View? = null

    fun canShow(context: Context): Boolean = Settings.canDrawOverlays(context)

    /** The player wants the card (default on once the permission is there). */
    fun enabled(context: Context): Boolean =
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getBoolean(KEY_ON, true)

    fun setEnabled(context: Context, on: Boolean) =
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putBoolean(KEY_ON, on).apply()

    /**
     * The steps worth floating over the port: "Open X with Launch below." steps are left out (the port is
     * already open by then), and the phrase is dropped from steps that say more.
     */
    fun overlaySteps(steps: List<String>): List<String> =
        steps.filterNot { Regex("""^Open .+ with Launch below\.$""").matches(it) }
            .map { it.replace(" with Launch below", "") }

    /** Shows [steps] for [portName] over whatever is on screen, replacing a card already up. */
    fun show(context: Context, portName: String, steps: List<String>) {
        val app = context.applicationContext
        if (steps.isEmpty() || !canShow(app) || !enabled(app)) {
            dev.porthub.diagnostics.Log.i("StepOverlay", "not shown: steps=${steps.size} canShow=${canShow(app)} enabled=${enabled(app)}")
            return
        }
        // A short delay so the port's own window is in front first.
        Handler(Looper.getMainLooper()).postDelayed({ attach(app, portName, steps) }, 600)
    }

    fun hide(context: Context) {
        val wm = context.applicationContext.getSystemService(WindowManager::class.java)
        view?.let { runCatching { wm.removeView(it) } }
        view = null
    }

    @SuppressLint("ClickableViewAccessibility", "SetTextI18n")
    private fun attach(context: Context, portName: String, steps: List<String>) {
        hide(context)
        val wm = context.getSystemService(WindowManager::class.java)
        val dp = { v: Int -> TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, v.toFloat(), context.resources.displayMetrics).toInt() }
        var index = 0

        val title = TextView(context).apply {
            setTextColor(Color.parseColor("#B0BEC5"))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
            text = "PortHub · finish $portName"
        }
        val step = TextView(context).apply {
            setTextColor(Color.WHITE)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 16f)
            setTypeface(typeface, Typeface.BOLD)
            setPadding(0, dp(4), 0, dp(8))
        }
        fun button(label: String) = Button(context).apply {
            text = label
            isAllCaps = false
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
            minHeight = 0
            minimumHeight = 0
            setPadding(dp(12), dp(6), dp(12), dp(6))
        }
        val back = button("Back")
        val next = button("Next")
        val close = button("×")
        lateinit var card: LinearLayout
        fun render() {
            step.text = "${index + 1}/${steps.size}  ${steps[index]}"
            back.isEnabled = index > 0
            next.text = if (index == steps.lastIndex) "Done" else "Next"
        }
        back.setOnClickListener { if (index > 0) { index--; render() } }
        next.setOnClickListener { if (index < steps.lastIndex) { index++; render() } else hide(context) }
        close.setOnClickListener { hide(context) }

        val buttons = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.END
            addView(back); addView(next); addView(close)
        }
        card = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(14), dp(10), dp(14), dp(8))
            background = GradientDrawable().apply {
                setColor(Color.parseColor("#E6263238"))
                cornerRadius = dp(14).toFloat()
            }
            addView(title)
            addView(step, LinearLayout.LayoutParams(dp(300), LinearLayout.LayoutParams.WRAP_CONTENT))
            addView(buttons)
        }
        render()

        val params = WindowManager.LayoutParams(
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            // Never takes the keyboard or the port's own touches outside the card.
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL,
            PixelFormat.TRANSLUCENT,
        ).apply {
            gravity = Gravity.TOP or Gravity.END
            x = dp(16)
            y = dp(48)
        }

        // Drag by the card's text: moves the card, the buttons still tap.
        var startX = 0; var startY = 0; var touchX = 0f; var touchY = 0f
        val drag = View.OnTouchListener { _, e ->
            when (e.actionMasked) {
                MotionEvent.ACTION_DOWN -> { startX = params.x; startY = params.y; touchX = e.rawX; touchY = e.rawY; true }
                MotionEvent.ACTION_MOVE -> {
                    // Gravity END: x grows to the left.
                    params.x = startX - (e.rawX - touchX).toInt()
                    params.y = startY + (e.rawY - touchY).toInt()
                    runCatching { wm.updateViewLayout(card, params) }
                    true
                }
                else -> true
            }
        }
        title.setOnTouchListener(drag)
        step.setOnTouchListener(drag)

        runCatching { wm.addView(card, params) }
            .onSuccess { view = card }
            .onFailure { dev.porthub.diagnostics.Log.w("StepOverlay", "couldn't show the step card", it) }
    }
}
