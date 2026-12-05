package com.grafizum.lucid

import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import androidx.appcompat.app.AppCompatDelegate
import androidx.core.os.LocaleListCompat
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import java.util.concurrent.CopyOnWriteArraySet

/**
 * The language the app itself is drawn in.
 *
 * The app ships its own words in ~20 languages as string resources, and those
 * resources were being chosen by the phone's own language — so a phone set to
 * German drew Lucid in German whatever the app language said, and the setting
 * only reached the tour. This is the missing link: the choice is handed to
 * AppCompat, which re-draws every screen in it, including the languages Lucid
 * has no resources for (those fall back to English and are read through the
 * downloaded pack where one exists).
 *
 * The pack is the second half, and it is no longer something to wait for.
 * Picking a language puts it in force at once; every page then asks the same
 * engine the lens uses for the lines it is showing, a few dozen at a time, and
 * keeps them on the phone — so the app reads in the chosen language within a
 * sentence of the tap, and fills the rest in as it is used. [ensure] is now the
 * arrow's job alone: it sweeps the whole list so a phone going offline has all
 * of it. The fetch is owned here rather than by a screen, because choosing a
 * language rebuilds the screen underneath it — a job tied to that screen would
 * be cancelled by the rebuild that the pick itself caused.
 */
object AppLanguage {

    /** How one language's words stand on this phone. */
    enum class Pack {
        /** Nothing to fetch: English is built in, or the pack is here. */
        READY,

        /** Being translated right now; the counts are lines, not guesses. */
        FETCHING,

        /** Tried and could not: no connection, or the engine did not answer. */
        FAILED,

        /** Never asked for — the arrow in the app-language row fetches it. */
        MISSING,    }

    /** A screen that wants to hear when a pack lands or fails. Called on Main. */
    interface Watcher {
        fun onPackChanged(code: String, pack: Pack, done: Int, total: Int)

        /**
         * The page in front asked for its own lines: they are being translated
         * now, are in it, or are not coming. Screens draw their wait from this,
         * so a pick that takes a second is not a pick that looks broken.
         */
        fun onPageFill(code: String, fill: UiText.Fill, done: Int, total: Int) {}
    }

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val watchers = CopyOnWriteArraySet<Watcher>()

    init {
        // A page's own lines are fetched by [UiText], not here, so the wait a
        // screen draws is fed from there: the corner and the Settings row say
        // "translating" while it happens, whichever of the two started it.
        UiText.watch { code, fill, done, total ->
            for (watcher in watchers) watcher.onPageFill(code, fill, done, total)
        }
    }

    private var job: Job? = null
    private var fetching: String? = null
    private var doneLines = 0
    private var totalLines = 0

    /** Languages that were asked for and did not arrive, this run. */
    private val failed = HashSet<String>()

    /** A language asked for while another was being fetched, in its turn. */
    private var queued: String? = null

    /** Redraw the app in [code]; a blank code means English. */
    fun apply(code: String) {
        val tag = code.ifBlank { "en" }
        // Asking for the language that is already in force would start a
        // recreate loop, so only a real change is sent.
        if (AppCompatDelegate.getApplicationLocales().toLanguageTags() == tag) return
        AppCompatDelegate.setApplicationLocales(LocaleListCompat.forLanguageTags(tag))
    }

    /** Remember [code] as the app language and redraw in it straight away. */
    fun choose(context: Context, code: String) {
        Prefs.setUiLanguage(context, code)
        apply(code)
    }

    /**
     * The stored choice, put in force. Called once as the app starts. Nothing
     * is applied until a language has actually been picked, so a phone that has
     * never been told otherwise still follows its own language.
     */
    fun restore(context: Context) {
        val stored = Prefs.storedUiLanguage(context) ?: return
        // A language written out by hand and shipped in the APK can always be
        // made here, connection or none: the fetch that runs as the app starts
        // copies it. It is put in force now, reads in English for the moment it
        // takes to copy, and is whole from then on — offline included.
        if (UiText.seeded(context, stored)) {
            apply(stored)
            return
        }
        // A language that is not all on the phone is spoken only from what is
        // there: with no connection it cannot be finished, so half the app
        // would be in it and half in English — worse than the one language the
        // phone already reads. It steps aside once, says why, and is picked
        // again when there is a network to finish it with.
        if (!UiText.has(context, stored) && !online(context)) {
            val fallback = fallbackFor(context, stored)
            Prefs.setUiLanguage(context, fallback)
            Prefs.armLanguageFallback(context, stored)
            apply(fallback)
            return
        }
        apply(stored)
    }

    /**
     * The language to read in when the chosen one cannot be made here: the
     * phone's own when it can be made — already on the phone, or written out by
     * hand and shipped, which is copied at launch with no connection — and
     * English otherwise, the words the app is written in, which are always
     * there.
     */
    private fun fallbackFor(context: Context, chosen: String): String {
        val phone = Languages.canonical(java.util.Locale.getDefault().language)
        if (phone != null && phone != chosen &&
            (UiText.has(context, phone) || UiText.seeded(context, phone))
        ) return phone
        return "en"
    }

    /**
     * The one line a person whose language stepped aside is owed, or null when
     * nothing stepped aside. Taken rather than read: the note is said once.
     */
    fun takeFallbackNote(context: Context): String? {
        val from = Prefs.takeLanguageFallback(context) ?: return null
        return UiText.line(
            context,
            "No internet — %s isn't downloaded, so Lucid went back to %s.",
            Languages.nativeShort(from),
            Languages.nativeShort(Prefs.uiLanguage(context)),
        )
    }

    /**
     * The offer a page makes once its own words are in place: the whole list can
     * be kept on this phone, so the language still reads with no connection.
     *
     * Null while there is nothing to offer — English, a language that is all
     * here already, one still on its way, and one that could not be fetched. A
     * page translates itself a line at a time, which is enough to read but not
     * enough to leave the house with; this is the second half of that promise,
     * made where the pick was.
     */
    fun offlineOffer(context: Context, code: String): String? {
        if (code.isBlank() || code == "en") return null
        if (UiText.has(context, code)) return null
        if (UiText.pageFill(code) != UiText.Fill.DONE) return null
        if (pack(context, code) == Pack.FETCHING) return null
        return UiText.line(context, "Download %s for offline", Languages.nativeShort(code))
    }

    /** Where [code]'s words stand, asked of the phone rather than remembered. */
    fun pack(context: Context, code: String): Pack = when {
        code.isBlank() || code == "en" || UiText.has(context, code) -> Pack.READY
        fetching == code -> Pack.FETCHING
        code in failed -> Pack.FAILED
        else -> Pack.MISSING
    }

    /** Whether any language is being translated right now. */
    val busy: Boolean get() = job != null

    /** Lines answered and lines asked for, for the screen drawing the wait. */
    fun progress(): Pair<Int, Int> = doneLines to totalLines

    fun watch(watcher: Watcher) {
        watchers += watcher
    }

    fun unwatch(watcher: Watcher) {
        watchers -= watcher
    }

    /**
     * Put [code]'s whole word list on the phone — the arrow's job.
     *
     * A page already asks for the lines it is showing the moment it is drawn,
     * so this is not what makes a language work: it is what makes it work with
     * no connection. A phone with none says so at once rather than sitting on a
     * request that cannot arrive.
     */
    fun ensure(context: Context, code: String) {
        val app = context.applicationContext
        if (code.isBlank() || code == "en") return
        if (UiText.has(app, code)) return
        // One sweep at a time: the corner can only explain one wait, and two
        // at once is what gets a public endpoint to refuse. A language asked
        // for meanwhile takes its turn when this one is done, rather than
        // being dropped — which is what a second pick used to be.
        if (job != null) {
            queued = code
            return
        }
        failed -= code
        // A language written out by hand inside the app needs nothing from the
        // network — it is copied, not asked for — so a phone in airplane mode
        // gets it in full, the first time it opens.
        if (!UiText.seeded(app, code) && !online(app)) {
            failed += code
            tell(code, Pack.FAILED, 0, 0)
            return
        }
        fetching = code
        doneLines = 0
        totalLines = 0
        tell(code, Pack.FETCHING, 0, 0)
        job = scope.launch {
            val result = UiText.download(app, code) { done, total ->
                doneLines = done
                totalLines = total
                tell(code, Pack.FETCHING, done, total)
            }
            if (result.isFailure) failed += code
            fetching = null
            job = null
            tell(code, pack(app, code), doneLines, totalLines)
            queued?.takeIf { it != code }?.let { next ->
                queued = null
                ensure(app, next)
            }
        }
    }

    /**
     * Everything the app can say in [code], fetched behind the page in front.
     *
     * A pick translates the screen it was made on first — that is the page the
     * person is looking at — and then the rest of the words, so moving to the
     * next page does not start the wait again. The sweep is given a beat before
     * it starts so the lines on the page in front are already asked for: the
     * current screen is the one that has to be fast, everything else only has to
     * be ready by the time someone swipes to it.
     */
    fun fillAhead(context: Context, code: String) {
        val app = context.applicationContext
        if (code.isBlank() || code == "en" || UiText.has(app, code)) return
        scope.launch {
            delay(FILL_AHEAD_MS)
            ensure(app, code)
        }
    }

    /** The beat a page in front is given before the rest of the list is fetched. */
    private const val FILL_AHEAD_MS = 1_200L

    /**
     * The language the app is in, made whole in the background as it starts.
     *
     * A phone set to a language Lucid carries opens in it — the page words are
     * fetched a line at a time as pages are visited — but that is only enough
     * to read the page in front. Nothing is asked of the person, though, and
     * nothing should be: the language the phone already speaks is the language
     * the app should already have, offline included. So on the way in, whatever
     * the app is in that is not all here yet is fetched once, quietly, and kept.
     *
     * This is the same sweep the arrow in Settings runs and the same one the
     * corner's offer runs; only the trigger is different. A language that is
     * already whole — English, one fetched earlier — costs nothing: [ensure]
     * answers before it asks anything. A language whose words are written out
     * by hand inside the app is fetched here too, from those words rather than
     * from the engine: it is made at launch like any other, and needs no
     * network to be made.
     */
    fun completeAtLaunch(context: Context) {
        val code = Prefs.uiLanguage(context)
        if (code.isBlank() || code == "en" || UiText.has(context, code)) return
        ensure(context, code)
    }

    /**
     * Try again for [code] after a whole-list fetch failed and a connection has
     * come back since.
     *
     * Only the arrow's own failure is retried here. A language that is merely
     * not all here yet is not a failure any more — its pages fill themselves in
     * as they open — so coming back to a screen must not start a fresh sweep.
     */
    fun retryIfOnline(context: Context, code: String) {
        val state = pack(context, code)
        if (state != Pack.FAILED) return
        if (!online(context)) return
        ensure(context, code)
    }

    /**
     * The one line a screen shows beside the language chip, or null when there
     * is nothing to say. Written here so the tour and Settings cannot explain
     * the same wait in two different ways.
     */
    fun notice(context: Context, code: String): String? {
        val name = Languages.nativeShort(code)
        // The page's own lines are on their way: said while it happens, in the
        // corner the pick was made from. A page is a few dozen lines, so this
        // is the second or two a pick takes — long enough to look stuck if
        // nothing says it is working.
        if (UiText.pageFill(code) == UiText.Fill.WORKING) {
            // With both remote engines refusing this address the phone's own
            // model is what is making the language, and the first thing it
            // does is download itself. That is a different wait from a
            // translation in flight, and saying the wrong one is how a minute
            // of downloading reads as a spinner that never ends.
            return UiText.line(
                context,
                if (TranslateNet.bothResting) "Preparing %s on this phone…" else "Translating into %s…",
                name,
            )
        }
        return when (pack(context, code)) {
            Pack.READY -> null
            Pack.FETCHING -> {
                // Once the page in front is in its language the wait is over for
                // the person reading it: the rest of the list is fetched behind
                // them, and saying "translating" for that would be a spinner on
                // a page that is already finished.
                if (UiText.pageFill(code) == UiText.Fill.DONE) {
                    null
                } else {
                    // The same words the page's own lines are announced with: the
                    // corner says one thing while a language is being made, whether
                    // it is a page being filled or the whole list — and names the
                    // model download when that is the thing taking the time.
                    UiText.line(
                        context,
                        if (TranslateNet.bothResting) "Preparing %s on this phone…" else "Translating into %s…",
                        name,
                    )
                }
            }
            // A phone with no connection gets the reason and the way out; one
            // that has a connection but no answer gets the service's own
            // wording, which must not send anyone back to the Wi-Fi switch
            // they are already on.
            Pack.FAILED -> if (online(context)) {
                UiText.line(context, "Translation service isn't answering — try again shortly")
            } else {
                UiText.line(context, "No internet — connect to translate %s", name)
            }
            // Not a fault: pages ask for their own lines as they open, so
            // this only says the whole list is not here for offline. Where
            // the arrow lives — the Settings row — [appLangHint] says so in
            // the row itself; this line must not point at an arrow a chip in
            // the corner does not have.
            Pack.MISSING -> when {
                // Asked for and nothing came back: the page is English and it
                // is not going to change on its own, so it says why.
                UiText.failedForPage(code) ->
                    UiText.line(context, "Couldn't translate — the service didn't answer. Try again shortly.")
                // This page is already in the language the chip names.
                UiText.pageTranslated(code) -> null
                online(context) -> UiText.line(context, "Translates as pages open")
                else -> UiText.line(context, "No internet — connect to translate %s", name)
            }
        }
    }

    /**
     * Whether the phone has a connection the app may use, asked not assumed.
     *
     * A missing default network is not proof of no connection. Seen on a locked
     * phone: the app said there was nothing to ask over while the Wi-Fi was up
     * and validated underneath it, and the page stayed English for a reason that
     * was not true. So any network at all counts as worth trying — the request
     * itself is the authority, and a phone with nothing gets an answer that
     * quickly fails rather than a refusal to try.
     */
    fun online(context: Context): Boolean {
        val manager = context.getSystemService(ConnectivityManager::class.java) ?: return true
        val network = manager.activeNetwork
        if (network != null) {
            val caps = manager.getNetworkCapabilities(network)
            if (caps?.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) == true) return true
        }
        return runCatching { manager.allNetworks.isNotEmpty() }.getOrDefault(false)
    }

    private fun tell(code: String, pack: Pack, done: Int, total: Int) {
        for (watcher in watchers) watcher.onPackChanged(code, pack, done, total)
    }
}
