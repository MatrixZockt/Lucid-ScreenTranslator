package com.grafizum.lucid

import android.content.Context
import android.util.Log
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import com.google.mlkit.common.model.DownloadConditions
import com.google.mlkit.nl.translate.Translation
import com.google.mlkit.nl.translate.TranslatorOptions
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.launch
import kotlinx.coroutines.tasks.await
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.lang.ref.WeakReference
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArraySet
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference

/**
 * The app's own words, in the language the person chose to read them in.
 *
 * This is the other half of the language setting. The lens's target language is
 * what a read comes out as and needs nothing on the phone — the engine answers
 * it online. This one is the app itself: "Swipe to start the lens", "Leave the
 * tour?", every button on the way. Shipping those in 240 languages would mean
 * 240 translated page sets inside the APK, so they are not shipped. The English
 * side is the source, and a language is made by translating that list once over
 * the network and keeping the answer as one small file on the phone — the same
 * trade the offline packs make, and the reason the row has a download arrow
 * instead of a switch.
 *
 * One language is written out by hand and comes in the APK, in `ui-seed`
 * rather than `ui`: German. It is not applied from there — every language,
 * German included, is made on the phone — but when its list is fetched the
 * fetch reads those written lines instead of asking the engine for them. The
 * app opens in English, says it is translating, and is German a moment later,
 * offline included, and with the voice that was checked rather than rendered.
 *
 * Nothing here invents a translation: a word list with no pack falls back to the
 * English it was written in, so the app reads correctly before a download and
 * after a failed one. The endpoint is the one the lens already uses — Google's
 * public translate, no key, a phrase at a time — which is why a download can
 * happen with nothing but the phone and Wi-Fi.
 */
object UiText {

    /**
     * The English side, and the list that gets translated.
     *
     * Bumping [VERSION] retires every pack on the phone: the strings changed, so
     * a pack translated from the old ones would be missing whatever is new. The
     * arrow comes back and the language is fetched again.
     */
    internal const val VERSION = 8

    private val english = linkedMapOf(
        "tour.1.title" to "Swipe to start the lens",
        "tour.1.body" to "While the lens is off, the well rests at the left of the slide. Drag it across: the knob lands, and the lens comes up on the screen you are already on.",
        "tour.2.title" to "Point it at the other language",
        "tour.2.body" to "Anna writes in Japanese, you write in English. Rest the lens on one of her lines: it reads it where it stands, and the translation opens underneath with her own words kept below.",
        "tour.3.title" to "Tap for languages",
        "tour.3.body" to "One tap opens the language list, and the language you pick is remembered.",
        "tour.4.title" to "Hold to pause the lens",
        "tour.4.body" to "Press and hold the lens: it fades back to a third of itself and stops reading, so it is out of the way without leaving the screen. Hold it once more to wake it.",
        "tour.5.title" to "Drag it down to delete",
        "tour.5.body" to "The lens always ends at the bottom edge. Carry it down, the edge opens Delete, and dropping it there takes the lens off the screen.",
        "tour.6.title" to "Add it to quick settings",
        "tour.6.body" to "One tap in the shade turns the lens on, and one more turns it off again.",
        "tour.7.title" to "Let the lens read the screen",
        "tour.7.body" to "Text access is what lets Lucid read what the lens rests on, and it lives in Android's Accessibility settings, under the list of installed apps or services. Set it up now, or go in without it and grant it later from the setup card.",
        "tour.skip" to "Skip",
        "tour.back" to "Back",
        "tour.next" to "Next",
        "tour.setup" to "Set up",
        "tour.start" to "Start the lens",

        // Lines that are built with a value in them. The line is the source and
        // the pack keeps it whole, so a value is dropped in after translation
        // rather than translated with the sentence.
        "appLang.onPhone" to "%s is on this phone — the app reads in it.",
        "appLang.notOnPhone" to "Not all on this phone — pages translate as they open. Tap the arrow to keep all of %s here.",
        "appLang.fetching" to "Fetching %s…",
        "appLang.progress" to "Fetching %s… %d/%d",
        "appLang.done" to "%d lines in %s, and the app reads in it now.",
        "appLang.failed" to "Couldn't reach the translation service. Try again on Wi-Fi.",
    )

    /**
     * Every other word the app says, written as the app says it.
     *
     * These are the pages themselves — home, Settings, the history, the sheets —
     * copied out of the layouts and the code that fills them. The English IS the
     * key: a pack answers this list line for line, so a page that changes keeps
     * reading in English until its new line is added here, and nothing ever has
     * to keep a second name for a sentence.
     */
    private val lines = listOf(
        "Translation history",
        "Clear all",
        "What the lens has read, newest first. Kept on this phone, twenty at most. Swipe a read left to delete it.",
        "Nothing translated yet.\nPoint the lens at some text and every read lands here.",
        "Reads whatever the lens sits over — WhatsApp, a browser, any app — and translates it in place.",
        "THE LENS",
        "Auto-translate",
        "Reads when the lens stops",
        "On",
        "Engine",
        "Best quality — sent online to translate",
        "Online",
        "Nothing leaves the phone",
        "Off",
        "PAGES",
        "Offline models",
        "Downloaded language packs",
        "What the lens has read, kept on this phone",
        "Shipped with Grafizum.com",
        "Languages on this phone",
        "Add a language once and the lens reads it with nothing leaving the phone.",
        "ON THIS PHONE",
        "MORE LANGUAGES",
        "Downloaded",
        "No language matches that.",
        "Settings",
        "APP LANGUAGE",
        "App language",

        "TRANSLATE INTO",
        "TRANSLATE FROM",
        "TRANSLATION",

        // What the corner says when a language's words are not on the phone.
        // The arrow is named only on the Settings row, which has one.
        "No internet — connect to translate %s",
        // The connection is up and the service still did not answer — a
        // refusal, a throttle, an outage. Saying "connect to Wi-Fi" here sent
        // people to a switch that was already on.
        "Translation service isn't answering — try again shortly",
        "Couldn't translate — the service didn't answer. Try again shortly.",
        "Translates as pages open",

        // The wait while a page's own words are translated, and the offer to
        // keep the whole list for a phone going somewhere without a connection.
        "Translating into %s…",
        "Preparing %s on this phone…",
        "Download %s for offline",
        "Downloading %s for offline use…",
        "Downloading %s for offline use… %d/%d",
        // Said once, on the way in, after a language stepped aside.
        "No internet — %s isn't downloaded, so Lucid went back to %s.",

        "Translate into",
        "Translate from",
        "Auto recognize",
        "Detected on each read",
        "Reads start from this language",
        "What every read comes out as — answered online, nothing to download",
        "APPEARANCE",
        "System",
        "Light",
        "Dark",
        "Follows your phone's setting",
        "WHAT THE LENS NEEDS",
        "Translation can't start yet — the first two below are what it runs on.",
        "ALL OF THESE ARE NEEDED TO TRANSLATE",
        "Float over other apps",
        "Off by default — lets the lens sit on top",
        "Allow",
        "Read text on screen",
        "Off by default — lets the lens read text",
        "Screen capture",
        "Off by default — lets the lens read photos and video",
        "OPTIONAL — THE LENS WORKS WITHOUT IT",
        "Quick button",
        "Adds Lucid to the shade's quick buttons",
        "Add",
        "Open the lens when the app opens",
        "The lens needs Float over other apps and Read text on screen before a switch here can do anything. Both are just above.",
        "Search apps",
        "No app matches that name.",
        "Ten apps at most — type a name to reach any other app.",
        "Tap the lens to begin",
        "Welcome to Lucid",
        "Point it at anything on your screen and it reads it where it stands.",
        "What Text access does",
        "Lucid reads the words that sit under its lens so it can translate them. It reads only what is under the lens, never the rest of the screen, and keeps no copy.",
        "With ENGINE set to Online, those words are sent to an online translation service, with the rest of that screen as context, to be translated. With On-device, nothing leaves the phone.",
        "I agree",
        "Not now",
        "Clear the reads?",
        "The reads kept on this phone go — the lines, the answers, where and when. Nothing was uploaded, so there is no other copy and this cannot be undone.",
        "Keep them",
        "Text access",
        "Before the switch, what it does",
        "Leave the tour?",
        "The two switches can still be set up from the home page — the card there says what is missing. The tour will not come back on its own.",
        "Stay",
        "Leave",
        "Got it",
        "Permission needed",
        "The lens needs Text access",
        "Without it the lens still opens, but it reads nothing.",
        "Display over other apps",
        "Tap this to reach its switch",
        "Start now",
        "Settings › Accessibility › Lucid",
        "Greyed out? Open App info › ⋮ › Allow restricted settings first.",
        "Under %s — scroll down if it isn't there.",
        "Open settings",
        "READ",
        "TRANSLATED",
        "WHAT THE LENS READ",
        "One-time setup",
        "Allow, swipe, read",
        "Two permissions, one swipe, and the lens is on. Nothing is recorded and no frame is saved.",
        "Lets the lens sit on top of any app",
        "Reads the text under the lens",
        "Later",
        "READY",
        "Detected",
        "Read the whole sentence",
        "Copy",
        "READING",
        "ORIGINAL",
        "Speak",

        // Lines a page writes into a view after it is built. They are here so
        // the same walk over the views answers them, and where a line carries a
        // value it is asked for with [line].
        "Reads the moment the lens stops moving",
        "Only reads when you let go of the lens",
        "On-device",
        "Offline models — nothing leaves the phone",
        "On — nothing leaves the phone, whatever the engine",
        "Stop the lens",
        "1 read kept on this phone",
        "%d reads kept on this phone",
        "No packs downloaded yet",
        "1 pack downloaded",
        "%d packs downloaded",
        "Light, wherever the phone goes",
        "Dark, wherever the phone goes",
        "Allowed",
        "On — the lens can sit over any app",
        "Ready — steps 1 and 2 are on, so the lens can translate anywhere it can read.",
        "One step is on and one is off. Translation can't start until both are on.",
        "Translation can't start yet — steps 1 and 2 are what it runs on.",
        "Read and agree",
        "On — the lens can read the text under it",
        "On — the lens can read photos, video and hidden text",
        "Kept on — Android asks to share the screen each session",
        "Needed on this phone — images are read through the screen share",
        "Added",
        "In the shade — one tap turns the lens on",
        "Screen capture is on — the whole screen, every app.",
        "Screen access declined. Text access alone still works everywhere it can read.",
        "Appearance",
        "What the lens needs",
        "EVERY LANGUAGE IS ON THIS PHONE",
        "Adding…",
        "Adding %s",
        "Add %s",
        "Couldn't add %s — check the connection.",
        "Remove %s?",
        "The pack is downloaded again the next time an offline read needs it.",
        "Keep",
        "Remove",
        "Couldn't remove %s.",
        "%s removed",
        "Cleared — nothing is left on this phone",
        "Copied the original",
        "Copy original",
        "Copy translation",
        "Copied the translation",
        "Read removed",
        "TODAY",
        "YESTERDAY",
        "The one read kept on this phone goes — the line, the answer, where and when. Nothing was uploaded, so there is no other copy and this cannot be undone.",
        "All %d reads kept on this phone go — the lines, the answers, where and when. Nothing was uploaded, so there is no other copy and this cannot be undone.",
        "Translating into %s",
        "Translate from and into",
        "A read has two sides. From is Auto recognize by default: the lens works out the language of each line as it reads it, which is right almost every time. Pick a language there and every read starts from it — the answer for a screen too short or too mixed for the guess to be sure. Into is the default for every app. If you pick a language on the lens while it sits over an app, that app keeps its own choice — a chat read into German, a browser into English — and every other app still uses this one.",
        "Auto recognize — the language is worked out on every read",
        "Reads start in %s",
        "Two languages, two jobs. This one is the app itself — its tour, its buttons, its own words. English is written in; every other language is translated once by the same online engine the lens uses and then kept on this phone, which is what the arrow downloads. The card below it is the other question: the language a read comes out as, answered online every time, so nothing is ever downloaded for it.",
        "The page's own light. System follows the phone, so the app changes when the phone does; Light and Dark hold the app where you put it. The lens, its card and the sheets it opens keep their own dressing either way — they have to read over whatever is underneath them.",
        "These live in Android's own screens; Lucid can open them but never flips them for you. Steps 1 and 2 are the ground translation stands on, and without both the lens cannot start: float over other apps lets it sit on top of what you are reading, and read text on screen is what lets it see the words under it. A step 3 appears only where the phone will not give a screenshot any other way, and lasts one session. Anything past the optional line can stay off — the quick button is only the tile in the shade.",
        "Turn one on and the lens comes up over that app whenever it reaches the front — a chat, a game, a page you read every morning. Off is the app left alone. A switch only brings the lens up: nothing is read until you drag it onto something, and it still closes when you clear it. An app you have read into its own language shows a small cross on its row — tap it to forget that app's language and take the page's default back. Nothing else moves.",

        // The first-run guide: the sheet that sends someone to Android's own
        // switch, and says out loud which row to look for once they are there.
        "The lens needs to sit on top",
        "One screen to pick",
        "Android keeps \u201CDisplay over other apps\u201D off. Without it the lens cannot float over a chat or a browser, so it does nothing at all.",
        "Android keeps Text access off. Without it the lens still opens, but it reads nothing — every read comes back empty.",
        "Android asks which part of the screen to share. The lens needs the whole screen to read anything sitting on top of other apps.",
        "Accessibility",
        "Start recording or casting",
        "Entire screen",
        "%s · Off",
        "So the lens sees every app, not one",
        "\u2191 tap Lucid, then switch it on",
        "\u2191 tap it, then turn it on",
        "then this one \u2191",
        "Settings \u203A Apps \u203A Special access \u203A Display over other apps",
        "Settings \u203A Accessibility \u203A %s \u203A %s",
        "Pick Entire screen, then Start now — a single app will not do.",
        "Continue",
        "Couldn't open Accessibility settings — find Lucid in Settings › Accessibility.",
        "On phone",
        "%s is on the phone. Tap to remove it.",

        // What the lens says back while it is on screen.
        "Screen access was denied.",
        "Couldn't start screen capture.",
        "Lens paused — long-press to wake it",
        "Lens on",
        "Lucid needs the draw-over-other-apps permission.",
        "Lens is paused — long-press to wake it",
        "Lens off",
        "Translating %s into %s",
        "Copied",
        "Pinned — press ✕ to close",
        "Unpinned",
        "Voice is still starting — try again in a moment.",
        "No %s voice on this phone. Add one in Settings › Text-to-speech.",
        "The voice could not read this one.",

        // The home page's setup card, the guide that sends someone to Android's
        // own switch, and the words the lens card says while it works. These
        // were written straight into views without passing the list, so they
        // were never asked for and every page kept them in English.
        "Text access, explained",
        "One switch left",
        "Agree to what the lens reads, then allow Android's switch. Nothing is recorded and no frame is saved.",
        "Android keeps it off until you allow it — nothing is recorded, no frame is saved.",
        "1  Read and agree to what Text access does\n2  Allow the switches\n3  Swipe “Start the lens” to the right",
        "1  Allow both switches\n2  Swipe “Start the lens” to the right\n3  Drag the lens onto any text — that’s it",
        "1  Allow the switch\n2  Swipe “Start the lens” to the right\n3  Drag the lens onto any text — that’s it",
        "The lens still needs permission to be used",
        "Turn the lens off",
        "Switch the theme",
        "The app's own words — English is built in",
        "Download this language",
        "Swap the two languages",
        "Tap either half · the ring swaps them",
        "↑ the switch is here",
        "Close",
        "Pin the card",
        "Unpin the card",
        "Previous sentence",
        "Next sentence",
        "Speak the translation",
        "Stop reading aloud",
        "Close the reading sheet",
        "FROM",
        "INTO",
        "TRANSLATING",
        "Translating…",
        "COULDN'T SWITCH",
        "Reading…",
        "NOTHING FOUND",
        "No readable text in the frame.\nDrag the lens over a message or caption and tap it again.",
        "TROUBLE",
        "READ AS",
        "Trying online",
        "ALREADY %s",
        "Translator unavailable.",
        "Something went wrong while reading.",
        "Nothing under the lens — move it onto the words.",
        "Nothing here to read.",
        "Nothing here to read. Turn on screen capture in Lucid to read photos and video.",
        "Couldn't grab a frame. Try again.",
        "Couldn't switch language just now.",
        "this app",
        "Lucid — tap to begin",
        "Allow “Float over other apps” in Lucid first.",
        "Allow Text access in Lucid first.",
        "Couldn't start the lens — open Lucid once.",
        "Couldn't stop the lens — open Lucid.",
        "Open the shade, tap the pencil, and drag Lucid into your quick buttons.",
        "This phone has no quick buttons to add to.",
        "Lucid is in your quick buttons — tap it from the shade.",
        "Lucid is already in your quick buttons.",
        "Not added — the shade's pencil can still drag it in.",
        "Couldn't open Settings — find Lucid under Display over other apps.",
        "Couldn't ask for the screen — try again from Lucid's home page.",
        "Couldn't open that screen — go to Settings › Apps › Special access › Display over other apps.",
        "Translate from: auto recognize. Every read works its language out. Tap to pin one.",
        "Translate from %s. Tap to change it.",
        "Translate into %s. Tap to change it.",
        "%s appearance",
        "Open the lens over %s",
        "Clear %s for %s — its reads go back to %s",
        "%s forgotten — %s reads into %s",
        "The lens is on — it floats over your apps.",
        "The lens is off.",
        "Lens paused — hold to wake it",
        "Search %d languages",
        "Jump to a letter",
        "A pack is fetched once by the on-device translator and kept on this phone. Lucid never sees what you read.",
        "The on-device translator is not answering just now. The packs cannot be read or added until it does.",
        "ON THIS PHONE  ·  %d",
        "Find Lucid text access",
        "Drop the lens here to turn it off",
        "Lens is on",
        "Tap the lens over any text to translate it.",
        "Turn off",
        "What this means",
        "Lucid text access",
        "Lets the lens read the text under it",
        "The app's own words — English is built in.",
        "%s is on this phone",
        "Download %s",
        "%s → %s",
        "%s  ▾",
        "Auto recognize (%s)  ▾",
        "Auto recognize  ▾",
        "Switch to light",
        "Switch to dark",
        "Allow Lucid to float over other apps first.",
        "Lens session",
        "Lucid lens",

        // Drawn on the tour's own mock screens, which no view walk can reach.
        "Japanese",
        "English",
        "Tomorrow's meeting starts at ten.",
        "on-device · 0.3s",
        "Thu, 19 Nov",
        "INSTALLED APPS",
        "GENERAL",
        "SERVICES",
        "Not allowed",
        "Select to Speak",
        "Voice Access",
        "Font size",
        "Default",
        "Colour correction",
        "Accessibility shortcuts",
        "Text-to-speech output",
        "Call",
        "Message",
    )

    /**
     * Everything a pack has to carry: the tour's lines by name, and the pages'
     * lines by the words they are.
     */
    private val source: Map<String, String> = english + lines.associateWith { it }

    /**
     * Every English sentence the app can put on a screen.
     *
     * A page is walked for the words it is showing, and those words are the
     * sentences themselves — including the tour's, which are written under keys
     * ("tour.4.body") and never appear as a key of their own. Without this set
     * the whole tour was invisible to the walk: every other page filled itself
     * in and the deck stayed English.
     */
    private val translatable: Set<String> = english.values.toHashSet() + lines

    /** A sentence and the name the app gives it ("tour.4.body"), both ways. */
    private val keyOf: Map<String, String> =
        english.entries.associate { (key, written) -> written to key }

    /** Packs already read from disk, so a page of words does not read the file twice. */
    private val cache = HashMap<String, Map<String, String>>()

    /** The hand-written lines in the APK, by language, read once. */
    private val seeds = ConcurrentHashMap<String, Map<String, String>>()

    /** Languages this build carries no written lines for; asked once, not again. */
    private val seedless = CopyOnWriteArraySet<String>()

    /* ── a page's own words, asked for as it opens ─────────────────────── */

    /** The work pages hand over: lines with no words yet, per language. */
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val missing = HashMap<String, LinkedHashSet<String>>()

    /** The languages with a page's words in flight. One sweep at a time. */
    private val filling = HashSet<String>()

    /** Languages whose page asked for its words and got none back, this run. */
    private val failedPages = HashSet<String>()

    /** Languages whose page has its own words now — nothing left to ask for. */
    private val donePages = HashSet<String>()

    /**
     * How a page's own lines stand: nothing asked for, being translated now,
     * in the page, or not coming.
     *
     * This is what a screen draws as the wait. Without it a pick looked like
     * nothing at all — the page stayed English for a second or two with no sign
     * that anything was happening, and a page that could not be fetched looked
     * exactly like one that was still on its way.
     */
    enum class Fill { NONE, WORKING, DONE, FAILED }

    /** A screen that wants to hear a page's own lines arrive. Called on Main. */
    fun interface Watcher {
        fun onPageFill(code: String, fill: Fill, done: Int, total: Int)
    }

    /** Where each language's newest page stands, and the count it is on. */
    private val fills = HashMap<String, Fill>()
    private val counts = HashMap<String, IntArray>()

    private val watchers = CopyOnWriteArraySet<Watcher>()

    fun watch(watcher: Watcher) {
        watchers += watcher
    }

    fun unwatch(watcher: Watcher) {
        watchers -= watcher
    }

    /** Where [code]'s page is: nothing asked, working, in its words, or failed. */
    fun pageFill(code: String): Fill = synchronized(missing) { fills[code] ?: Fill.NONE }

    /** Lines answered and lines asked for, for the screen drawing the wait. */
    fun pageCount(code: String): Pair<Int, Int> = synchronized(missing) {
        val count = counts[code] ?: return@synchronized 0 to 0
        count[0] to count[1]
    }

    private fun tellFill(code: String, fill: Fill, done: Int, total: Int) {
        synchronized(missing) {
            fills[code] = fill
            counts[code] = intArrayOf(done, total)
        }
        for (watcher in watchers) watcher.onPageFill(code, fill, done, total)
    }

    /**
     * Whether [code]'s page is already written in it.
     *
     * A page that has just filled itself in has nothing to explain, so the
     * corner goes quiet instead of announcing a translation that already
     * happened.
     */
    fun pageTranslated(code: String): Boolean = synchronized(missing) { code in donePages }

    /**
     * Whether [code]'s page was asked for and nothing came back.
     *
     * The difference between "translating as you read" and "could not fetch a
     * single line" is the difference between a promise and an excuse, and the
     * page says which one it is from this.
     */
    fun failedForPage(code: String): Boolean = synchronized(missing) { code in failedPages }

    /** The newest page drawn in each language, so an answer can land in it. */
    private val newest = HashMap<String, WeakReference<View>>()

    /** How many lines are in the list a language has to translate. */
    val size: Int get() = source.size

    /**
     * One line of the app, in the language in force. English is the floor: a
     * pack that is missing, half written or out of date reads as the words it
     * was written in, never as a blank or a key.
     */
    fun t(context: Context, key: String): String {
        val pack = pack(context, Prefs.uiLanguage(context))
        val written = english[key] ?: key
        // Two keys answer the same line. A whole-list fetch is keyed by the
        // key, while a page asks for the sentence it is showing and gets it
        // back under that sentence — so a line the app names ("tour.1.title")
        // must be looked for both ways, or the tour stays English while every
        // other page translates.
        return pack[key] ?: pack[written] ?: written
    }

    /** [t], with the values the line was written to hold. */
    fun t(context: Context, key: String, vararg values: Any): String =
        String.format(t(context, key), *values)

    /**
     * A sentence the page built itself, in the language in force: news about a
     * download, a count of packs, the word on a button that changes as it is
     * pressed. Written in English where it is used, answered by the pack when
     * the language has one, and left alone otherwise.
     */
    fun line(context: Context, english: String): String =
        pack(context, Prefs.uiLanguage(context))[english] ?: english

    /** [line], with the values the sentence was written to hold. */
    fun line(context: Context, english: String, vararg values: Any): String =
        String.format(line(context, english), *values)

    /** The English side of one line, for the picker's previews and for tests. */
    fun plain(key: String): String = english[key] ?: key

    /** Whether every line the pages are written in is unique, so a pack can be keyed by it. */
    internal fun linesAreUnique(): Boolean = lines.size == lines.distinct().size

    /** Whether a pack would carry [line] — the source of truth for one sentence. */
    internal fun carries(line: String): Boolean = source.containsKey(line)

    /**
     * Puts the app's own words on the screen into the language in force.
     *
     * The pages are written in English — in the layouts, and in the code that
     * fills them — and a pack is keyed by that English, so this walks the views
     * once and swaps every line it has a translation for. A line the pack does
     * not know is left exactly as written: English is the floor, and a page
     * added tomorrow reads in English until its words are added to [lines].
     * Called after a page is filled, and again after anything that rewrites it.
     */
    fun apply(context: Context, root: View) {
        val code = Prefs.uiLanguage(context)
        if (code == "en" || code.isBlank()) return
        val pack = pack(context, code)
        translate(root, pack)
        // Whatever this page says that the phone has no words for yet is asked
        // for now, and swapped in when it arrives: a language is never waited
        // for, it is simply finished in the page that is open.
        newest[code] = WeakReference(root)
        fill(context, code, root, pack)
    }

    /**
     * Asks for the lines [root] is showing that [code] has no words for, and
     * puts them into the page as they come back.
     *
     * This is what replaced the wait. Picking a language used to start a sweep
     * of every line the app can say — a few hundred requests — and until the
     * last one landed the pages stayed English, so the language looked broken
     * until the download was done. A page shows a few dozen lines, though, and
     * those are the ones a person is looking at: they are asked for when the
     * page is drawn, kept on the phone like any other pack, and the rest of the
     * app fills itself in the same way as it is visited. The arrow in Settings
     * is still the way to keep all of it here at once, for a phone going
     * somewhere without a connection.
     */
    private fun fill(context: Context, code: String, root: View, pack: Map<String, String>) {
        val wanted = LinkedHashSet<String>()
        gather(root, pack, wanted)
        // A language whose words are written out by hand and shipped in the
        // APK is put on the phone in one go by the fetch that runs as the app
        // starts — every line of it, this page's included. Asking here would be
        // the same lines twice, and a machine answer that landed after the
        // whole list could replace its checked words with its own. The corner
        // still says the language is being translated: that fetch is running,
        // and the page reads in it the moment the list is on the phone.
        if (seeded(context, code)) {
            AppLanguage.ensure(context, code)
            return
        }
        var working = false
        var done = 0
        var total = 0
        synchronized(missing) {
            if (wanted.isEmpty()) {
                // Nothing left to ask for: this page is already in its
                // language, and the corner has nothing to explain.
                donePages += code
                fills[code] = Fill.DONE
                counts[code] = intArrayOf(0, 0)
            } else {
                missing.getOrPut(code) { LinkedHashSet() }.addAll(wanted)
                // A page that is showing something new is no longer finished.
                donePages -= code
                // A page's first words start a fresh count; lines added while
                // a sweep is already running join the count it has.
                if (fills[code] != Fill.WORKING) counts[code] = intArrayOf(0, 0)
                val count = counts[code]!!
                count[1] += wanted.size
                fills[code] = Fill.WORKING
                working = true
                done = count[0]
                total = count[1]
            }
        }
        tellFill(code, if (working) Fill.WORKING else Fill.DONE, done, total)
        if (!working) return
        Log.d("LucidUi", "fill $code: ${wanted.size} new lines")
        if (!filling.add(code)) return
        val app = context.applicationContext
        scope.launch {
            try {
                pump(app, code)
            } finally {
                filling.remove(code)
            }
        }
    }

    /** The English lines a page is showing that [pack] cannot answer. */
    private fun gather(view: View, pack: Map<String, String>, into: MutableSet<String>) {
        if (view is TextView) {
            for (line in listOfNotNull(view.text?.toString(), view.hint?.toString())) {
                if (line.isNotBlank() && line in translatable && words(line, pack) == null) into += line
            }
        }
        if (view is ViewGroup) {
            for (index in 0 until view.childCount) gather(view.getChildAt(index), pack, into)
        }
    }

    /** Sends what the pages have asked for, one page's worth at a time. */
    private suspend fun pump(app: Context, code: String) {
        while (true) {
            val batch = synchronized(missing) {
                val set = missing[code]
                if (set.isNullOrEmpty()) {
                    missing.remove(code)
                    null
                } else {
                    set.toList().also { set.clear() }
                }
            } ?: return
            // A phone with nowhere to ask leaves the page in English until it
            // has one: English is the floor, never a blank. The wait stops
            // rather than spinning on a request that cannot be made.
            if (!AppLanguage.online(app)) {
                Log.d("LucidUi", "pump $code: no network")
                val (done, total) = pageCount(code)
                tellFill(code, Fill.FAILED, done, total)
                return
            }
            Log.d("LucidUi", "pump $code: asking ${batch.size}")
            val answered = answers(app, batch, code)
            Log.d("LucidUi", "pump $code: ${batch.size} asked, ${answered.size} answered")
            if (answered.isEmpty()) {
                // Both engines gave nothing. A page left in English may say so
                // rather than repeating that it is translating, so it is noted
                // here and read back by [failedForPage].
                synchronized(missing) { failedPages += code }
                val (done, total) = pageCount(code)
                tellFill(code, Fill.FAILED, done, total)
                return
            }
            var done = 0
            var total = 0
            val left = synchronized(missing) {
                failedPages -= code
                val count = counts[code] ?: intArrayOf(0, 0).also { counts[code] = it }
                count[0] += answered.size
                done = count[0]
                total = count[1]
                // With nothing left in the queue this page is in its language.
                val empty = missing[code].isNullOrEmpty()
                if (empty) donePages += code
                empty
            }
            merge(app, code, answered)
            // A page in its own words stops explaining itself; one still
            // waiting keeps the wait up for the lines that have not landed.
            tellFill(code, if (left) Fill.DONE else Fill.WORKING, done, total)
            val fresh = withContext(Dispatchers.IO) { pack(app, code) }
            val view = newest[code]?.get()
            if (view != null) {
                withContext(Dispatchers.Main) {
                    if (view.isAttachedToWindow) translate(view, fresh)
                }
            }
        }
    }

    /** [lines] translated a few at a time, keyed by the English they answer. */
    private suspend fun answers(
        context: Context,
        lines: List<String>,
        code: String,
    ): Map<String, String> =
        withContext(Dispatchers.IO) {
            // The whole page in one request first. A page is two dozen lines and
            // the engine keeps newlines, so one POST answers all of them — where
            // asking line by line meant a dozen waits in a row, which is what a
            // page that "takes too long" was. The count is the check: an answer
            // that did not come back lined up is not used, and the page falls
            // back to the line-by-line path below.
            block(lines, code)?.let { return@withContext it }
            coroutineScope {
                val out = ConcurrentHashMap<String, String>()
                val next = AtomicInteger(0)
                repeat(FILLERS) {
                    launch {
                        while (true) {
                            val index = next.getAndIncrement()
                            if (index >= lines.size) break
                            val line = lines[index]
                            ask(context, line, code)?.let { out[line] = it }
                            delay(FILL_GAP_MS)
                        }
                    }
                }
                out
            }
        }

    /**
     * [lines] asked for in one request, keyed by the English they answer; null
     * when the answer does not come back line for line, because a block that
     * cannot be trusted is worse than one asked for a line at a time.
     */
    private suspend fun block(lines: List<String>, code: String): Map<String, String>? =
        withContext(Dispatchers.IO) {
            if (lines.size < 2) return@withContext null
            // A line that carries its own newline cannot be counted back out of
            // a block; it is left to the per-line path.
            if (lines.any { it.contains('\n') }) return@withContext null
            val answer = runCatching { askRemote(lines.joinToString("\n"), code) }
                .getOrNull()?.takeIf { it.isNotBlank() } ?: return@withContext null
            val pieces = answer.split('\n').map { it.trim() }
            if (pieces.size != lines.size) return@withContext null
            val out = LinkedHashMap<String, String>()
            for (index in lines.indices) {
                if (!TranslateNet.fitsTarget(code, pieces[index])) return@withContext null
                out[lines[index]] = pieces[index]
            }
            out
        }

    /** Keeps [added] beside what the phone already had, as one pack. */
    private suspend fun merge(context: Context, code: String, added: Map<String, String>) =
        withContext(Dispatchers.IO) {
            val merged = HashMap(pack(context, code))
            // Only what the phone has no words for yet. A whole list that
            // finished while this page's answers were in flight is newer than
            // them, and replacing its lines with these would undo it.
            for ((line, words) in added) merged.putIfAbsent(line, words)
            runCatching { write(context, code, merged) }
            cache.remove(code)
        }

    /**
     * Requests in flight for one page, at once, and the breath between two.
     *
     * Two, not the four this started with: a page is a couple of dozen lines,
     * and a burst is what gets a shared address refused — after which nothing
     * is translated at all. Slow enough to be welcome, fast enough that a page
     * is in its own language while it is still being looked at.
     */
    private const val FILLERS = 2
    private const val FILL_GAP_MS = 120L

    /**
     * [line] in the language of [pack], or null when it has no words for it.
     *
     * A sentence is answered by its own entry, and, failing that, by the name
     * the app gives that sentence: the tour's lines are stored under
     * "tour.4.body", and a page that carries the sentence itself still has to
     * find them.
     */
    private fun words(line: String, pack: Map<String, String>): String? =
        pack[line] ?: pack[keyOf[line]]

    private fun translate(view: View, pack: Map<String, String>) {
        if (view is TextView) {
            view.text?.toString()?.let { words(it, pack)?.let { said -> view.text = said } }
            view.hint?.toString()?.let { words(it, pack)?.let { said -> view.hint = said } }
        }
        if (view is ViewGroup) {
            for (index in 0 until view.childCount) translate(view.getChildAt(index), pack)
        }
    }

    /**
     * Whether every word of the app is already on the phone in [code]. English
     * is built in. A page that filled itself in counts as a start, not a
     * finish: the arrow stays until the whole list is here for offline use.
     */
    fun has(context: Context, code: String): Boolean {
        if (code == "en") return true
        val pack = pack(context, code)
        // Every sentence the app can put on a screen — not every key. A page is
        // answered by the words on it, and a line the app names by key
        // ("tour.1.title") is read through the sentence that key stands for,
        // so a pack that carries the sentences is complete even though it
        // never repeats them under the tour's names. Counting keys said a
        // hand-written pack was half-finished for ever.
        //
        // A pack is keyed by those names, though, so a sentence is answered by
        // its own entry or by the key that stands for it — otherwise a pack the
        // download had just written read as empty here, the app stayed on
        // "translates as pages open", and the page in front never took its new
        // words, because nothing ever said the language was ready.
        return translatable.all { pack[it] != null || pack[keyOf[it]] != null }
    }

    /**
     * How many of the app's lines [code] already has on the phone — all of them
     * for English, which is the words themselves.
     */
    fun count(context: Context, code: String): Int =
        if (code == "en" || code.isBlank()) source.size else pack(context, code).size

    /**
     * Settles every line into [code] and keeps the answer, or says why not.
     *
     * A handful of lines per request: the engine keeps newlines, so a block of
     * the list comes back as the same lines, and the count is checked before any
     * of them are used. Three requests are in flight at once, with a beat
     * between them, so the public endpoint does not read the download as a
     * burst; a block that does not come back lined up is asked for a line at a
     * time instead. A language that cannot be answered stops the whole thing —
     * half a pack is worse than none, because the app would read in two
     * languages at once.
     */
    suspend fun download(
        context: Context,
        code: String,
        onProgress: (done: Int, total: Int) -> Unit = { _, _ -> },
    ): Result<Int> = withContext(Dispatchers.IO) {
        if (code == "en") return@withContext Result.success(0)
        val entries = source.entries.toList()
        // Lines written out by hand and shipped in the APK are taken as they
        // are; only what is not written there is asked of the engine. So the
        // wait, the progress and the file written at the end are the same as
        // any other language's — German is made at launch like the rest — and
        // a seeded language needs no connection at all.
        val out = ConcurrentHashMap<String, String>()
        seed(context, code)?.let { written ->
            // A line the app names by key ("tour.1.title") is answered by the
            // sentence that key stands for, so the written pack is read both
            // ways here. Without the second look the tour's lines were the only
            // ones left to ask for — twenty-five of them, which is minutes of
            // "translating" for words that were already written down.
            for ((key, line) in source) {
                (written[key] ?: written[line])?.let { out[key] = it }
            }
        }
        // What the page fills already brought onto the phone is not asked for a
        // second time: a language picked on one page and finished in the
        // background is most of the way to a whole pack already.
        runCatching { pack(context, code) }.getOrNull()?.forEach { (key, line) ->
            out.putIfAbsent(key, line)
        }
        val next = AtomicInteger(0)
        val done = AtomicInteger(out.size)
        withContext(Dispatchers.Main) { onProgress(done.get(), entries.size) }
        val lost = AtomicReference<Throwable?>(null)
        coroutineScope {
            repeat(WORKERS) {
                launch {
                    while (true) {
                        if (lost.get() != null) break
                        // A handful of lines per request, not one: the engine
                        // keeps newlines, so the whole list is a fraction of
                        // the requests — which is the difference between a
                        // pack that lands in seconds and one that took minutes
                        // of "fetching" for words the app was already showing.
                        val chunk = ArrayList<Map.Entry<String, String>>()
                        while (chunk.size < PACK_BATCH) {
                            val index = next.getAndIncrement()
                            if (index >= entries.size) break
                            val entry = entries[index]
                            // Already written out by hand and shipped: nothing to ask.
                            if (out.containsKey(entry.key)) continue
                            chunk += entry
                        }
                        if (chunk.isEmpty()) break
                        val together = block(chunk.map { it.value }, code)
                        if (together != null) {
                            for (entry in chunk) {
                                out[entry.key] = together[entry.value] ?: continue
                            }
                            withContext(Dispatchers.Main) {
                                onProgress(done.addAndGet(chunk.size), entries.size)
                            }
                            delay(GAP_MS)
                            continue
                        }
                        for (entry in chunk) {
                            val translated = ask(context, entry.value, code)
                            if (translated == null) {
                                lost.compareAndSet(null, IllegalStateException("no answer for ${entry.key}"))
                                break
                            }
                            out[entry.key] = translated
                            withContext(Dispatchers.Main) { onProgress(done.incrementAndGet(), entries.size) }
                            delay(GAP_MS)
                        }
                    }
                }
            }
        }
        lost.get()?.let { return@withContext Result.failure(it) }
        withContext(Dispatchers.Main) { onProgress(done.get(), entries.size) }
        val saved = runCatching { write(context, code, out) }
        if (saved.isFailure) return@withContext Result.failure(saved.exceptionOrNull()!!)
        cache.remove(code)
        Result.success(out.size)
    }

    /** Requests in flight at once, and the breath taken between two of them. */
    private const val WORKERS = 3
    private const val GAP_MS = 100L

    /** Lines one request may carry when a whole pack is being fetched. */
    private const val PACK_BATCH = 8

    /** Forgets a pack — the arrow's way back after a bad download. */
    fun remove(context: Context, code: String) {
        cache.remove(code)
        runCatching { file(context, code).delete() }
    }

    /**
     * Deletes the packs this version can no longer read.
     *
     * Uninstalling Lucid already takes every pack with it: these files and the
     * ML Kit models both live in the app's own storage, which Android deletes
     * with the package. What uninstall cannot reach is a pack the app retires
     * itself — bumping [VERSION] makes every pack on the phone unreadable, and
     * without this the files would sit there, counted against the person's
     * storage, for as long as the app stays installed. A `.part` left behind by
     * a download the phone cut short is the same dead weight. Runs as the app
     * starts, before any screen can read a pack.
     */
    fun sweep(context: Context) {
        for (name in sweep(dir(context))) cache.remove(name.removeSuffix(".json"))
    }

    /**
     * Deletes every file in [dir] that cannot be read, and answers the names it
     * took. Split from the context so a plain JVM test can hand it a folder.
     */
    internal fun sweep(dir: File): List<String> {
        val files = dir.listFiles() ?: return emptyList()
        val taken = ArrayList<String>()
        for (file in files) {
            val readable = file.name.endsWith(".json") && runCatching {
                JSONObject(file.readText()).optInt("v", 0) == VERSION
            }.getOrDefault(false)
            if (!readable && file.delete()) taken.add(file.name)
        }
        return taken
    }

    /* ── the file ────────────────────────────────────────────────────── */

    private fun file(context: Context, code: String) = File(dir(context), "$code.json")

    private fun dir(context: Context) =
        File(context.filesDir, "ui").apply { runCatching { mkdirs() } }

    /**
     * The pack on the phone, read once and kept. A file written by an older
     * version of the list counts as absent, which is what brings the arrow back.
     *
     * Only the phone is read. A language that came written out by hand in the
     * APK ([seed]) is not the pack: it is what the fetch of that language is
     * made from, so a language is made the same way every time — through
     * [download], which says it is happening in the corner — and there is no
     * second kind of pack that is here before anything has run.
     */
    private fun pack(context: Context, code: String): Map<String, String> {
        if (code == "en" || code.isBlank()) return emptyMap()
        cache[code]?.let { return it }
        val file = file(context, code)
        val loaded = if (file.exists()) {
            runCatching { file.readText() }.getOrNull()?.let { read(it, code) }
        } else null
        val answer = loaded ?: emptyMap()
        cache[code] = answer
        return answer
    }

    /** A pack's JSON as words, or null when it was written by another version. */
    private fun read(json: String, code: String): Map<String, String>? = runCatching {
        val root = JSONObject(json)
        if (root.optInt("v", 0) != VERSION) return@runCatching null
        val strings = root.optJSONObject("strings") ?: return@runCatching null
        val map = HashMap<String, String>()
        strings.keys().forEach { key ->
            val value = strings.optString(key)
            // A pack is not trusted blindly: a line answered in a script the
            // language does not use is a mistake from somebody else's
            // translation memory, and it reads as noise in the middle of a
            // page. Such a line is dropped, and its English stands.
            if (value.isNotBlank() && TranslateNet.fitsTarget(code, value)) map[key] = value
        }
        map
    }.getOrNull()

    /**
     * Whether [code]'s words come written out by hand in this build. Such a
     * language needs no connection and no engine: [download] copies the written
     * lines onto the phone, which is why a phone that has German here has it
     * offline from the first frame after the copy.
     */
    fun seeded(context: Context, code: String): Boolean = !seed(context, code).isNullOrEmpty()

    /**
     * The lines that came written out by hand in the APK for [code], if this
     * build carries any.
     *
     * German is one, and it is here rather than in `ui` because it is not a
     * pack: a machine engine is not good enough for the app's own voice — it
     * rendered "Text access" as `Text "kein Zugriff"` and "Clear all" as a
     * filter reset — so those lines were written out and checked, and the fetch
     * reads them instead of asking. Read once and kept: the file does not change
     * while the app runs.
     */
    private fun seed(context: Context, code: String): Map<String, String>? {
        seeds[code]?.let { return it }
        if (code in seedless) return null
        val written = runCatching {
            context.assets.open("ui-seed/$code.json").bufferedReader().use { it.readText() }
        }.getOrNull()?.let { read(it, code) }
        if (written == null) seedless += code else seeds[code] = written
        return written
    }

    private fun write(context: Context, code: String, strings: Map<String, String>) {
        val root = JSONObject().apply {
            put("v", VERSION)
            put("code", code)
            put("strings", JSONObject().apply { strings.forEach { (k, v) -> put(k, v) } })
        }
        val file = file(context, code)
        // Written beside and moved into place, so a download cut short by the
        // phone sleeping cannot leave half a pack where a whole one belongs.
        val temp = File(file.parentFile, "${file.name}.part")
        temp.writeText(root.toString())
        if (!temp.renameTo(file)) {
            file.writeText(root.toString())
            temp.delete()
        }
    }

    /* ── the request ─────────────────────────────────────────────────── */

    /**
     * One line, translated. The engine's first row of segments is the answer;
     * the source is said out loud as English so a short line is never mistaken
     * for something to detect.
     *
     * The request is [TranslateNet]'s, the same POST a read makes. That is not
     * tidiness: a GET to this endpoint answers with Google's "Sorry…" page
     * (HTTP 429) from the shared addresses of a carrier network, so a language
     * download could fail on a phone that was plainly online — and the page
     * said the download could not be made for no reason the person could act on.
     */
    private fun askRemote(line: String, code: String): String? = runCatching {
        val body = TranslateNet.ask(
            TranslateNet.params(query = line, target = code, source = "en", reading = false),
            text = line,
            target = code,
            source = "en",
        ) ?: return@runCatching null
        val segments = JSONArray(body).optJSONArray(0) ?: return@runCatching null
        val text = StringBuilder()
        for (index in 0 until segments.length()) {
            val segment = segments.optJSONArray(index) ?: continue
            if (segment.isNull(0)) continue
            text.append(segment.optString(0))
        }
        text.toString().trim().ifEmpty { null }
    }.getOrNull()

    /**
     * One line through the phone's own translation model, or null when the pair
     * has no model or it did not arrive in time.
     *
     * This is the third engine, and the one that makes a pick possible on a
     * network that serves neither of the other two: both remote services can be
     * refusing this address at once — Google by redirect, MyMemory when its
     * anonymous allowance for the day is gone — and "the service didn't answer"
     * then reads as a fault in the app, on a phone with a full signal. ML Kit
     * keeps the model on the phone once fetched, so it also answers with nothing
     * connected after that.
     */
    private val deviceLock = Mutex()

    /** Languages whose model is on the phone, so a line is a local call. */
    private val deviceReady = ConcurrentHashMap.newKeySet<String>()

    /**
     * Languages whose model could not be fetched this run. Asked once, not
     * per line: a model that will not download must not hold up a page for a
     * minute for every line it shows, which is what an "endless" spinner was.
     */
    private val deviceDead = ConcurrentHashMap.newKeySet<String>()

    /**
     * One translator per language, kept: building one per line meant loading
     * the model from disk for every sentence, which turned a page of thirty
     * lines into half a minute of nothing.
     */
    private val deviceClients = ConcurrentHashMap<String, com.google.mlkit.nl.translate.Translator>()

    private fun deviceClient(code: String): com.google.mlkit.nl.translate.Translator? {
        deviceClients[code]?.let { return it }
        val target = Languages.forModel(code) ?: return null
        val options = TranslatorOptions.Builder()
            .setSourceLanguage("en")
            .setTargetLanguage(target)
            .build()
        val fresh = runCatching { Translation.getClient(options) }.getOrNull() ?: return null
        val kept = deviceClients.putIfAbsent(code, fresh)
        if (kept != null) {
            runCatching { fresh.close() }
            return kept
        }
        return fresh
    }

    private suspend fun askOnDevice(line: String, code: String): String? =
        withContext(Dispatchers.Default) {
            if (code in deviceDead) return@withContext null
            if (!warmDevice(code)) return@withContext null
            // One line at a time on the shared model: it is not a service, and
            // a burst of parallel calls only queues behind the same lock.
            deviceLock.withLock { deviceLine(line, code) }
        }

    /**
     * The model for [code], fetched once and remembered — true when it is on
     * the phone. The first call is the download, and it is the only one that
     * is allowed to take a minute.
     */
    private suspend fun warmDevice(code: String): Boolean {
        if (code in deviceReady) return true
        val client = deviceClient(code) ?: return false
        var ready = false
        deviceLock.withLock {
            if (code in deviceReady) {
                ready = true
                return@withLock
            }
            try {
                ready = withTimeoutOrNull(MODEL_TIMEOUT_MS) {
                    client.downloadModelIfNeeded(DownloadConditions.Builder().build()).await()
                    true
                } ?: false
            } catch (error: Throwable) {
                Log.d("LucidUi", "on-device $code model failed: $error")
            }
        }
        if (ready) deviceReady += code else deviceDead += code
        Log.d("LucidUi", "device $code ready=$ready")
        return ready
    }

    private suspend fun deviceLine(line: String, code: String): String? {
        val client = deviceClient(code) ?: return null
        return try {
            withTimeoutOrNull(LINE_TIMEOUT_MS) {
                client.translate(line).await()
            }?.takeIf { it.isNotBlank() && TranslateNet.fitsTarget(code, it) }
        } catch (error: Throwable) {
            Log.d("LucidUi", "on-device $code failed: $error")
            null
        }
    }

    /**
     * [line] in [code], from any engine that will answer: the network first,
     * because its text reads better, and the phone's own model when neither
     * remote service does. An answer in the wrong script is not an answer, so a
     * remote reply is checked before it is taken.
     */
    private suspend fun ask(context: Context, line: String, code: String): String? {
        val remote = askRemote(line, code)
        if (remote != null && TranslateNet.fitsTarget(code, remote)) return remote
        return askOnDevice(line, code) ?: remote
    }

    /**
     * How long a first-use model may take. Generous on purpose: it is tens of
     * megabytes, and the phone that needs this is the one on a network the
     * remote engines refuse. Paid once per language, never per line.
     */
    private const val MODEL_TIMEOUT_MS = 60_000L

    /** One line on a model already on the phone is a local call, not a wait. */
    private const val LINE_TIMEOUT_MS = 8_000L

}
