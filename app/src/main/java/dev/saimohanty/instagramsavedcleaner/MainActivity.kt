package dev.saimohanty.instagramsavedcleaner

import android.annotation.SuppressLint
import android.app.DownloadManager
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.os.Bundle
import android.os.Environment
import android.util.LruCache
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.webkit.CookieManager
import android.webkit.JavascriptInterface
import android.webkit.WebResourceRequest
import android.webkit.WebSettings
import android.webkit.WebStorage
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.*
import android.app.Activity
import org.json.JSONArray
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.Executors

/**
 * Instagram Saved Cleaner for Android. Trust model: the WebView is the only
 * place Instagram credentials exist; native code never reads passwords,
 * cookies or tokens. The JS bridge accepts only a fixed set of UI event
 * types with primitive fields, and navigation is locked to instagram.com.
 */
class MainActivity : Activity() {
    private val ink = Color.parseColor("#111827")
    private val surface = Color.parseColor("#1F2937")
    private val accent = Color.parseColor("#DC2743")
    private val muted = Color.parseColor("#9CA3AF")
    private lateinit var web: WebView
    private lateinit var panels: List<View>
    private lateinit var tabButtons: List<Button>
    private lateinit var sessionText: TextView
    private lateinit var statusText: TextView
    private lateinit var progressText: TextView
    private lateinit var progressBar: ProgressBar
    private lateinit var logText: TextView
    private lateinit var logScroll: ScrollView
    private lateinit var collectionSpinner: Spinner
    private lateinit var speedSpinner: Spinner
    private lateinit var startBtn: Button
    private lateinit var pauseBtn: Button
    private lateinit var cancelBtn: Button
    private lateinit var visualGrid: GridView
    private lateinit var visualTitle: TextView
    private lateinit var collectionsList: LinearLayout
    private lateinit var ratingCard: LinearLayout
    private lateinit var ratingTitle: TextView
    private var collections = JSONArray()
    private var selectedCollectionId = "ALL_MEDIA_AUTO_COLLECTION"
    private var visualItems = JSONArray()
    private val selectedIds = linkedSetOf<String>()
    private var running = false
    private var paused = false
    private var lastDone = 0
    private var engineReady = false
    private val prefs by lazy { getSharedPreferences("isc", Context.MODE_PRIVATE) }
    private val thumbCache = LruCache<String, Bitmap>(8 * 1024 * 1024)
    private val io = Executors.newFixedThreadPool(3)

    private fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()
    private fun text(s: String, size: Float = 15f, color: Int = Color.WHITE, bold: Boolean = false) =
        TextView(this).apply {
            text = s; textSize = size; setTextColor(color)
            if (bold) setTypeface(typeface, Typeface.BOLD)
        }
    private fun btn(label: String, filled: Boolean = false) = Button(this).apply {
        text = label; isAllCaps = false
        background = GradientDrawable().apply { cornerRadius = dp(12).toFloat(); setColor(if (filled) accent else surface) }
        setTextColor(Color.WHITE)
        minHeight = dp(48)
    }
    private fun card(child: View): LinearLayout = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        background = GradientDrawable().apply { cornerRadius = dp(16).toFloat(); setColor(surface) }
        setPadding(dp(16), dp(16), dp(16), dp(16)); addView(child)
        layoutParams = LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = dp(12) }
    }
    private fun col(vararg views: View) = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL; views.forEach { addView(it) }
    }
    private fun row(vararg views: View) = LinearLayout(this).apply {
        orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
        views.forEach { addView(it) }
    }
    private fun spacer(h: Int) = View(this).apply { layoutParams = LinearLayout.LayoutParams(1, dp(h)) }

    @SuppressLint("SetJavaScriptEnabled")
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL; setBackgroundColor(ink)
            setPadding(dp(16), dp(16), dp(16), dp(8))
        }
        root.addView(text(getString(R.string.app_name), 22f, Color.WHITE, true))
        sessionText = text("Instagram: not checked yet", 13f, muted)
        root.addView(sessionText); root.addView(spacer(12))

        val tabRow = row()
        val labels = listOf("Instagram", getString(R.string.automation_mode), getString(R.string.visual_explorer))
        tabButtons = labels.mapIndexed { i, l ->
            btn(l).apply {
                layoutParams = LinearLayout.LayoutParams(0, dp(48), 1f).apply {
                    if (i > 0) leftMargin = dp(8)
                }
                setOnClickListener { showPanel(i) }
            }
        }
        tabButtons.forEach { tabRow.addView(it) }
        root.addView(tabRow); root.addView(spacer(12))

        // --- Instagram panel (WebView login/session only) ---
        web = WebView(this)
        configureWebView()
        val igPanel = col(
            card(col(
                text("Log in to Instagram here. Your password goes only to Instagram, never to this app.", 14f, muted),
                spacer(8),
                row(
                    btn("Reload").apply { setOnClickListener { web.reload() } },
                    btn("Clear session / log out").apply {
                        layoutParams = LinearLayout.LayoutParams(-2, dp(48)).apply { leftMargin = dp(8) }
                        setOnClickListener { clearSession() }
                    }
                )
            )),
            web.apply { layoutParams = LinearLayout.LayoutParams(-1, 0, 1f) }
        ).apply { layoutParams = LinearLayout.LayoutParams(-1, 0, 1f) }

        // --- Automation panel ---
        collectionSpinner = Spinner(this)
        speedSpinner = Spinner(this).apply {
            adapter = ArrayAdapter(this@MainActivity, android.R.layout.simple_spinner_dropdown_item,
                listOf(getString(R.string.safe_mode), "Normal (0.7s delay)", "Turbo (0.35s delay)"))
        }
        startBtn = btn(getString(R.string.start_unsaving), true).apply { setOnClickListener { startAutomation() } }
        pauseBtn = btn(getString(R.string.pause)).apply { isEnabled = false; setOnClickListener { togglePause() } }
        cancelBtn = btn(getString(R.string.cancel)).apply { isEnabled = false; setOnClickListener { js("ISC.cancel()") } }
        statusText = text("Load collections to begin.", 14f, muted)
        progressText = text("", 20f, Color.WHITE, true)
        progressBar = ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal).apply { isIndeterminate = false; max = 100; progress = 0 }
        logText = text("", 12f, muted).apply { setTextIsSelectable(true) }
        logScroll = ScrollView(this).apply {
            addView(logText); layoutParams = LinearLayout.LayoutParams(-1, dp(180))
        }
        ratingTitle = text("", 16f, Color.WHITE, true)
        ratingCard = card(col(
            ratingTitle, spacer(6), text(getString(R.string.rating_body), 14f, muted), spacer(10),
            row(
                btn(getString(R.string.rating_rate), true).apply { setOnClickListener { rateClicked() } },
                btn(getString(R.string.rating_feedback)).apply {
                    layoutParams = LinearLayout.LayoutParams(-2, dp(48)).apply { leftMargin = dp(8) }
                    setOnClickListener { openFeedback() }
                },
                btn(getString(R.string.rating_dismiss)).apply {
                    layoutParams = LinearLayout.LayoutParams(-2, dp(48)).apply { leftMargin = dp(8) }
                    setOnClickListener { dismissRating() }
                }
            )
        )).apply { visibility = View.GONE }

        val autoPanel = ScrollView(this).apply {
            addView(col(
                card(col(
                    text(getString(R.string.choose_collection), 15f, Color.WHITE, true), spacer(8),
                    collectionSpinner, spacer(8),
                    btn("Load / refresh collections").apply { setOnClickListener { loadCollections() } },
                    spacer(12), text("Unsave Speed Mode", 15f, Color.WHITE, true), spacer(8), speedSpinner
                )),
                card(col(
                    statusText, spacer(8), progressText, spacer(8), progressBar, spacer(12),
                    row(startBtn, pauseBtn.apply {
                        layoutParams = LinearLayout.LayoutParams(-2, dp(48)).apply { leftMargin = dp(8) }
                    }, cancelBtn.apply {
                        layoutParams = LinearLayout.LayoutParams(-2, dp(48)).apply { leftMargin = dp(8) }
                    })
                )),
                ratingCard,
                card(col(text("Live Process Logs", 15f, Color.WHITE, true), spacer(8), logScroll)),
                card(col(
                    text(getString(R.string.how_it_works), 15f, Color.WHITE, true), spacer(6),
                    text("Safe Mode paces every unsave and pauses if Instagram rate-limits. Progress is saved on this device. Nothing leaves your phone except requests to Instagram itself.", 14f, muted),
                    spacer(10),
                    row(
                        btn(getString(R.string.rating_feedback)).apply { setOnClickListener { openFeedback() } },
                        btn("Source code (GPL-3.0)").apply {
                            layoutParams = LinearLayout.LayoutParams(-2, dp(48)).apply { leftMargin = dp(8) }
                            setOnClickListener { openUrl("https://github.com/saimohantyy/instagram-saved-cleaner-android") }
                        }
                    )
                ))
            ))
            layoutParams = LinearLayout.LayoutParams(-1, 0, 1f)
        }

        // --- Visual panel ---
        visualTitle = text(getString(R.string.all_collections), 17f, Color.WHITE, true)
        collectionsList = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        visualGrid = GridView(this).apply {
            numColumns = 3; verticalSpacing = dp(6); horizontalSpacing = dp(6)
            layoutParams = LinearLayout.LayoutParams(-1, 0, 1f)
        }
        val visualPanel = col(
            visualTitle, spacer(8),
            ScrollView(this).apply {
                addView(collectionsList)
                layoutParams = LinearLayout.LayoutParams(-1, dp(220))
            },
            spacer(8),
            row(
                btn(getString(R.string.select_all)).apply { setOnClickListener { selectAllVisual() } },
                btn("Download selected").apply {
                    layoutParams = LinearLayout.LayoutParams(-2, dp(48)).apply { leftMargin = dp(8) }
                    setOnClickListener { downloadSelected() }
                },
                btn(getString(R.string.unsave_selected), true).apply {
                    layoutParams = LinearLayout.LayoutParams(-2, dp(48)).apply { leftMargin = dp(8) }
                    setOnClickListener { unsaveSelected() }
                }
            ),
            spacer(8),
            row(
                btn(getString(R.string.back_to_grid)).apply { setOnClickListener { loadVisual(selectedCollectionId) } },
                btn(getString(R.string.all_collections)).apply {
                    layoutParams = LinearLayout.LayoutParams(-2, dp(48)).apply { leftMargin = dp(8) }
                    setOnClickListener { loadCollections() }
                }
            ),
            spacer(8), visualGrid
        ).apply { layoutParams = LinearLayout.LayoutParams(-1, 0, 1f) }

        panels = listOf(igPanel, autoPanel, visualPanel)
        panels.forEach { root.addView(it) }
        setContentView(root)
        showPanel(0)
        restoreProgress()
        web.loadUrl("https://www.instagram.com/accounts/login/")
    }

    private fun showPanel(i: Int) {
        panels.forEachIndexed { idx, p -> p.visibility = if (idx == i) View.VISIBLE else View.GONE }
        tabButtons.forEachIndexed { idx, b ->
            b.background = GradientDrawable().apply { cornerRadius = dp(12).toFloat(); setColor(if (idx == i) accent else surface) }
        }
        if (i == 0) web.onResume() else web.onPause()
    }

    @SuppressLint("SetJavaScriptEnabled")
    private fun configureWebView() {
        val s = web.settings
        s.javaScriptEnabled = true
        s.domStorageEnabled = true
        s.allowFileAccess = false
        s.allowContentAccess = false
        @Suppress("DEPRECATION") s.allowFileAccessFromFileURLs = false
        @Suppress("DEPRECATION") s.allowUniversalAccessFromFileURLs = false
        s.mixedContentMode = WebSettings.MIXED_CONTENT_NEVER_ALLOW
        s.safeBrowsingEnabled = true
        s.setSupportMultipleWindows(false)
        s.javaScriptCanOpenWindowsAutomatically = false
        s.userAgentString = "Mozilla/5.0 (Linux; Android 14; Pixel 8) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/126.0 Mobile Safari/537.36"
        CookieManager.getInstance().setAcceptCookie(true)
        CookieManager.getInstance().setAcceptThirdPartyCookies(web, false)
        web.addJavascriptInterface(Bridge(), "ISCBridge")
        web.webViewClient = object : WebViewClient() {
            override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean {
                val url = request.url
                // Navigation locked to instagram.com; everything else is blocked,
                // never handed to external apps.
                return !(url.scheme == "https" && Pacing.isInstagramHost(url.host))
            }
            override fun onPageFinished(view: WebView, url: String) {
                if (Pacing.isInstagramHost(Uri.parse(url).host)) injectEngine()
            }
        }
    }

    private fun injectEngine() {
        val engine = assets.open("engine.js").bufferedReader().readText()
        web.evaluateJavascript(engine) { js("ISC.status()") }
    }
    private fun js(code: String) { web.evaluateJavascript(code, null) }
    private fun speedMs() = when (speedSpinner.selectedItemPosition) {
        1 -> Pacing.NORMAL_MS; 2 -> Pacing.TURBO_MS; else -> Pacing.SAFE_MS
    }

    private fun loadCollections() {
        statusText.text = getString(R.string.loading_collections)
        log("Loading collections...")
        js("ISC.collections()")
    }
    private fun startAutomation() {
        if (running) return
        val pos = collectionSpinner.selectedItemPosition
        if (pos >= 0 && pos < collections.length())
            selectedCollectionId = collections.getJSONObject(pos).optString("id", selectedCollectionId)
        prefs.edit().putString("collectionId", selectedCollectionId).putInt("lastDone", 0).apply()
        js("ISC.automation(${JSONObject.quote(selectedCollectionId)}, ${speedMs()})")
    }
    private fun togglePause() {
        if (paused) js("ISC.resume()") else js("ISC.pause()")
    }
    private fun loadVisual(collectionId: String) {
        selectedCollectionId = collectionId
        selectedIds.clear()
        visualTitle.text = "Loading..."
        js("ISC.media(${JSONObject.quote(collectionId)}, '')")
    }
    private fun selectAllVisual() {
        for (i in 0 until visualItems.length()) selectedIds.add(visualItems.getJSONObject(i).optString("id"))
        (visualGrid.adapter as? VisualAdapter)?.notifyDataSetChanged()
        log("Selected ${selectedIds.size} posts.")
    }
    private fun unsaveSelected() {
        if (selectedIds.isEmpty()) { log("Select at least one post first.", "warn"); return }
        showPanel(1)
        js("ISC.unsaveSelected(${JSONObject.quote(JSONArray(selectedIds).toString())}, ${speedMs()})")
    }
    private fun downloadSelected() {
        if (selectedIds.isEmpty()) { log("Select at least one post first.", "warn"); return }
        val dm = getSystemService(DownloadManager::class.java)
        var n = 0
        for (i in 0 until visualItems.length()) {
            val item = visualItems.getJSONObject(i)
            if (!selectedIds.contains(item.optString("id"))) continue
            val url = item.optString("download")
            if (!url.startsWith("https://")) continue
            val ext = if (item.optBoolean("isVideo")) "mp4" else "jpg"
            val req = DownloadManager.Request(Uri.parse(url))
                .setTitle("Instagram saved post")
                .setNotificationVisibility(DownloadManager.Request.VISIBILITY_VISIBLE_NOTIFY_COMPLETED)
                .setDestinationInExternalPublicDir(Environment.DIRECTORY_PICTURES,
                    "InstagramSavedCleaner/${item.optString("id").take(24)}.$ext")
            dm.enqueue(req); n++
        }
        log("Downloading $n selected item(s) to Pictures/InstagramSavedCleaner.")
    }
    private fun clearSession() {
        CookieManager.getInstance().removeAllCookies {
            CookieManager.getInstance().flush()
            web.clearCache(true); web.clearHistory(); web.clearFormData()
            WebStorage.getInstance().deleteAllData()
            engineReady = false
            sessionText.text = "Instagram: signed out, session cleared"
            web.loadUrl("https://www.instagram.com/accounts/login/")
            log("Session cleared. Cookies, cache and web storage wiped.")
        }
    }
    private fun openUrl(url: String) {
        startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)))
    }
    private fun openFeedback() {
        val url = "https://docs.google.com/forms/d/e/1FAIpQLScZg2iwmLnw5jUMkaL-wD1Y0IthiAeOrCvGB-ju5dWQ9-EMwg/viewform" +
            "?usp=pp_url&entry.1223504217=${Uri.encode("android-0.1.0")}&entry.697050391=$lastDone"
        openUrl(url)
    }
    private fun rateClicked() {
        prefs.edit().putLong("rateClickedAt", System.currentTimeMillis()).apply()
        ratingCard.visibility = View.GONE
        openUrl("https://chromewebstore.google.com/detail/pmacbanamgdmjflgkikibkeehljlaimb/reviews")
    }
    private fun dismissRating() {
        prefs.edit().putLong("dismissedAt", System.currentTimeMillis()).apply()
        ratingCard.visibility = View.GONE
    }
    private fun maybeShowRating(lastRun: Int) {
        val runs = prefs.getInt("completedRuns", 0)
        val lifetime = prefs.getInt("lifetimeUnsaved", 0)
        val shows = prefs.getInt("ratingShows", 0)
        if (RatingPrompt.shouldShow(runs, lifetime, lastRun, shows,
                prefs.getLong("dismissedAt", 0), prefs.getLong("rateClickedAt", 0),
                System.currentTimeMillis())) {
            prefs.edit().putInt("ratingShows", shows + 1).apply()
            ratingTitle.text = getString(R.string.rating_title, lastRun)
            ratingCard.visibility = View.VISIBLE
        }
    }
    private fun restoreProgress() {
        val done = prefs.getInt("lastDone", 0)
        selectedCollectionId = prefs.getString("collectionId", selectedCollectionId) ?: selectedCollectionId
        if (done > 0) {
            progressText.text = "Last run: $done unsaved"
            statusText.text = "Progress restored. Load collections, pick the same collection and Start to continue where you left off."
        }
    }
    private fun log(msg: String, level: String = "info") {
        // Logs contain counts/status only, never cookies, tokens or captions.
        val prefix = when (level) { "error" -> "✕ "; "warn" -> "! "; "success" -> "✓ "; else -> "• " }
        logText.append(prefix + msg + "\n")
        logScroll.post { logScroll.fullScroll(View.FOCUS_DOWN) }
    }
    private fun setRunningUi(on: Boolean) {
        running = on
        startBtn.isEnabled = !on; pauseBtn.isEnabled = on; cancelBtn.isEnabled = on
        if (!on) { paused = false; pauseBtn.text = getString(R.string.pause) }
    }

    inner class Bridge {
        // Minimal surface: one method, fixed event types, primitive fields only.
        // Page scripts could spoof UI events; they cannot trigger native actions
        // beyond updating labels, which is why no command channel exists here.
        @JavascriptInterface
        fun post(json: String) {
            val msg = try { JSONObject(json) } catch (e: Exception) { return }
            runOnUiThread { handleEvent(msg) }
        }
    }

    private fun handleEvent(msg: JSONObject) {
        when (msg.optString("type")) {
            "ready", "session" -> {
                engineReady = true
                val user = msg.optString("username")
                sessionText.text = if (user.isNotEmpty()) "Instagram: signed in as @$user"
                    else "Instagram: log in in the Instagram tab, then Load collections"
            }
            "collections" -> {
                collections = msg.optJSONArray("collections") ?: JSONArray()
                val names = (0 until collections.length()).map {
                    val c = collections.getJSONObject(it)
                    "${c.optString("name")} (${c.optString("count")})"
                }
                collectionSpinner.adapter = ArrayAdapter(this, android.R.layout.simple_spinner_dropdown_item, names)
                statusText.text = "Collections loaded. Pick one and Start Unsaving."
                log("Loaded ${collections.length()} collection(s).", "success")
                renderCollectionsList()
                val user = msg.optString("username")
                if (user.isNotEmpty()) sessionText.text = "Instagram: signed in as @$user"
            }
            "media" -> {
                visualItems = msg.optJSONArray("items") ?: JSONArray()
                visualTitle.text = "${visualItems.length()} posts - tap to select (${selectedIds.size} selected)"
                visualGrid.adapter = VisualAdapter()
                if (visualItems.length() == 0) log("No posts in this collection.", "warn")
            }
            "started" -> { setRunningUi(true); statusText.text = "Unsaving... keep the app open."; log("Run started.") }
            "progress" -> {
                lastDone = msg.optInt("done")
                val total = msg.optInt("total")
                progressText.text = if (total > 0) "Unsaved $lastDone of $total" else "Unsaved $lastDone"
                if (total > 0) progressBar.progress = (lastDone * 100 / total)
                prefs.edit().putInt("lastDone", lastDone).apply()
            }
            "status" -> statusText.text = msg.optString("text")
            "log" -> log(msg.optString("text"), msg.optString("level", "info"))
            "paused" -> { paused = true; pauseBtn.text = getString(R.string.resume); statusText.text = "Paused." }
            "resumed" -> { paused = false; pauseBtn.text = getString(R.string.pause); statusText.text = "Unsaving..." }
            "finished" -> {
                setRunningUi(false); lastDone = msg.optInt("done")
                progressText.text = "Unsaved $lastDone posts."
                statusText.text = "Clean up complete!"
                log("Finished. Unsaved $lastDone posts.", "success")
                val runs = prefs.getInt("completedRuns", 0) + 1
                val lifetime = prefs.getInt("lifetimeUnsaved", 0) + lastDone
                prefs.edit().putInt("completedRuns", runs).putInt("lifetimeUnsaved", lifetime)
                    .putInt("lastDone", lastDone).apply()
                selectedIds.clear()
                maybeShowRating(lastDone)
            }
            "cancelled" -> {
                setRunningUi(false); lastDone = msg.optInt("done")
                statusText.text = "Cancelled. Unsaved $lastDone so far, progress saved."
                log("Cancelled after $lastDone unsaves.", "warn")
                prefs.edit().putInt("lastDone", lastDone).apply()
            }
            "blocked" -> {
                setRunningUi(false); lastDone = msg.optInt("done")
                statusText.text = "Paused after repeated failures. Wait a bit, then Start again to resume."
                log("Blocked after repeated failures at $lastDone. Resume by starting again.", "error")
                prefs.edit().putInt("lastDone", lastDone).apply()
            }
            "error" -> {
                setRunningUi(false)
                val err = msg.optString("text")
                statusText.text = err
                log(err, "error")
                // Collection load error + Retry, same as extension.
                AlertDialogRetry(err)
            }
        }
    }
    private fun AlertDialogRetry(err: String) {
        android.app.AlertDialog.Builder(this)
            .setTitle("Something went wrong")
            .setMessage(err)
            .setPositiveButton("Retry") { _, _ -> loadCollections() }
            .setNegativeButton("Close", null)
            .show()
    }
    private fun renderCollectionsList() {
        collectionsList.removeAllViews()
        for (i in 0 until collections.length()) {
            val c = collections.getJSONObject(i)
            val cover = c.optJSONArray("covers")?.optString(0) ?: ""
            val img = ImageView(this).apply {
                layoutParams = LinearLayout.LayoutParams(dp(56), dp(56))
                scaleType = ImageView.ScaleType.CENTER_CROP
                setBackgroundColor(surface)
            }
            if (cover.isNotEmpty()) loadThumb(cover, img)
            val rowView = row(img, col(
                text(c.optString("name"), 16f, Color.WHITE, true),
                text("${c.optString("count")} posts", 13f, muted)
            ).apply { setPadding(dp(12), 0, 0, 0) })
            val itemCard = card(rowView)
            itemCard.setOnClickListener { loadVisual(c.optString("id")) }
            collectionsList.addView(itemCard)
        }
        if (collections.length() == 0)
            collectionsList.addView(text("No collections yet. Load collections from Automation tab.", 14f, muted))
    }
    private fun loadThumb(url: String, target: ImageView) {
        thumbCache.get(url)?.let { target.setImageBitmap(it); return }
        target.tag = url
        io.execute {
            try {
                val conn = URL(url).openConnection() as HttpURLConnection
                conn.connectTimeout = 8000; conn.readTimeout = 8000
                val bytes = conn.inputStream.readBytes()
                val opts = BitmapFactory.Options().apply { inSampleSize = 4 }
                val bmp = BitmapFactory.decodeByteArray(bytes, 0, bytes.size, opts) ?: return@execute
                thumbCache.put(url, bmp)
                runOnUiThread { if (target.tag == url) target.setImageBitmap(bmp) }
            } catch (e: Exception) { /* placeholder stays */ }
        }
    }

    inner class VisualAdapter : BaseAdapter() {
        override fun getCount() = visualItems.length()
        override fun getItem(pos: Int) = visualItems.optJSONObject(pos)
        override fun getItemId(pos: Int) = pos.toLong()
        override fun getView(pos: Int, convertView: View?, parent: ViewGroup): View {
            val item = visualItems.getJSONObject(pos)
            val id = item.optString("id")
            val frame = (convertView as? FrameLayout) ?: FrameLayout(this@MainActivity).apply {
                layoutParams = AbsListView.LayoutParams(-1, dp(120))
                addView(ImageView(this@MainActivity).apply {
                    layoutParams = FrameLayout.LayoutParams(-1, -1)
                    scaleType = ImageView.ScaleType.CENTER_CROP; setBackgroundColor(surface)
                })
                addView(TextView(this@MainActivity).apply {
                    layoutParams = FrameLayout.LayoutParams(-2, -2, Gravity.TOP or Gravity.END)
                    setPadding(dp(6), dp(2), dp(6), dp(2)); textSize = 16f
                })
            }
            val img = frame.getChildAt(0) as ImageView
            val check = frame.getChildAt(1) as TextView
            val thumb = item.optString("thumb")
            if (thumb.isNotEmpty()) loadThumb(thumb, img) else img.setImageBitmap(null)
            val selected = selectedIds.contains(id)
            check.text = if (selected) "✓" else ""
            check.setTextColor(Color.WHITE)
            check.background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(if (selected) accent else Color.TRANSPARENT)
            }
            frame.alpha = if (selected) 0.75f else 1f
            frame.setOnClickListener {
                if (selectedIds.contains(id)) selectedIds.remove(id) else selectedIds.add(id)
                visualTitle.text = "${visualItems.length()} posts - tap to select (${selectedIds.size} selected)"
                notifyDataSetChanged()
            }
            return frame
        }
    }

    override fun onPause() { super.onPause(); if (::web.isInitialized) web.onPause() }
    override fun onResume() { super.onResume(); if (::web.isInitialized && panels[0].visibility == View.VISIBLE) web.onResume() }
    override fun onDestroy() {
        if (::web.isInitialized) {
            web.removeJavascriptInterface("ISCBridge")
            web.stopLoading(); web.destroy()
        }
        io.shutdownNow()
        super.onDestroy()
    }
    @Deprecated("Deprecated in Java")
    override fun onBackPressed() {
        if (panels[0].visibility == View.VISIBLE && web.canGoBack()) web.goBack()
        else @Suppress("DEPRECATION") super.onBackPressed()
    }
}
