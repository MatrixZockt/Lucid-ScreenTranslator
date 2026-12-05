package com.grafizum.lucid

import android.app.Dialog
import android.content.Intent
import android.graphics.Color
import android.graphics.drawable.ColorDrawable
import android.os.Bundle
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.widget.ProgressBar
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity
import androidx.appcompat.app.AppCompatDelegate
import androidx.core.content.ContextCompat
import androidx.core.view.ViewCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat

/**
 * The first thing a new install sees, on its own screen rather than as a page
 * of the tour: the app's mark, the welcome, and the way in. The mark is the
 * button — the hint under it says so — and tapping it opens the six loops.
 *
 * The language chip is here because this is the screen someone meets first, and
 * which language the lens reads into is the one choice worth making before it
 * starts.
 */
class WelcomeActivity : AppCompatActivity() {

    private lateinit var language: TextView
    private lateinit var langState: TextView
    private lateinit var langSpin: ProgressBar

    /**
     * The chip's own story, and the reason this page has one: picking a language
     * fetches its words, and the page is written in them once they land. Without
     * this the chip said 日本語 over an English welcome.
     */
    private val packWatcher = object : AppLanguage.Watcher {
        override fun onPackChanged(code: String, pack: AppLanguage.Pack, done: Int, total: Int) {
            if (code != Prefs.uiLanguage(this@WelcomeActivity)) return
            paintLanguage()
            if (pack == AppLanguage.Pack.READY) {
                UiText.apply(this@WelcomeActivity, findViewById(R.id.welcomeRoot))
            }
        }

        /** The page's own lines are going in: the chip's wait says so. */
        override fun onPageFill(code: String, fill: UiText.Fill, done: Int, total: Int) {
            if (code != Prefs.uiLanguage(this@WelcomeActivity)) return
            paintLanguage()
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        // The theme goes on before anything is drawn, so the page never flashes
        // light on its way into a dark choice.
        AppCompatDelegate.setDefaultNightMode(ThemeChoice.nightMode(this))
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_welcome)
        // If this page was rebuilt because the theme was just chosen, the page
        // as it stood is still held: dissolve it away over this one.
        ThemeFade.reveal(this)

        language = findViewById(R.id.welcomeLang)
        langState = findViewById(R.id.welcomeLangState)
        langSpin = findViewById(R.id.welcomeLangSpin)
        bindLanguage()
        paintLanguage()
        AppLanguage.watch(packWatcher)
        Press.attach(language)
        language.setOnClickListener { pickLanguage() }

        // The mark plays its own launch first — the ring opens, the mark blooms
        // and fades — and only then asks for the tour.
        findViewById<WelcomeMark>(R.id.welcomeMark).onLaunch = {
            startActivity(Intent(this, OnboardingActivity::class.java))
            // The welcome is not a place to come back to: the tour is next, and
            // the screen behind both of them is the app itself.
            finish()
        }

        // Edge to edge, with the bars paid for in padding: the label at the foot
        // has to clear the gesture bar on short phones too.
        WindowCompat.setDecorFitsSystemWindows(window, false)
        val root = findViewById<ViewGroup>(R.id.welcomeRoot)
        ViewCompat.setOnApplyWindowInsetsListener(root) { view, insets ->
            val bars = insets.getInsets(
                WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout(),
            )
            // The same 26/20 the tour is padded with: the welcome is the page
            // before it, and the chip must not move between the two.
            view.setPaddingRelative(
                dp(26f).toInt() + bars.left,
                dp(20f).toInt() + bars.top,
                dp(26f).toInt() + bars.right,
                dp(20f).toInt() + bars.bottom,
            )
            insets
        }

        UiText.apply(this, root)
    }

    override fun onDestroy() {
        AppLanguage.unwatch(packWatcher)
        super.onDestroy()
    }

    override fun onResume() {
        super.onResume()
        // Back on this page with a connection: the language the corner said
        // could not be fetched is fetched now, without asking again — the lines
        // this page shows are asked for again as it is redrawn.
        paintLanguage()
        UiText.apply(this, findViewById(R.id.welcomeRoot))
        AppLanguage.retryIfOnline(this, Prefs.uiLanguage(this))
    }

    /** The chip's word: the app's language, short enough for a chip. */
    private fun bindLanguage() {
        // The label alone: the chip is a button, and an arrow beside a name at
        // this size only ever read as noise.
        language.text = Languages.nativeShort(Prefs.uiLanguage(this))
    }

    /**
     * What the corner says: a language on its way, or the reason it is not.
     *
     * The spinner and the line say the same wait twice, because a page filling
     * itself in is a couple of seconds of English and a line of small text on
     * its own reads as nothing happening. Keeping the whole language on the
     * phone is not offered here: that arrow belongs to the row of the language
     * in force, in the picker this chip opens, not to a line under the chip.
     */
    private fun paintLanguage() {
        val code = Prefs.uiLanguage(this)
        val notice = AppLanguage.notice(this, code)
        // The spinner follows the page in front, not the list being fetched
        // behind it: once this page is in its language the wait is over for the
        // person looking at it.
        val working = UiText.pageFill(code) == UiText.Fill.WORKING

        langSpin.visibility = if (working) View.VISIBLE else View.GONE
        langState.visibility = if (notice == null) View.GONE else View.VISIBLE
        langState.text = notice ?: ""
        langState.setTextColor(
            ContextCompat.getColor(
                this,
                if (working) R.color.screen_muted else R.color.screen_faint,
            ),
        )
        langState.isClickable = false
        langState.isFocusable = false
        langState.setOnClickListener(null)
    }

    /**
     * The app's language switch — the same one Settings and the tour open, so the
     * first page of the app and the last one cannot disagree about it.
     */
    private fun pickLanguage() {
        val dialog = Dialog(this)
        dialog.window?.setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT))
        dialog.setContentView(
            LanguagePicker.build(this, Prefs.uiLanguage(this), title = "APP LANGUAGE") { lang ->
                dialog.dismiss()
                // The pick is answered before it is applied. A language that
                // cannot be made — no connection, or an engine that will not
                // answer — says so on its own card and leaves this page as it
                // was, rather than switching the chip to a language no page is
                // in. One that can is put in force, and the page fills itself
                // in behind it.
                LanguageSwitch.start(this, lang.code) {
                    Prefs.setTargetLanguage(this, lang.code)
                    bindLanguage()
                    paintLanguage()
                }
            },
        )
        dialog.window?.setLayout(
            (resources.displayMetrics.widthPixels * 0.86f).toInt(),
            WindowManager.LayoutParams.WRAP_CONTENT,
        )
        dialog.show()
    }

    private fun dp(value: Float): Float = value * resources.displayMetrics.density
}
