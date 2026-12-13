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
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import com.iamfaizankhalid.mithaq.core.device.DeviceKind
import com.iamfaizankhalid.mithaq.iconRes
import kotlin.math.roundToInt

/**
 * A modal connection-request card drawn over whatever app is in front.
 *
 * System overlays need [Settings.canDrawOverlays]; without it the core
 * notifier keeps posting a normal notification instead. Requests that arrive
 * while a card is already open wait in a queue, and cards for requests that
 * were handled elsewhere are removed by [sync].
 *
 * A MithaqDrop offer gets a full-screen NameDrop-style approval instead of the
 * compact card. It still needs the phone to be unlocked, because the overlay
 * window is not shown over the lock screen.
 */
object RequestPopup {

    private const val PREFS = "mithaq_request_popup"
    private const val KEY_ENABLED = "enabled"

    private data class Request(
        val personId: String,
        val name: String,
        val deviceKind: DeviceKind,
        val dropOffer: Boolean,
    )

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

    fun show(
        context: Context,
        personId: String,
        name: String,
        deviceKind: DeviceKind = DeviceKind.UNKNOWN,
        dropOffer: Boolean = false,
        callbacks: Callbacks,
    ) {
        if (!isEnabled(context) || !Settings.canDrawOverlays(context)) return
        this.callbacks = callbacks
        if (current?.personId == personId || queue.any { it.personId == personId }) return
        queue.addLast(Request(personId, name, deviceKind, dropOffer))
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

        val view = if (next.dropOffer) {
            dropView(context, next, surface, onSurface, secondary, primary, onPrimary, error, density)
        } else {
            compactView(context, next, surface, onSurface, secondary, primary, onPrimary, error, density)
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

    private fun actionButton(
        context: Context,
        label: String,
        color: Int,
        density: Float,
        background: GradientDrawable? = null,
        onClick: () -> Unit,
    ): TextView = TextView(context).apply {
        val dp = { value: Int -> (value * density).roundToInt() }
        text = label
        textSize = 16f
        typeface = Typeface.DEFAULT_BOLD
        setTextColor(color)
        gravity = Gravity.CENTER
        setPadding(dp(20), dp(16), dp(20), dp(16))
        if (background != null) this.background = background
        isClickable = true
        setOnClickListener { onClick() }
    }

    /** NameDrop-style full screen used for MithaqDrop offers only. */
    private fun dropView(
        context: Context,
        next: Request,
        surface: Int,
        onSurface: Int,
        secondary: Int,
        primary: Int,
        onPrimary: Int,
        error: Int,
        density: Float,
    ): FrameLayout {
        fun dp(value: Int): Int = (value * density).roundToInt()
        val column = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            setPadding(dp(28), dp(36), dp(28), dp(24))
            setBackgroundColor(surface)
        }
        column.addView(
            TextView(context).apply {
                text = "MithaqDrop"
                textSize = 14f
                letterSpacing = 0.08f
                typeface = Typeface.DEFAULT_BOLD
                setTextColor(primary)
                gravity = Gravity.CENTER
            },
        )

        val center = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            setPadding(0, 0, 0, 0)
        }
        center.addView(
            ImageView(context).apply {
                setImageResource(next.deviceKind.iconRes())
                setColorFilter(secondary)
                scaleType = ImageView.ScaleType.FIT_CENTER
            },
            LinearLayout.LayoutParams(dp(96), dp(96)),
        )
        center.addView(
            TextView(context).apply {
                text = next.name
                textSize = 30f
                typeface = Typeface.create(Typeface.SERIF, Typeface.NORMAL)
                setTextColor(onSurface)
                gravity = Gravity.CENTER
                setPadding(0, dp(24), 0, 0)
            },
        )
        center.addView(
            TextView(context).apply {
                text = "wants to connect"
                textSize = 17f
                setTextColor(secondary)
                gravity = Gravity.CENTER
                setPadding(0, dp(8), 0, 0)
            },
        )
        center.addView(
            TextView(context).apply {
                text = "Nothing is shared until you allow it."
                textSize = 13f
                setTextColor(secondary)
                gravity = Gravity.CENTER
                setPadding(0, dp(22), 0, 0)
            },
        )
        column.addView(
            center,
            LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                0,
                1f,
            ),
        )

        val actions = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
        }
        val decline = actionButton(context, "Decline", error, density) {
            val id = next.personId
            dismiss(context)
            callbacks?.onReject?.invoke(id)
        }
        actions.addView(
            decline,
            LinearLayout.LayoutParams(0, dp(56), 1f).apply {
                rightMargin = dp(8)
            },
        )
        val allow = actionButton(
            context,
            "Allow",
            onPrimary,
            density,
            GradientDrawable().apply {
                cornerRadius = dp(28).toFloat()
                setColor(primary)
            },
        ) {
            val id = next.personId
            dismiss(context)
            callbacks?.onAllow?.invoke(id)
        }
        actions.addView(
            allow,
            LinearLayout.LayoutParams(0, dp(56), 1f).apply {
                leftMargin = dp(8)
            },
        )
        column.addView(
            actions,
            LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT,
            ),
        )

        return FrameLayout(context).apply {
            addView(
                column,
                FrameLayout.LayoutParams(
                    FrameLayout.LayoutParams.MATCH_PARENT,
                    FrameLayout.LayoutParams.MATCH_PARENT,
                ),
            )
        }
    }

    /** Compact card kept for ordinary connection requests. */
    private fun compactView(
        context: Context,
        next: Request,
        surface: Int,
        onSurface: Int,
        secondary: Int,
        primary: Int,
        onPrimary: Int,
        error: Int,
        density: Float,
    ): FrameLayout {
        fun dp(value: Int): Int = (value * density).roundToInt()
        val card = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(24), dp(22), dp(24), dp(14))
            background = GradientDrawable().apply {
                cornerRadius = dp(24).toFloat()
                setColor(surface)
                setStroke(
                    dp(1),
                    Color.parseColor(if (isDark(context)) "#2E4037" else "#D8D1C3"),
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
        }
        actions.addView(
            actionButton(context, "Later", secondary, density) {
                dismiss(context)
            },
        )
        actions.addView(
            actionButton(context, "Reject", error, density) {
                val id = next.personId
                dismiss(context)
                callbacks?.onReject?.invoke(id)
            },
        )
        actions.addView(
            actionButton(
                context,
                "Allow",
                onPrimary,
                density,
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

        return FrameLayout(context).apply {
            setBackgroundColor(Color.argb(0x73, 0, 0, 0))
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
    }

    private fun isDark(context: Context): Boolean =
        (context.resources.configuration.uiMode and
            Configuration.UI_MODE_NIGHT_MASK) == Configuration.UI_MODE_NIGHT_YES
}
