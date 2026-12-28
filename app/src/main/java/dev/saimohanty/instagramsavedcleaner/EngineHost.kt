package dev.saimohanty.instagramsavedcleaner

import android.webkit.JavascriptInterface
import android.webkit.WebView
import org.json.JSONObject

/**
 * Application-scoped single WebView/engine. Survives Activity backgrounding
 * and recreation so a run continues seamlessly; the Activity only attaches
 * the view when visible and detaches it when destroyed. Never destroyed
 * while a run is active.
 */
object EngineHost {
    var web: WebView? = null
    var activityListener: ((JSONObject) -> Unit)? = null

    fun js(code: String) { web?.evaluateJavascript(code, null) }

    /** Keep JS timers/network alive during a run. WebView.onPause() pauses
     *  timers and throttles the page; calling it when switching away from
     *  the Instagram tab was starving fetch() mid-run (timeouts at 35/120
     *  on Sai's 0.1.0 test). Never pause the WebView while a run is active. */
    fun keepAlive() { web?.onResume(); web?.resumeTimers() }

    class Bridge {
        @JavascriptInterface
        fun post(json: String) {
            val msg = try { JSONObject(json) } catch (e: Exception) { return }
            web?.post {
                if (msg.optString("type") in setOf("started", "resumed", "blocked")) keepAlive()
                RunState.onEvent(msg)
                activityListener?.invoke(msg)
            }
        }
    }
}
