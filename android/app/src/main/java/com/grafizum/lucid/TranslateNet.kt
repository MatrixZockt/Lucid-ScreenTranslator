package com.grafizum.lucid

import org.json.JSONArray
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.util.concurrent.TimeUnit

/**
 * The one request the app makes to translate a line, with a second engine
 * behind the first.
 *
 * Google's keyless endpoint is the engine: it answers a whole screen in one
 * POST and the answer is good. What it also does, from some networks, is refuse
 * — a 302 to `google.com/sorry`, or a 429 — because the address it sees is one
 * thousands of other people share. That is exactly what a phone on a carrier's
 * own Wi-Fi looks like, and it is what left the app drawing its pages in English
 * with nothing to say for it: every request came back empty, so no line was ever
 * translated.
 *
 * So there are two engines now, in this order:
 *
 *  1. Google, by POST. A POST and not a GET: the same endpoint answers a plain
 *     GET with the "Sorry…" page from ordinary phone networks, while the form
 *     body sent as a POST comes back with the answer. A POST also removes the
 *     length ceiling a GET has — a block of Japanese is nine percent-encoded
 *     bytes per character.
 *  2. MyMemory, when Google will not answer at all. It needs no key, takes a
 *     sentence at a time, and is not behind the same refusal — which is what
 *     makes the app work on the phone that started all this.
 *
 * When Google is refusing, it is given a rest for a few minutes rather than
 * asked again for every line: hammering a refused address is how an address
 * stays refused.
 */
internal object TranslateNet {

    /**
     * A browser's own string. A made-up one ("Lucid/1.0") is a request no
     * browser would ever send, and some networks — and the endpoint itself —
     * treat it as one to be shown the door.
     */
    private const val BROWSER =
        "Mozilla/5.0 (Linux; Android 14) AppleWebKit/537.36 (KHTML, like Gecko) " +
            "Chrome/130.0 Mobile Safari/537.36"

    /**
     * The two Google hosts, the one that answers first. Both speak the same
     * protocol and return the same JSON; the second is the older sibling under
     * the same service, so one host refusing a network is not the end of a read.
     */
    private val HOSTS = listOf(
        "https://translate.googleapis.com/translate_a/single",
        "https://clients5.google.com/translate_a/single",
    )

    /** One host's answer: the status it gave, its body when that was a 2xx, and where it pointed. */
    private class Answer(val status: Int, val body: String? = null, val location: String? = null)

    /**
     * After a refusal, how long Google is left alone before it is tried again.
     *
     * A refusal is about the address, not the sentence: the same reply comes
     * back for every line until the network changes. Two minutes was short
     * enough that a newly opened page asked again, paid the whole wait, and was
     * refused again — which read as a page that never translated.
     */
    private const val REST_MS = 30 * 60 * 1000L

    @Volatile
    private var googleRestsUntil = 0L

    /**
     * One probe at a time. A page asks for its lines a few at a time, and each
     * of those used to make its own two-host probe: six lines meant six waits
     * of ten seconds before the engine that works was even asked. Now the first
     * one probes and the rest wait for its verdict, so the refusal is paid once
     * and every later line goes straight to the engine that answers.
     */
    private val probeLock = Object()
    private var probing = false

    /** How long a line waits for another's probe before going on without it. */
    private const val PROBE_WAIT_MS = 25_000L

    /** After the daily allowance is gone, how long MyMemory is left alone. */
    private const val QUOTA_REST_MS = 10 * 60 * 1000L

    @Volatile
    private var myMemoryRestsUntil = 0L

    /**
     * The engine's JSON for [params], or null when no engine answered.
     *
     * [text], [target] and [source] are what the second engine needs; they are
     * the same sentence the form body already carries, passed alongside it.
     * A caller that has only the body still gets Google, and gets a null rather
     * than a wrong sentence when Google refuses.
     *
     * The answer is always shaped like Google's, whichever engine produced it,
     * so a read, a word list and the app's own pages all parse it the same way.
     */
    fun ask(
        params: String,
        text: String? = null,
        target: String? = null,
        source: String = "en",
    ): String? {
        google(params)?.let { return it }
        if (text.isNullOrBlank() || target.isNullOrBlank()) return null
        // The second engine, and the one that answers on networks where Google
        // and the free allowance both refuse: Bing's own web translator speaks
        // the same public protocol with no key, and covers every language the
        // app lists.
        bing(text, target, source)?.let { return asGoogle(it, source) }
        // An allowance that is gone stays gone for the day, so the same refusal
        // is not asked for once per line: the caller falls through to the
        // phone's own model instead, which answers at once.
        if (System.currentTimeMillis() < myMemoryRestsUntil) return null
        val translated = myMemory(text, target, source) ?: return null
        android.util.Log.d("LucidNet", "mymemory answered ${text.length} chars")
        return asGoogle(translated, source)
    }

    /**
     * Google, unless its answer for this address is already known to be no.
     *
     * One caller probes and the rest wait for it; whoever gets the turn pays the
     * wait once, and everything after it either uses Google straight away or
     * goes to the next engine without asking at all.
     */
    private fun google(params: String): String? {
        synchronized(probeLock) {
            if (probing && System.currentTimeMillis() >= googleRestsUntil) {
                var left = PROBE_WAIT_MS
                val until = System.currentTimeMillis() + left
                while (probing && left > 0) {
                    try {
                        probeLock.wait(left)
                    } catch (interrupted: InterruptedException) {
                        Thread.currentThread().interrupt()
                        break
                    }
                    left = until - System.currentTimeMillis()
                }
            }
            if (System.currentTimeMillis() < googleRestsUntil) return null
            if (probing) return null
            probing = true
        }
        try {
            for (host in HOSTS) {
                var answer = attempt(host, params)
                if (answer.status == 429 || answer.status == 503) {
                    Thread.sleep(RETRY_PAUSE_MS)
                    answer = attempt(host, params)
                }
                if (!answer.body.isNullOrBlank()) return answer.body
                // A redirect to Google's own "sorry" page is a refusal of this
                // address, and both hosts answer for the same address: the
                // sibling is not asked, because it would spend the same wait to
                // say the same thing. A network that blocks one name returns
                // nothing at all rather than a redirect, and that one still
                // falls through to the sibling below.
                if (refused(answer)) {
                    googleRestsUntil = System.currentTimeMillis() + REST_MS
                    android.util.Log.d("LucidNet", "google refused this address — resting")
                    return null
                }
            }
            return null
        } finally {
            synchronized(probeLock) {
                probing = false
                probeLock.notifyAll()
            }
        }
    }

    /**
     * Whether Google's answer for this address is already known to be no — the
     * state a page reads so it does not announce a wait on an engine that will
     * not be asked.
     */
    val googleResting: Boolean get() = System.currentTimeMillis() < googleRestsUntil

    /**
     * Learned once at launch, off the screen: whether Google will answer at all,
     * and the values Bing's page hands its own translator. Neither is needed to
     * draw anything — they are the two waits a first pick would otherwise pay,
     * moved to a moment when no one is waiting for them.
     */
    fun warm() {
        runCatching { if (bingSession == null) page()?.let { bingSession = it } }
        if (System.currentTimeMillis() < googleRestsUntil) return
        runCatching { google(params(query = "hello", target = "de", source = "en", reading = false)) }
    }

    /**
     * Whether neither remote engine will be asked just now — Google has refused
     * this address and MyMemory's allowance is gone. What is left is the phone's
     * own model, which is a download before it is a translation, and the corner
     * says so rather than claiming a translation is in progress.
     */
    val bothResting: Boolean
        get() {
            val now = System.currentTimeMillis()
            return now < googleRestsUntil && now < myMemoryRestsUntil
        }

    /** Whether an answer is the endpoint saying no to this address rather than to this text. */
    private fun refused(answer: Answer): Boolean =
        answer.status in 301..399 && answer.location?.contains("/sorry") == true

    private fun attempt(host: String, params: String): Answer =
        runCatching { post(host, params) }.getOrElse {
            android.util.Log.d("LucidNet", "$host threw: $it")
            Answer(0)
        }

    /**
     * One POST. Timeouts are generous because a phone on a slow network is the
     * phone that needs this to work; they are still bounded, so a request that
     * will never answer cannot hold the card spinning.
     */
    private fun post(host: String, params: String): Answer {
        val connection = (URL(host).openConnection() as HttpURLConnection).apply {
            requestMethod = "POST"
            doOutput = true
            // A redirect is not followed: the connection would resend this as a
            // GET, and a GET carries none of the form body. The location is kept
            // instead, so a "sorry" page can be told apart from a moved host.
            instanceFollowRedirects = false
            setRequestProperty("User-Agent", BROWSER)
            setRequestProperty(
                "Content-Type",
                "application/x-www-form-urlencoded; charset=UTF-8",
            )
            connectTimeout = TimeUnit.SECONDS.toMillis(6).toInt()
            readTimeout = TimeUnit.SECONDS.toMillis(10).toInt()
        }

        try {
            connection.outputStream.use { it.write(params.toByteArray(Charsets.UTF_8)) }
            val status = connection.responseCode
            if (status !in 200..299) {
                android.util.Log.d("LucidNet", "$host -> $status")
                return Answer(status, null, connection.getHeaderField("Location"))
            }
            val body = connection.inputStream.bufferedReader().use { it.readText() }
            return Answer(status, body)
        } finally {
            connection.disconnect()
        }
    }

    /* ── Bing, the engine behind Google ──────────────────────────────── */

    /** Bing's translator session: the id and token its own page carries. */
    private class BingSession(val ig: String, val key: String, val token: String, val at: Long)

    @Volatile
    private var bingSession: BingSession? = null

    /** How long a Bing session is trusted before its page is fetched again. */
    private const val BING_SESSION_MS = 30 * 60 * 1000L

    /**
     * [text] in [target], through Bing's web translator.
     *
     * It needs two values from its own page — an IG and a per-page token — so
     * one GET is made and kept for half an hour, and every line after that is a
     * single POST. This is the engine that makes the app work on a network that
     * refuses both of the others: Google redirects this address and MyMemory's
     * anonymous allowance is gone for the day.
     */
    private fun bing(text: String, target: String, source: String): String? = runCatching {
        val kept = bingSession?.takeIf { System.currentTimeMillis() - it.at < BING_SESSION_MS }
        val session = kept ?: page() ?: return@runCatching null
        if (kept == null) bingSession = session
        val body = "fromLang=${encode(bingCode(source))}" +
            "&text=${encode(text)}" +
            "&to=${encode(bingCode(target))}" +
            "&token=${encode(session.token)}" +
            "&key=${encode(session.key)}"
        val url = "https://www.bing.com/ttranslatev3?isVertical=1&&IG=${session.ig}&IID=translator.5026.1"
        val connection = (URL(url).openConnection() as HttpURLConnection).apply {
            requestMethod = "POST"
            doOutput = true
            setRequestProperty("User-Agent", BROWSER)
            setRequestProperty("Referer", "https://www.bing.com/translator")
            setRequestProperty(
                "Content-Type",
                "application/x-www-form-urlencoded; charset=UTF-8",
            )
            connectTimeout = TimeUnit.SECONDS.toMillis(6).toInt()
            readTimeout = TimeUnit.SECONDS.toMillis(10).toInt()
        }
        try {
            connection.outputStream.use { it.write(body.toByteArray(Charsets.UTF_8)) }
            val status = connection.responseCode
            val answer = if (status in 200..299) {
                connection.inputStream.bufferedReader().use { it.readText() }
            } else {
                // A refused session is dropped so the next line starts a new
                // one instead of asking with a token the page no longer knows.
                if (status == 401 || status == 403) bingSession = null
                ""
            }
            if (status !in 200..299) {
                android.util.Log.d("LucidNet", "bing -> $status")
                return@runCatching null
            }
            val row = JSONArray(answer).optJSONObject(0) ?: return@runCatching null
            val words = row.optJSONArray("translations")
                ?.optJSONObject(0)
                ?.optString("text")
                ?.trim()
            words?.takeIf { it.isNotEmpty() }
        } finally {
            connection.disconnect()
        }
    }.getOrNull()

    /** The values Bing's page hands its own translator: one GET, kept for a while. */
    private fun page(): BingSession? = runCatching {
        val connection = (URL("https://www.bing.com/translator").openConnection() as HttpURLConnection).apply {
            requestMethod = "GET"
            setRequestProperty("User-Agent", BROWSER)
            connectTimeout = TimeUnit.SECONDS.toMillis(6).toInt()
            readTimeout = TimeUnit.SECONDS.toMillis(10).toInt()
        }
        try {
            if (connection.responseCode !in 200..299) return@runCatching null
            val html = connection.inputStream.bufferedReader().use { it.readText() }
            val ig = Regex("IG:\"([0-9A-F]+)\"").find(html)?.groupValues?.get(1) ?: return@runCatching null
            val hand = Regex("params_AbusePreventionHelper\\s*=\\s*\\[(\\d+),\"([^\"]+)\"")
                .find(html) ?: return@runCatching null
            val key = hand.groupValues[1]
            val token = hand.groupValues[2]
            BingSession(ig, key, token, System.currentTimeMillis())
        } finally {
            connection.disconnect()
        }
    }.getOrNull()

    /** Bing's code for one of ours: the same ISO tags, with two written out. */
    private fun bingCode(code: String): String = when (code.lowercase()) {
        "", "auto" -> "auto-detect"
        "zh" -> "zh-Hans"
        "zh-tw" -> "zh-Hant"
        "tl" -> "fil"
        "iw" -> "he"
        else -> code
    }

    /* ── the second engine ───────────────────────────────────────────── */

    /** MyMemory's own ceiling for one request, with room for the form encoding. */
    private const val MYMEMORY_CHUNK = 450

    /**
     * [text] translated by MyMemory, or null when it would not answer.
     *
     * It takes a sentence at a time and refuses anything past five hundred
     * characters, so a page's lines travel a few at a time, joined with
     * newlines: one request instead of one per line is the difference between a
     * page that fills in as it is looked at and one that arrives line by line
     * while the person waits. If the answer does not come back lined up, the
     * group is asked for line by line instead — the count is the check.
     *
     * An error reply is not a translation: the service answers 200 with a reason
     * in the body when its daily allowance is gone, and that text must never end
     * up on a page. Nor is an answer in the wrong script — this service keeps a
     * translation memory, and it has been seen to answer a German page in
     * Chinese. A line that comes back in a script the target does not use is
     * dropped, and the English is kept.
     */
    private fun myMemory(text: String, target: String, source: String): String? {
        val pair = "${myMemoryCode(source)}|${myMemoryCode(target)}"
        val lines = text.split('\n')
        if (lines.size == 1) return myMemoryLine(lines[0], pair, target)
        val out = ArrayList<String>()
        for (group in groups(lines)) {
            val answer = myMemoryOnce(group.joinToString("\n"), pair)
                ?.split('\n')?.map { it.trim() }
            if (answer != null && answer.size == group.size && answer.all { fitsTarget(target, it) }) {
                out += answer
                continue
            }
            for (line in group) out += (myMemoryLine(line, pair, target) ?: return null)
        }
        return out.joinToString("\n").ifBlank { null }
    }

    /** [line] in one request, or as many as a long line needs, put back together. */
    private fun myMemoryLine(line: String, pair: String, target: String): String? {
        val out = StringBuilder()
        var first = true
        for (piece in pieces(line)) {
            val answer = myMemoryOnce(piece, pair)?.takeIf { fitsTarget(target, it) } ?: return null
            if (!first) out.append(' ')
            out.append(answer)
            first = false
        }
        return out.toString().ifBlank { null }
    }

    /** [lines] gathered into requests that stay inside MyMemory's ceiling. */
    private fun groups(lines: List<String>): List<List<String>> {
        val out = ArrayList<List<String>>()
        var group = ArrayList<String>()
        var length = 0
        for (line in lines) {
            val extra = line.length + 1
            if (group.isNotEmpty() && length + extra > MYMEMORY_CHUNK) {
                out += group
                group = ArrayList()
                length = 0
            }
            group += line
            length += extra
        }
        if (group.isNotEmpty()) out += group
        return out
    }

    /**
     * Whether [answer] is written in a script [target] can be written in.
     *
     * The check is one-sided on purpose: a German sentence with a product name in
     * Japanese is still German, while a German line answered entirely in Chinese
     * is not an answer at all.
     */
    fun fitsTarget(target: String, answer: String): Boolean {
        if (answer.isBlank()) return false
        val cjk = CJK.containsMatchIn(answer)
        return when (target.substringBefore('-').lowercase()) {
            "ja", "zh", "ko" -> cjk
            "ru", "uk", "bg" -> answer.any { it in '\u0400'..'\u04FF' }
            "ar" -> answer.any { it in '\u0600'..'\u06FF' }
            "he" -> answer.any { it in '\u0590'..'\u05FF' }
            "hi" -> answer.any { it in '\u0900'..'\u097F' }
            "th" -> answer.any { it in '\u0E00'..'\u0E7F' }
            // A Latin, Greek or other target: an all-CJK answer came from
            // somebody else's translation memory.
            else -> !cjk
        }
    }

    private val CJK = Regex("[\\u3040-\\u30ff\\u3400-\\u9fff\\uac00-\\ud7af]")

    /** One request to MyMemory, or null when the reply is not a translation. */
    private fun myMemoryOnce(text: String, pair: String): String? = runCatching {
        val url = "https://api.mymemory.translated.net/get?q=${encode(text)}&langpair=${encode(pair)}"
        val connection = (URL(url).openConnection() as HttpURLConnection).apply {
            requestMethod = "GET"
            setRequestProperty("User-Agent", BROWSER)
            connectTimeout = TimeUnit.SECONDS.toMillis(6).toInt()
            readTimeout = TimeUnit.SECONDS.toMillis(10).toInt()
        }
        try {
            val status = connection.responseCode
            val body = if (status in 200..299) {
                connection.inputStream.bufferedReader().use { it.readText() }
            } else {
                ""
            }
            val root = runCatching { JSONObject(body) }.getOrNull()
            if (status !in 200..299 || root == null) {
                android.util.Log.d("LucidNet", "mymemory -> $status ${body.take(80)}")
                // 429 is the allowance for this address: the same reply every
                // line would get, so the phone's own model is used instead of
                // asking again and again.
                if (status == 429) myMemoryRestsUntil = System.currentTimeMillis() + QUOTA_REST_MS
                return@runCatching null
            }
            if (root.optInt("responseStatus", 0) != 200) {
                android.util.Log.d(
                    "LucidNet",
                    "mymemory status ${root.optInt("responseStatus", 0)}: " +
                        root.optString("responseDetails").take(80),
                )
                // The anonymous daily allowance is counted per address, so the
                // reply is the same for every line until it refills.
                if (status == 429 || root.optString("responseDetails").contains("USED ALL")) {
                    myMemoryRestsUntil = System.currentTimeMillis() + QUOTA_REST_MS
                }
                return@runCatching null
            }
            val words = root.optJSONObject("responseData")?.optString("translatedText")
                ?.let(::unescape)?.trim()
            words?.takeIf { it.isNotEmpty() }
        } finally {
            connection.disconnect()
        }
    }.getOrNull()

    /** [line] cut into pieces MyMemory will take, without breaking a word. */
    private fun pieces(line: String): List<String> {
        if (line.length <= MYMEMORY_CHUNK) return listOf(line)
        val out = ArrayList<String>()
        var rest = line
        while (rest.length > MYMEMORY_CHUNK) {
            val cut = rest.lastIndexOf(' ', MYMEMORY_CHUNK).takeIf { it > MYMEMORY_CHUNK / 2 }
                ?: MYMEMORY_CHUNK
            out += rest.substring(0, cut).trim()
            rest = rest.substring(cut).trimStart()
        }
        if (rest.isNotEmpty()) out += rest
        return out
    }

    /**
     * The language codes MyMemory knows. It speaks the same ISO codes as the
     * app, with the two Chinese forms written out and Google's Hebrew code
     * spelled its own way.
     */
    private fun myMemoryCode(code: String): String = when (code.lowercase()) {
        "", "auto" -> "Autodetect"
        "zh" -> "zh-CN"
        "pt" -> "pt-BR"
        else -> code
    }

    /** MyMemory hands some answers back HTML-escaped; a page must not show that. */
    private fun unescape(words: String): String = words
        .replace("&quot;", "\"")
        .replace("&#39;", "'")
        .replace("&apos;", "'")
        .replace("&lt;", "<")
        .replace("&gt;", ">")
        .replace("&amp;", "&")

    /** [translated] written the way Google writes it, so every parser can read either engine. */
    private fun asGoogle(translated: String, source: String): String {
        val segment = JSONArray().put(translated)
        val segments = JSONArray().put(segment)
        return JSONArray().put(segments).put(JSONObject.NULL).put(source).toString()
    }

    /** The breath taken before a throttled request is asked for again. */
    private const val RETRY_PAUSE_MS = 350L

    /**
     * The form body of one request. Newlines travel as %0A, because the engine
     * keeps them: that is what makes a block of lines come back as lines.
     */
    fun params(
        query: String,
        target: String,
        source: String,
        reading: Boolean,
    ): String = buildString {
        // dict-chrome-ex is the client the sibling host answers for, and the
        // newer endpoint accepts it too — so one body works on both hosts.
        append("client=dict-chrome-ex")
        append("&sl=").append(encode(source))
        append("&dt=t")
        if (reading) append("&dt=rm")
        append("&tl=").append(encode(target))
        append("&q=").append(encode(query))
    }

    /** Form encoding: spaces as %20, never as a plus sign. */
    private fun encode(value: String): String =
        URLEncoder.encode(value, "UTF-8").replace("+", "%20")
}
