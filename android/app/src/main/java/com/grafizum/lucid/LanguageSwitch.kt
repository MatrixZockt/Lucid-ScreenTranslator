package com.grafizum.lucid

import android.app.Activity

/**
 * The moment between picking a language and the app speaking it.
 *
 * It used to be a gate: the pick was held at a card that asked the engine
 * whether the language could be made, and a phone whose address Google refused
 * — an ordinary carrier Wi-Fi — was told the language was not available while
 * the phone plainly had internet. Then the card was made to answer only when the
 * phone reported no connection at all, and a phone whose connectivity reading is
 * wrong still lost the pick.
 *
 * A pick needs nothing checked to be remembered. The choice is stored, the app
 * redraws in it, and every page fills itself in as it opens, from the first
 * engine that answers. A phone with no connection at all reads in English with
 * the corner saying so, and the page asks again as soon as one is back
 * ([AppLanguage.retryIfOnline]) — instead of a card that refuses the choice and
 * leaves the language unset.
 */
object LanguageSwitch {

    /**
     * Put [code] in force. [applied] runs on the page that asked, right after
     * the choice is remembered, so it can say its own words in the new language
     * before the rebuild takes it.
     */
    fun start(activity: Activity, code: String, applied: () -> Unit) {
        AppLanguage.choose(activity, code)
        applied()
        // The page in front asks for its own lines as it is redrawn; the rest of
        // the app is fetched behind it, so the next page is already in the
        // language when it opens instead of starting the wait again.
        AppLanguage.fillAhead(activity, code)
    }
}
