package com.iamfaizankhalid.mithaq.service

import android.content.Context
import android.content.res.Configuration
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.provider.Settings
import android.view.Gravity
import android.view.WindowManager
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import kotlin.math.roundToInt

/**
 * A modal connection-request card drawn over whatever app is in front.
 *
 * System overlays need [Settings.canDrawOverlays]; without it the core
 * notifier keeps posting a normal notification instead. Requests that arrive
 * while a card is already open wait in a queue, and cards for requests that
 * were handled elsewhere are removed by [sync].
 */
object RequestPopup {

    private const val PREFS = "mithaq_request_popup"
    private const val KEY_ENABLED = "enabled"

    private data class Request(val personId: String, val name: String)

    data class Callbacks(
        val onAllow: (String) -> Unit,
        val onReject: (String) -> Unit,
    )

    private val queue = ArrayDeque<Request>()
    private var current: Request? = null
    private var root: FrameLayout? = null
    private var callbacks: Callbacks? = null

    private fun prefs(context: Context) =
        context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    /**
     * Pop-ups are managed inside the app once the overlay permission exists.
     * With no saved choice, keep the old behaviour: on whenever the permission
     * has already been granted.
     */
    fun isEnabled(context: Context): Boolean {
        val prefs = prefs(context)
        if (prefs.contains(KEY_ENABLED)) return prefs.getBoolean(KEY_ENABLED, false)
        return Settings.canDrawOverlays(context)
    }

    fun setEnabled(context: Context, enabled: Boolean) {
        prefs(context).edit().putBoolean(KEY_ENABLED, enabled).apply()
        if (!enabled) dismissAll(context)
    }

    fun show(context: Context, personId: String, name: String, callbacks: Callbacks) {
        if (!isEnabled(context) || !Settings.canDrawOverlays(context)) return
        this.callbacks = callbacks
        if (current?.personId == personId || queue.any { it.personId == personId }) return
        queue.addLast(Request(personId, name))
        if (current == null) showNext(context.applicationContext)
    }

    /** Drops cards for requests that are no longer pending. */
    fun sync(context: Context, pending: Set<String>) {
        queue.removeAll { it.personId !in pending }
        val shown = current ?: return
        if (shown.personId !in pending) dismiss(context.applicationContext)
    }

    fun dismissAll(context: Context) {
        queue.clear()
        dismiss(context.applicationContext)
    }

    private fun dismiss(context: Context) {
        val view = root ?: run {
            current = null
            return
        }
        root = null
        current = null
        runCatching {
            (context.getSystemService(Context.WINDOW_SERVICE) as WindowManager).removeView(view)
        }
        if (queue.isNotEmpty()) showNext(context)
    }

    private fun showNext(context: Context) {
        val next = queue.removeFirstOrNull() ?: return
        current = next
        val windowManager =
            context.getSystemService(Context.WINDOW_SERVICE) as WindowManager
        val dark = (context.resources.configuration.uiMode and
            Configuration.UI_MODE_NIGHT_MASK) == Configuration.UI_MODE_NIGHT_YES
        val surface = Color.parseColor(if (dark) "#10211A" else "#FCF9F2")
        val onSurface = Color.parseColor(if (dark) "#E2E8E3" else "#17201C")
        val secondary = Color.parseColor(if (dark) "#B8C5BD" else "#5A655F")
        val primary = Color.parseColor(if (dark) "#A8D2BD" else "#0F4D3A")
        val onPrimary = Color.parseColor(if (dark) "#0A2A1E" else "#FBF8F1")
        val error = Color.parseColor(if (dark) "#FFB4AB" else "#A23B32")
        val density = context.resources.displayMetrics.density
        fun dp(value: Int): Int = (value * density).roundToInt()

        val card = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(24), dp(22), dp(24), dp(14))
            background = GradientDrawable().apply {
                cornerRadius = dp(24).toFloat()
                setColor(surface)
                setStroke(
                    dp(1),
                    Color.parseColor(if (dark) "#2E4037" else "#D8D1C3"),
                )
            }
            elevation = dp(16).toFloat()
        }

        card.addView(
            TextView(context).apply {
                text = "Connection request"
                textSize = 20f
                setTextColor(onSurface)
                typeface = Typeface.create(Typeface.SERIF, Typeface.NORMAL)
            },
        )
        card.addView(
            TextView(context).apply {
                text = "${next.name} wants to connect."
                textSize = 15f
                setTextColor(onSurface)
                setPadding(0, dp(10), 0, 0)
            },
        )
        card.addView(
            TextView(context).apply {
                text = "Nothing is shared until you allow it."
                textSize = 13f
                setTextColor(secondary)
                setPadding(0, dp(4), 0, dp(14))
            },
        )

        val actions = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.END
            setPadding(0, 0, 0, 0)
        }
        fun action(
            label: String,
            color: Int,
            background: GradientDrawable? = null,
            onClick: () -> Unit,
        ): TextView = TextView(context).apply {
            text = label
            textSize = 15f
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(color)
            gravity = Gravity.CENTER
            setPadding(dp(20), dp(12), dp(20), dp(12))
            if (background != null) this.background = background
            isClickable = true
            setOnClickListener { onClick() }
        }

        actions.addView(
            action("Later", secondary) {
                dismiss(context)
            },
        )
        actions.addView(
            action("Reject", error) {
                val id = next.personId
                dismiss(context)
                callbacks?.onReject?.invoke(id)
            },
        )
        actions.addView(
            action(
                "Allow",
                onPrimary,
                GradientDrawable().apply {
                    cornerRadius = dp(22).toFloat()
                    setColor(primary)
                },
            ) {
                val id = next.personId
                dismiss(context)
                callbacks?.onAllow?.invoke(id)
            },
        )
        card.addView(actions)

        val view = FrameLayout(context).apply {
            setBackgroundColor(Color.argb(0x73, 0, 0, 0))
            setOnClickListener { }
            addView(
                card,
                FrameLayout.LayoutParams(
                    FrameLayout.LayoutParams.MATCH_PARENT,
                    FrameLayout.LayoutParams.WRAP_CONTENT,
                ).apply {
                    gravity = Gravity.CENTER
                    leftMargin = dp(24)
                    rightMargin = dp(24)
                },
            )
        }
        val params = WindowManager.LayoutParams(
            WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.MATCH_PARENT,
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
            } else {
                @Suppress("DEPRECATION")
                WindowManager.LayoutParams.TYPE_PHONE
            },
            WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
            PixelFormat.TRANSLUCENT,
        )
        val added = runCatching {
            windowManager.addView(view, params)
        }.isSuccess
        if (!added) {
            current = null
            if (queue.isNotEmpty()) showNext(context)
            return
        }
        root = view
    }
}
