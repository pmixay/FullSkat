package com.fullskat.phone.xiaomi

import android.content.Context
import android.graphics.PixelFormat
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.text.InputFilter
import android.text.InputType
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.view.WindowManager
import android.view.inputmethod.EditorInfo
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.TextView
import com.fullskat.phone.PhoneApp
import com.fullskat.phone.R

/**
 * A small box over Settings to type the wireless debugging pairing code into, for phones whose notifications show no
 * reply field. It is a window of FullSkat's own drawn over other apps ("Display over other apps"), so Settings stays
 * in front and keeps its pairing dialog open. Shown while [MiFitnessLog] waits for the code, if that is allowed.
 */
object MiPairingOverlay {
    private val main = Handler(Looper.getMainLooper())
    private var box: View? = null
    private var field: EditText? = null
    private var status: TextView? = null
    private var pair: Button? = null
    /** Closed by the user for this pairing; it comes back for the next one. */
    private var closed = false

    fun allowed(context: Context): Boolean = Settings.canDrawOverlays(context)

    /** Shows, updates or removes the box for the log reader's [state]. */
    fun update(context: Context, state: MiFitnessLog.State) = main.post {
        val waiting = state.phase == MiFitnessLog.Phase.NEEDS_PAIRING || state.phase == MiFitnessLog.Phase.PAIRING
        if (!waiting) closed = false
        if (!waiting || closed || !allowed(context)) {
            remove(context)
            return@post
        }
        if (box == null) add(context.applicationContext)
        val pairing = state.phase == MiFitnessLog.Phase.PAIRING
        field?.isEnabled = !pairing
        pair?.isEnabled = !pairing
        status?.text = when {
            pairing -> context.getString(R.string.xm_log_notif_pairing)
            state.error == "pairing" -> context.getString(R.string.xm_log_err_pairing)
            state.pairingOpen -> context.getString(R.string.xm_log_code_ready)
            else -> context.getString(R.string.xm_log_notif_body)
        }
    }

    /** Brings the box back after the user closed it (the notification's reply came without a code). */
    fun reopen(context: Context) {
        closed = false
        update(context, PhoneApp.container(context).miLog.state.value)
    }

    fun remove(context: Context) {
        val view = box ?: return
        box = null; field = null; status = null; pair = null
        runCatching { context.applicationContext.getSystemService(WindowManager::class.java).removeView(view) }
    }

    private fun add(context: Context) {
        val dp = { v: Int -> TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, v.toFloat(), context.resources.displayMetrics).toInt() }
        val accent = context.getColor(R.color.ember_accent)
        val titleView = TextView(context).apply {
            text = context.getString(R.string.xm_log_overlay_title)
            setTextColor(0xFFFFFFFF.toInt())
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f)
            layoutParams = LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f)
        }
        val close = Button(context, null, android.R.attr.borderlessButtonStyle).apply {
            text = context.getString(R.string.close)
            setTextColor(accent)
            setOnClickListener {
                closed = true
                remove(context)
            }
        }
        val input = EditText(context).apply {
            hint = context.getString(R.string.xm_log_code)
            setHintTextColor(0x99FFFFFF.toInt())
            setTextColor(0xFFFFFFFF.toInt())
            typeface = Typeface.MONOSPACE
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 22f)
            inputType = InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_VARIATION_PASSWORD
            filters = arrayOf(InputFilter.LengthFilter(6))
            imeOptions = EditorInfo.IME_ACTION_DONE
            isSingleLine = true
            layoutParams = LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f)
        }
        val button = Button(context).apply {
            text = context.getString(R.string.xm_log_pair_button)
            setTextColor(accent)
        }
        val send = {
            val code = input.text.toString().filter(Char::isDigit)
            if (code.length == 6) PhoneApp.container(context).miLog.pairingCode(code)
        }
        button.setOnClickListener { send() }
        input.setOnEditorActionListener { _, action, _ -> (action == EditorInfo.IME_ACTION_DONE).also { if (it) send() } }
        val statusView = TextView(context).apply {
            setTextColor(0xCCFFFFFF.toInt())
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
        }
        val root = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16), dp(8), dp(8), dp(12))
            background = GradientDrawable().apply {
                cornerRadius = dp(20).toFloat()
                setColor(0xF0202124.toInt())
                setStroke(dp(1), accent)
            }
            elevation = dp(8).toFloat()
            addView(LinearLayout(context).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                addView(titleView)
                addView(close)
            })
            addView(LinearLayout(context).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setPadding(0, 0, dp(8), 0)
                addView(input)
                addView(button)
            })
            addView(statusView)
        }
        val metrics = context.resources.displayMetrics
        val params = WindowManager.LayoutParams(
            minOf(metrics.widthPixels - dp(24), dp(420)),
            WRAP_CONTENT,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            // Touches beside the box go to Settings; the box itself takes focus, so the keyboard can type into it.
            WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL,
            PixelFormat.TRANSLUCENT,
        ).apply {
            gravity = Gravity.TOP or Gravity.CENTER_HORIZONTAL
            y = dp(56)
            softInputMode = WindowManager.LayoutParams.SOFT_INPUT_ADJUST_NOTHING
            title = "FullSkat pairing code"
        }
        val added = runCatching { context.getSystemService(WindowManager::class.java).addView(root, params) }.isSuccess
        if (!added) return
        box = root; field = input; status = statusView; pair = button
    }
}
