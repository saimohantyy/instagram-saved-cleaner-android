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

    class Bridge {
        @JavascriptInterface
        fun post(json: String) {
            val msg = try { JSONObject(json) } catch (e: Exception) { return }
            web?.post {
                RunState.onEvent(msg)
                activityListener?.invoke(msg)
            }
        }
    }
}
