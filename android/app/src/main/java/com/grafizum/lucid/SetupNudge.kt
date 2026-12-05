package com.grafizum.lucid

import android.content.Context
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.WindowInsets
import android.view.WindowManager
import android.widget.LinearLayout
import android.widget.TextView
import androidx.core.content.ContextCompat
import androidx.core.content.res.ResourcesCompat

/**
 * Where Lucid's switch lives in this phone's own Settings — said out loud.
 *
 * Accessibility's list is guarded so that no app may open the per-service page
 * itself; the best anything can do is open the list of services. On that list
 * the row is somewhere under a section whose name is the phone's own:
 * "Installed apps" on most Galaxies, "Installed services" on their tablets,
 * "Downloaded apps" on Pixel and most others, and whatever the next skin
 * decides. None of that can be navigated to — so it is written down instead, in
 * the words the list will actually be using.
 *
 * Two surfaces carry that sentence. The guide card in our own sheet says it
 * before Android's screen is opened, where it can be read at leisure. This one
 * is the small label that stays up over Settings while the person is actually
 * scrolling the list — the moment the words are needed. It is deliberately
 * *not* a target: the window takes no touches at all, so while the person is
 * scrolling Android's own list nothing of ours can swallow a tap. It leaves
 * when the switch lands, when Lucid is back in front, or when it has been up
 * long enough to have been read.
 *
 * It was taken out for a while because Android composites application overlays
 * at reduced alpha over that page on this build — the list read faintly through
 * the card — and the sentence was moved into the guide alone. That left the
 * person scrolling a long list with nothing on it but the phone's own headings,
 * so the label is back, painted as a solid card and kept small, with the text
 * itself dark on light (or light on dark) so a faint composite still reads.
 * Where the window manager refuses it outright, [show] says so and the caller
 * falls back to a toast.
 */
object SetupNudge {

    /** Long enough to read the line after a scroll or two, short enough not to linger. */
    private const val LINGER_MS = 75 * 1000L

    private val handler = Handler(Looper.getMainLooper())
    private var card: View? = null
    private val expire = Runnable { hide() }

    /**
     * Puts the label up, unless the switch is already on or the card has no
     * permission to sit over Settings. Returns whether it is actually on
     * screen, so a caller can say the same line in a toast when it is not.
     *
     * Safe to call on every press of Set up, and from more than one page.
     */
    fun show(context: Context): Boolean {
        val app = context.applicationContext
        if (LensAccessibilityService.isEnabled(app)) {
            hide()
            return false
        }
        // Without this the card would be refused by the window manager; every
        // setup path asks for it before text access for exactly this reason.
        if (!Settings.canDrawOverlays(app)) return false
        if (card?.isAttachedToWindow == true) return true
        hide()

        val wm = app.getSystemService(WindowManager::class.java) ?: return false
        val density = app.resources.displayMetrics.density
        fun dp(value: Int) = (value * density).toInt()

        val sans = ResourcesCompat.getFont(app, R.font.lucid_sans) ?: Typeface.DEFAULT
        val ink = ContextCompat.getColor(app, R.color.screen_ink)
        val muted = ContextCompat.getColor(app, R.color.screen_muted)
        val surface = ContextCompat.getColor(app, R.color.card_surface)
        val band = ContextCompat.getColor(app, R.color.screen_band)

        val title = TextView(app).apply {
            text = UiText.line(app, "Find Lucid text access")
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f)
            setTextColor(ink)
            typeface = sans
        }
        val body = TextView(app).apply {
            text = UiText.line(app, "Under %s — scroll down if it isn't there.", sectionPhrase(app))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f)
            setTextColor(muted)
            typeface = sans
            setLineSpacing(0f, 1.12f)
            setPadding(0, dp(3), 0, 0)
        }
        val column = LinearLayout(app).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(15), dp(11), dp(15), dp(12))
            background = GradientDrawable().apply {
                cornerRadius = dp(16).toFloat()
                // Opaque on purpose: the card is the one thing over Settings
                // that must not let the list behind it become the text.
                setColor(surface)
                setStroke(dp(1), band)
            }
            elevation = dp(8).toFloat()
            addView(title)
            addView(body)
        }

        val params = WindowManager.LayoutParams(
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.WRAP_CONTENT,
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
            } else {
                @Suppress("DEPRECATION")
                WindowManager.LayoutParams.TYPE_PHONE
            },
            // No touches, ever: the person is using Settings underneath this.
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
            android.graphics.PixelFormat.TRANSLUCENT,
        ).apply {
            gravity = Gravity.TOP or Gravity.CENTER_HORIZONTAL
            alpha = 1f
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                fitInsetsTypes = 0
            }
            y = statusBarHeight(app) + dp(10)
            setTitle("Lucid guide")
        }

        if (!runCatching { wm.addView(column, params) }.isSuccess) return false
        card = column
        handler.removeCallbacks(expire)
        handler.postDelayed(expire, LINGER_MS)
        return true
    }

    /** Takes the label down. Called on the grant, on coming back, and on its own clock. */
    fun hide() {
        handler.removeCallbacks(expire)
        val view = card ?: return
        card = null
        val wm = view.context.getSystemService(WindowManager::class.java) ?: return
        runCatching { wm.removeView(view) }
    }

    /**
     * The words the list actually uses on this phone, quoted for a sentence.
     *
     * Only the section's name is taken from the phone, never a path: a path is
     * right until the next skin renames a menu, while the section is what the
     * eye is looking for once the page is open.
     */
    fun sectionPhrase(context: Context): String = when {
        galaxy(context) && tablet(context) -> "“Installed services”"
        galaxy(context) -> "“Installed apps”"
        stock(context) -> "“Downloaded apps”"
        // A phone whose skin is not known here; both names, so whichever the
        // list is using is on the card as well.
        else -> "“Installed apps” or “Downloaded apps”"
    }

    /** The same name bare, for a drawn path or a row of a drawing. */
    fun sectionName(context: Context): String = when {
        galaxy(context) -> if (tablet(context)) "Installed services" else "Installed apps"
        stock(context) -> "Downloaded apps"
        else -> "Installed apps"
    }

    private fun galaxy(context: Context): Boolean =
        Build.MANUFACTURER.contains("samsung", true) || Build.BRAND.contains("samsung", true)

    /** AOSP and Pixel, the list whose section is named "Downloaded apps". */
    private fun stock(context: Context): Boolean =
        Build.MANUFACTURER.equals("Google", true) || Build.BRAND.equals("google", true)

    private fun tablet(context: Context): Boolean =
        context.resources.configuration.smallestScreenWidthDp >= 600

    /** The status bar's height, so the card clears it on any phone. */
    private fun statusBarHeight(context: Context): Int {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            val wm = context.getSystemService(WindowManager::class.java)
            val inset = wm?.currentWindowMetrics?.windowInsets
                ?.getInsets(WindowInsets.Type.statusBars())?.top ?: 0
            if (inset > 0) return inset
        }
        val id = context.resources.getIdentifier("status_bar_height", "dimen", "android")
        return if (id > 0) context.resources.getDimensionPixelSize(id) else 0
    }
}
