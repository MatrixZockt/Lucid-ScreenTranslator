package com.grafizum.lucid

import android.app.Application
import android.widget.Toast

/**
 * Where the app language is put in force, before any screen is drawn: a stored
 * choice has to be active for the very first activity, or the app opens in the
 * phone's language and corrects itself a frame later.
 */
class LucidApp : Application() {
    override fun onCreate() {
        super.onCreate()
        // Packs this version retired — an older word list, a download the phone
        // cut short — go first, so what is read below is only what is real.
        UiText.sweep(this)
        // The choice is put in force — or steps aside with a note, when the
        // language is not all here and there is no connection to finish it.
        AppLanguage.restore(this)
        // Said here rather than on a screen: the first screen is still being
        // made, and the app that opens may not be the page expected.
        AppLanguage.takeFallbackNote(this)?.let {
            Toast.makeText(this, it, Toast.LENGTH_LONG).show()
        }
        // Which engine will answer — and Bing's own session values — learned
        // while the first page is still being drawn. Both are waits a first
        // pick would otherwise pay in front of the person who made it.
        Thread { TranslateNet.warm() }.apply { isDaemon = true }.start()
        // The language the app is in, made whole before anyone has to ask for
        // it: a phone set to Spanish opens in Spanish, and the rest of the
        // words are kept for offline use while the first page is still being
        // read. Nothing to press, nothing to pick, nothing to wait for.
        AppLanguage.completeAtLaunch(this)
    }
}
