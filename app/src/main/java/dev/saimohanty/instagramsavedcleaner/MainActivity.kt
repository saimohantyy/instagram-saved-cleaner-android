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
import android.view.WindowInsets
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
    private var blockedState = false
    private var lastDone = 0
    private var engineReady = false
    private var loggedIn = false
    private var postLoginReloaded = false
    private var username = ""
    private var collectionsLoaded = false
    private var collectionsLoading = false
    private var collectionsAutoAttempts = 0
    private var lastLoggedDone = 0
    private var currentPanel = 0
    private var lastLogLine = ""
    private lateinit var headerBox: LinearLayout
    private lateinit var tabRowView: LinearLayout
    private lateinit var loginCard: LinearLayout
    private lateinit var sessionBar: LinearLayout
    private lateinit var continueBtn: Button
    private lateinit var selectToggleBtn: Button
    private lateinit var downloadBtn: Button
    private lateinit var unsaveSelBtn: Button
    private lateinit var loadBtn: Button
    private var chromeHidden = false
    private val prefs by lazy { getSharedPreferences("isc", Context.MODE_PRIVATE) }
    private val thumbCache = object : LruCache<String, Bitmap>(8 * 1024 * 1024) {
        override fun sizeOf(key: String, value: Bitmap): Int = value.byteCount
    }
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
        minHeight = dp(44); textSize = 14f; maxLines = 1
        setPadding(dp(10), 0, dp(10), 0)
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
            setPadding(dp(16), dp(12), dp(16), dp(8))
        }
        // Edge-to-edge done right: pad for status/navigation bars so the
        // title never sits under the clock/icons (Sai device test 0.1.0).
        root.setOnApplyWindowInsetsListener { v, insets ->
            @Suppress("DEPRECATION")
            v.setPadding(dp(16), insets.systemWindowInsetTop + dp(10), dp(16),
                insets.systemWindowInsetBottom + dp(6))
            insets
        }
        headerBox = col(
            text(getString(R.string.app_name), 20f, Color.WHITE, true),
            text("Checking Instagram session...", 13f, muted).also { sessionText = it }
        )
        root.addView(headerBox); root.addView(spacer(10))

        val tabRow = row()
        val labels = listOf("Instagram", "Automation", "Visual")
        tabButtons = labels.mapIndexed { i, l ->
            btn(l).apply {
                layoutParams = LinearLayout.LayoutParams(0, dp(44), 1f).apply {
                    if (i > 0) leftMargin = dp(8)
                }
                setOnClickListener { showPanel(i) }
            }
        }
        tabButtons.forEach { tabRow.addView(it) }
        tabButtons[1].contentDescription = getString(R.string.automation_mode)
        tabButtons[2].contentDescription = getString(R.string.visual_explorer)
        tabRowView = tabRow

        // --- Instagram panel (WebView login/session only) ---
        web = EngineHost.web ?: WebView(applicationContext).also { EngineHost.web = it; web = it; configureWebView() }
        (web.parent as? ViewGroup)?.removeView(web)
        loginCard = card(col(
            text("Log in once here. Your password goes only to Instagram, never to this app. Stay signed in for one-tap continue next time.", 14f, muted),
            spacer(8),
            row(
                btn("Reload").apply { setOnClickListener { web.reload() } },
                btn("Clear session / log out").apply {
                    layoutParams = LinearLayout.LayoutParams(-2, dp(44)).apply { leftMargin = dp(8) }
                    setOnClickListener { clearSession() }
                }
            )
        ))
        continueBtn = btn("Continue", true).apply {
            layoutParams = LinearLayout.LayoutParams(0, dp(44), 1f)
            setOnClickListener { showPanel(1); if (!collectionsLoaded && !collectionsLoading) loadCollections() }
        }
        sessionBar = row(
            continueBtn,
            btn("Full screen").apply {
                layoutParams = LinearLayout.LayoutParams(-2, dp(44)).apply { leftMargin = dp(8) }
                setOnClickListener { toggleChrome() }
            },
            btn("Log out").apply {
                layoutParams = LinearLayout.LayoutParams(-2, dp(44)).apply { leftMargin = dp(8) }
                setOnClickListener { clearSession() }
            }
        ).apply {
            visibility = View.GONE
            layoutParams = LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = dp(8) }
        }
        val igPanel = col(
            loginCard, sessionBar,
            web.apply { layoutParams = LinearLayout.LayoutParams(-1, 0, 1f) }
        ).apply { layoutParams = LinearLayout.LayoutParams(-1, 0, 1f) }

        // --- Automation panel ---
        collectionSpinner = Spinner(this).apply {
            adapter = ArrayAdapter(this@MainActivity, android.R.layout.simple_spinner_dropdown_item,
                listOf("Log in to load collections"))
            isEnabled = false
        }
        speedSpinner = Spinner(this).apply {
            adapter = ArrayAdapter(this@MainActivity, android.R.layout.simple_spinner_dropdown_item,
                listOf(getString(R.string.safe_mode), "Normal (0.7s delay)", "Turbo (0.35s delay)"))
        }
        startBtn = btn(getString(R.string.start_unsaving), true).apply { isEnabled = false; setOnClickListener { startAutomation() } }
        pauseBtn = btn(getString(R.string.pause)).apply { isEnabled = false; setOnClickListener { togglePause() } }
        cancelBtn = btn(getString(R.string.cancel)).apply { isEnabled = false; setOnClickListener {
            isEnabled = false; pauseBtn.isEnabled = false; text = "Cancelling..."
            statusText.text = "Cancelling..."; log("Cancel tapped. Stopping now.", "warn")
            EngineHost.keepAlive(); js("ISC.cancel()")
        } }
        statusText = text("Load collections to begin.", 14f, muted)
        progressText = text("", 20f, Color.WHITE, true)
        progressBar = ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal).apply { isIndeterminate = false; max = 100; progress = 0 }
        logText = text("", 12f, muted).apply { setTextIsSelectable(false); isLongClickable = false }
        logScroll = ScrollView(this).apply {
            addView(logText); layoutParams = LinearLayout.LayoutParams(-1, dp(120))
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
                    btn("Load / refresh collections").also { loadBtn = it }.apply { setOnClickListener { loadCollections() } },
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
        selectToggleBtn = btn(getString(R.string.select_all)).apply { setOnClickListener { toggleSelectAll() } }
        downloadBtn = btn("Download").apply {
            layoutParams = LinearLayout.LayoutParams(-2, dp(44)).apply { leftMargin = dp(8) }
            setOnClickListener { downloadSelected() }
        }
        unsaveSelBtn = btn(getString(R.string.unsave_selected), true).apply {
            layoutParams = LinearLayout.LayoutParams(0, dp(44), 1f).apply { leftMargin = dp(8) }
            setOnClickListener { unsaveSelected() }
        }
        val visualPanel = col(
            visualTitle, spacer(6),
            HorizontalScrollView(this).apply {
                addView(collectionsList.apply { orientation = LinearLayout.HORIZONTAL })
                layoutParams = LinearLayout.LayoutParams(-1, -2)
                isHorizontalScrollBarEnabled = false
            },
            spacer(8), visualGrid, spacer(8),
            // Sticky action bar: always reachable, grid scrolls above it.
            row(selectToggleBtn, downloadBtn, unsaveSelBtn),
            spacer(6),
            row(
                btn(getString(R.string.back_to_grid)).apply { setOnClickListener { if (!running) loadVisual(selectedCollectionId) } },
                btn(getString(R.string.all_collections)).apply {
                    layoutParams = LinearLayout.LayoutParams(-2, dp(44)).apply { leftMargin = dp(8) }
                    setOnClickListener { if (!running) loadCollections() }
                }
            )
        ).apply { layoutParams = LinearLayout.LayoutParams(-1, 0, 1f) }

        panels = listOf(igPanel, autoPanel, visualPanel)
        panels.forEach { root.addView(it) }
        root.addView(spacer(8)); root.addView(tabRow)
        setContentView(root)
        EngineHost.activityListener = { msg -> runOnUiThread { handleEvent(msg) } }
        if (RunState.active) {
            val isBlocked = RunState.phase == RunMachine.Phase.BLOCKED
            val isPaused = RunState.phase == RunMachine.Phase.PAUSED || isBlocked
            blockedState = isBlocked; paused = isPaused; lastDone = RunState.done
            setRunningUi(true, blocked = isBlocked)
            if (isPaused) pauseBtn.text = getString(R.string.resume)
            showPanel(1)
            progressText.text = "Unsaved ${RunState.done}" + if (RunState.total > 0) " of ${RunState.total}" else ""
            if (RunState.total > 0) progressBar.progress = (RunState.done * 100 / RunState.total)
            statusText.text = if (isBlocked) RunState.status.ifEmpty { "Paused at ${RunState.done} unsaved. Tap Resume to continue." }
                else if (isPaused) "Paused."
                else "Run continuing in background. Progress live here and in notification."
        } else {
            showPanel(0)
            restoreProgress()
        }
        if (web.url == null) web.loadUrl("https://www.instagram.com/accounts/login/")
        else if (!loggedIn) js("ISC.status()")
    }

    private fun toggleChrome() {
        chromeHidden = !chromeHidden
        headerBox.visibility = if (chromeHidden) View.GONE else View.VISIBLE
        tabRowView.visibility = if (chromeHidden) View.GONE else View.VISIBLE
    }
    private fun showPanel(i: Int) {
        if (running && !UiRules.tabEnabled(true, i, blockedState)) { log("Run in progress. Finish or cancel it before switching tabs.", "warn"); return }
        currentPanel = i
        panels.forEachIndexed { idx, p ->
            p.visibility = if (idx == i) View.VISIBLE else View.GONE
            if (idx == i) { p.alpha = 0f; p.animate().alpha(1f).setDuration(160).start() }
        }
        tabButtons.forEachIndexed { idx, b ->
            b.background = GradientDrawable().apply { cornerRadius = dp(12).toFloat(); setColor(if (idx == i) accent else surface) }
        }
        if (i == 0 || running) EngineHost.keepAlive() else web.onPause()
        if ((i == 1 || i == 2) && hasSessionCookie()) onLoginDetected(autoLoad = true)
    }
    private fun hasSessionCookie(): Boolean {
        val cookies = CookieManager.getInstance().getCookie("https://www.instagram.com") ?: ""
        return cookies.contains("sessionid=")
    }
    private fun onLoginDetected(autoLoad: Boolean) {
        val first = !loggedIn
        loggedIn = true
        loginCard.visibility = View.GONE; sessionBar.visibility = View.VISIBLE
        continueBtn.text = if (username.isNotEmpty()) "Continue as @$username" else "Continue"
        if (!running) sessionText.text = if (username.isNotEmpty()) "Instagram: signed in as @$username" else "Instagram: signed in"
        if (first) log("Login detected. Loading collections automatically...", "success")
        if (autoLoad) maybeAutoLoadCollections()
    }
    private fun maybeAutoLoadCollections() {
        if (!UiRules.shouldAutoLoad(loggedIn || hasSessionCookie(), collectionsLoaded, collectionsLoading, running)) return
        if (!engineReady) { injectEngine(); web.postDelayed({ maybeAutoLoadCollections() }, 900); return }
        loadCollections(auto = true)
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
        web.importantForAutofill = View.IMPORTANT_FOR_AUTOFILL_YES
        s.userAgentString = "Mozilla/5.0 (Linux; Android 14; Pixel 8) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/126.0 Mobile Safari/537.36"
        CookieManager.getInstance().setAcceptCookie(true)
        CookieManager.getInstance().setAcceptThirdPartyCookies(web, false)
        web.addJavascriptInterface(EngineHost.Bridge(), "ISCBridge")
        web.webViewClient = object : WebViewClient() {
            override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean {
                val url = request.url
                // Navigation locked to instagram.com; everything else is blocked,
                // never handed to external apps.
                return !(url.scheme == "https" && Pacing.isInstagramHost(url.host))
            }
            override fun doUpdateVisitedHistory(view: WebView, url: String, isReload: Boolean) {
                super.doUpdateVisitedHistory(view, url, isReload)
                val parsed = Uri.parse(url)
                if (!Pacing.isInstagramHost(parsed.host)) return
                val path = parsed.path ?: ""
                if (path.startsWith("/accounts/login") || path.startsWith("/accounts/emailsignup")) return
                if (hasSessionCookie()) {
                    // Cookie presence is the reliable login signal; username/token
                    // scraping from SPA HTML often finds nothing after login.
                    onLoginDetected(autoLoad = false)
                    if (!postLoginReloaded) {
                        postLoginReloaded = true
                        sessionText.text = "Instagram: signed in. Loading collections..."
                        engineReady = false
                        view.reload() // onPageFinished then auto-loads collections
                    } else maybeAutoLoadCollections()
                }
            }
            override fun onPageFinished(view: WebView, url: String) {
                if (Pacing.isInstagramHost(Uri.parse(url).host)) {
                    injectEngine()
                    if (hasSessionCookie()) { onLoginDetected(autoLoad = false); web.postDelayed({ maybeAutoLoadCollections() }, 700) }
                }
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

    private fun loadCollections(auto: Boolean = false) {
        if (collectionsLoading || running) return
        if (!auto) collectionsAutoAttempts = 0
        collectionsLoading = true
        statusText.text = getString(R.string.loading_collections)
        log("Loading collections...")
        js("ISC.collections()")
    }
    private fun beginBackgroundRun() {
        if (android.os.Build.VERSION.SDK_INT >= 33 &&
            checkSelfPermission(android.Manifest.permission.POST_NOTIFICATIONS) !=
            android.content.pm.PackageManager.PERMISSION_GRANTED)
            requestPermissions(arrayOf(android.Manifest.permission.POST_NOTIFICATIONS), 7)
        EngineHost.keepAlive()
        UnsavingService.start(this)
        log("Run continues in background. You can leave the app; progress is in the notification.")
    }
    private fun startAutomation() {
        if (running) return
        lastLoggedDone = 0
        setRunningUi(true)
        log("Automation run starting. Speed delay ${speedMs()}ms per post (Safe Mode pacing).")
        beginBackgroundRun()
        val pos = collectionSpinner.selectedItemPosition
        if (pos >= 0 && pos < collections.length())
            selectedCollectionId = collections.getJSONObject(pos).optString("id", selectedCollectionId)
        prefs.edit().putString("collectionId", selectedCollectionId).putInt("lastDone", 0).apply()
        js("ISC.automation(${JSONObject.quote(selectedCollectionId)}, ${speedMs()})")
    }
    private fun togglePause() {
        if (blockedState) { statusText.text = "Checking Instagram session before resuming..."; js("ISC.resumeBlocked()") }
        else if (paused) js("ISC.resume()") else js("ISC.pause()")
    }
    private fun loadVisual(collectionId: String) {
        selectedCollectionId = collectionId
        selectedIds.clear()
        visualTitle.text = "Loading..."
        js("ISC.media(${JSONObject.quote(collectionId)}, '')")
    }
    private fun toggleSelectAll() {
        if (running) return
        if (UiRules.allSelected(selectedIds.size, visualItems.length())) selectedIds.clear()
        else for (i in 0 until visualItems.length()) selectedIds.add(visualItems.getJSONObject(i).optString("id"))
        updateSelectionUi()
        (visualGrid.adapter as? VisualAdapter)?.notifyDataSetChanged()
    }
    private fun updateSelectionUi() {
        selectToggleBtn.text = if (UiRules.allSelected(selectedIds.size, visualItems.length()))
            getString(R.string.unselect_all) else getString(R.string.select_all)
        visualTitle.text = "${visualItems.length()} posts - tap to select (${selectedIds.size} selected)"
    }
    private fun unsaveSelected() {
        if (running) return
        if (selectedIds.isEmpty()) { log("Select at least one post first.", "warn"); return }
        lastLoggedDone = 0; setRunningUi(true)
        log("Visual run starting. Selected ${selectedIds.size} posts. Speed delay ${speedMs()}ms per post.")
        beginBackgroundRun()
        showPanel(1)
        js("ISC.unsaveSelected(${JSONObject.quote(JSONArray(selectedIds).toString())}, ${speedMs()})")
    }
    private fun downloadSelected() {
        if (running) return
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
            engineReady = false; loggedIn = false; postLoginReloaded = false; username = ""; collectionsLoaded = false; collectionsAutoAttempts = 0
            collectionsLoaded = false; collectionsLoading = false
            loginCard.visibility = View.VISIBLE; sessionBar.visibility = View.GONE
            startBtn.isEnabled = false
            sessionText.text = "Instagram: signed out. Log in once for one-tap continue."
            web.loadUrl("https://www.instagram.com/accounts/login/")
            log("Session cleared. Cookies, cache and web storage wiped.")
        }
    }
    private fun openUrl(url: String) {
        try {
            startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)))
        } catch (_: Exception) {
            log("No app available to open link.", "warn")
        }
    }
    private fun openFeedback() {
        val url = "https://docs.google.com/forms/d/e/1FAIpQLScZg2iwmLnw5jUMkaL-wD1Y0IthiAeOrCvGB-ju5dWQ9-EMwg/viewform" +
            "?usp=pp_url&entry.1223504217=${Uri.encode("android-0.1.2")}&entry.697050391=$lastDone"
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
        if (msg == lastLogLine) return
        lastLogLine = msg
        val prefix = when (level) { "error" -> "✕ "; "warn" -> "! "; "success" -> "✓ "; else -> "• " }
        logText.append(prefix + msg + "\n")
        val lineCount = logText.lineCount
        if (lineCount > 150) {
            val editable = logText.editableText ?: (logText.text as? android.text.SpannableStringBuilder)
            val excessEnd = logText.layout?.getLineStart(lineCount - 150) ?: -1
            if (editable != null && excessEnd > 0) editable.delete(0, excessEnd)
        }
        logScroll.post { logScroll.fullScroll(View.FOCUS_DOWN) }
    }
    private fun setRunningUi(on: Boolean, blocked: Boolean = false) {
        running = on
        startBtn.isEnabled = UiRules.canStart(on, collectionsLoaded)
        startBtn.alpha = if (startBtn.isEnabled) 1f else 0.35f
        startBtn.text = if (on) "Running..." else getString(R.string.start_unsaving)
        pauseBtn.isEnabled = on; cancelBtn.isEnabled = on
        pauseBtn.alpha = if (on) 1f else 0.35f; cancelBtn.alpha = if (on) 1f else 0.35f
        collectionSpinner.isEnabled = !on && collectionsLoaded
        speedSpinner.isEnabled = !on; loadBtn.isEnabled = !on
        selectToggleBtn.isEnabled = !on; downloadBtn.isEnabled = !on; unsaveSelBtn.isEnabled = !on
        loadBtn.alpha = if (on) 0.35f else 1f; unsaveSelBtn.alpha = if (on) 0.35f else 1f
        // Lock other tabs during a run: no Automation/Visual conflict.
        tabButtons.forEachIndexed { idx, b ->
            val en = UiRules.tabEnabled(on, idx, blocked)
            b.isEnabled = en
            b.alpha = if (en) 1f else 0.4f
        }
        if (blocked) sessionText.text = "Run paused. Fix the issue in the Instagram tab if needed, then Resume."
        else if (on) sessionText.text = "Unsaving in progress. Other tabs locked until it finishes."
        else if (loggedIn) sessionText.text = if (username.isNotEmpty()) "Instagram: signed in as @$username. Collections ready." else "Instagram: signed in. Collections ready."
        else sessionText.text = "Instagram: log in once below. Next time, one-tap continue."
        if (!on) { paused = false; blockedState = false; pauseBtn.text = getString(R.string.pause); cancelBtn.text = getString(R.string.cancel) }
    }
    private fun removeUnsavedFromVisual(msg: JSONObject, clearSelection: Boolean) {
        val arr = msg.optJSONArray("unsavedIds")
        if (arr != null && arr.length() > 0) {
            val removed = hashSetOf<String>()
            for (i in 0 until arr.length()) removed.add(arr.optString(i))
            val kept = JSONArray()
            for (i in 0 until visualItems.length()) {
                val item = visualItems.getJSONObject(i)
                if (!removed.contains(item.optString("id"))) kept.put(item)
            }
            visualItems = kept
            selectedIds.removeAll(removed)
        }
        if (clearSelection) selectedIds.clear()
        updateSelectionUi()
        (visualGrid.adapter as? VisualAdapter)?.notifyDataSetChanged()
    }

    private fun handleEvent(msg: JSONObject) {
        when (msg.optString("type")) {
            "ready", "session" -> {
                engineReady = true
                val user = msg.optString("username")
                val hasAuth = msg.optBoolean("hasToken") && msg.optBoolean("actor")
                if (user.isNotEmpty() || hasAuth || hasSessionCookie() || msg.optBoolean("hasSession")) {
                    val firstDetect = !loggedIn
                    loggedIn = true; if (user.isNotEmpty()) username = user
                    loginCard.visibility = View.GONE; sessionBar.visibility = View.VISIBLE
                    continueBtn.text = if (username.isNotEmpty()) "Continue as @$username" else "Continue"
                    sessionText.text = if (username.isNotEmpty()) "Instagram: signed in as @$username" else "Instagram: signed in"
                    if (firstDetect) log("Login detected. Loading collections automatically...", "success")
                    maybeAutoLoadCollections()
                } else if (!loggedIn) {
                    sessionText.text = "Instagram: log in once below. Next time, one-tap continue."
                }
            }
            "collections" -> {
                collectionsLoading = false; collectionsLoaded = true
                collections = msg.optJSONArray("collections") ?: JSONArray()
                val names = (0 until collections.length()).map {
                    val c = collections.getJSONObject(it)
                    "${c.optString("name")} (${c.optString("count")})"
                }
                collectionSpinner.adapter = ArrayAdapter(this, android.R.layout.simple_spinner_dropdown_item, names)
                collectionSpinner.isEnabled = !running
                startBtn.isEnabled = UiRules.canStart(running, true)
                statusText.text = "Collections loaded. Pick one and Start Unsaving."
                collectionsAutoAttempts = 0
                loggedIn = true; loginCard.visibility = View.GONE; sessionBar.visibility = View.VISIBLE
                val namesLog = (0 until collections.length()).joinToString(", ") { val c = collections.getJSONObject(it); "${c.optString("name")} (${c.optString("count")})" }
                log("Loaded ${collections.length()} collection(s): $namesLog", "success")
                if (username.isEmpty()) sessionText.text = "Instagram: signed in. Collections ready."
                renderCollectionsList()
                val user = msg.optString("username")
                if (user.isNotEmpty()) { loggedIn = true; username = user
                    loginCard.visibility = View.GONE; sessionBar.visibility = View.VISIBLE
                    continueBtn.text = "Continue as @$user"
                    sessionText.text = "Instagram: signed in as @$user. Collections ready." }
            }
            "media" -> {
                visualItems = msg.optJSONArray("items") ?: JSONArray()
                updateSelectionUi()
                visualGrid.adapter = VisualAdapter()
                if (visualItems.length() == 0) log("No posts in this collection.", "warn")
            }
            "started" -> { blockedState = false; setRunningUi(true); statusText.text = "Unsaving in background. You can leave the app."; log("Run started. Live per-post logs below.") }
            "progress" -> {
                lastDone = msg.optInt("done")
                val total = msg.optInt("total")
                progressText.text = if (total > 0) "Unsaved $lastDone of $total" else "Unsaved $lastDone"
                if (UiRules.shouldLogProgress(lastLoggedDone, lastDone)) {
                    lastLoggedDone = lastDone
                    log(if (total > 0) "Unsaved $lastDone/$total posts." else "Unsaved $lastDone posts.", "success")
                }
                if (total > 0) progressBar.progress = (lastDone * 100 / total)
                prefs.edit().putInt("lastDone", lastDone).apply()
            }
            "status" -> statusText.text = msg.optString("text")
            "log" -> log(msg.optString("text"), msg.optString("level", "info"))
            "paused" -> { paused = true; pauseBtn.text = getString(R.string.resume); statusText.text = "Paused."; log("Paused at $lastDone unsaved.", "warn") }
            "resumed" -> { paused = false; blockedState = false; setRunningUi(true); pauseBtn.text = getString(R.string.pause); statusText.text = "Unsaving..."; log("Resumed at $lastDone unsaved.", "success") }
            "finished" -> {
                setRunningUi(false); lastDone = msg.optInt("done")
                progressText.text = "Unsaved $lastDone posts."
                statusText.text = "Clean up complete!"
                log("Finished. Unsaved $lastDone posts.", "success")
                val runs = prefs.getInt("completedRuns", 0) + 1
                val lifetime = prefs.getInt("lifetimeUnsaved", 0) + lastDone
                prefs.edit().putInt("completedRuns", runs).putInt("lifetimeUnsaved", lifetime)
                    .putInt("lastDone", lastDone).apply()
                removeUnsavedFromVisual(msg, clearSelection = true)
                maybeShowRating(lastDone)
            }
            "cancelled" -> {
                setRunningUi(false); lastDone = msg.optInt("done")
                progressText.text = "Unsaved $lastDone posts."
                statusText.text = "Cancelled. Unsaved $lastDone so far, progress saved."
                log("Cancelled after $lastDone unsaves. No further posts will be unsaved.", "warn")
                prefs.edit().putInt("lastDone", lastDone).apply()
                removeUnsavedFromVisual(msg, clearSelection = false)
            }
            "blocked" -> {
                // Circuit breaker: run stays alive paused at exact progress.
                blockedState = true; paused = true; lastDone = msg.optInt("done")
                setRunningUi(true, blocked = true)
                pauseBtn.text = getString(R.string.resume)
                val total = msg.optInt("total")
                progressText.text = if (total > 0) "Unsaved $lastDone of $total" else "Unsaved $lastDone"
                statusText.text = msg.optString("text", "Paused at $lastDone unsaved. Tap Resume to continue.")
                log("Paused at $lastDone unsaved. ${msg.optString("reason")} Tap Resume to continue exactly where it stopped.", "error")
                prefs.edit().putInt("lastDone", lastDone).apply()
            }
            "error" -> {
                val wasLoadingCollections = collectionsLoading
                collectionsLoading = false
                if (wasLoadingCollections && !running && collectionsAutoAttempts < 2 && hasSessionCookie()) {
                    collectionsAutoAttempts++
                    val delay = if (collectionsAutoAttempts == 1) 2000L else 5000L
                    log("Collections auto-load failed, retrying in ${delay / 1000}s (attempt ${collectionsAutoAttempts + 1}/3)...", "warn")
                    web.postDelayed({ maybeAutoLoadCollections() }, delay)
                    return
                }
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
        if (isFinishing || isDestroyed) return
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
                layoutParams = LinearLayout.LayoutParams(dp(44), dp(44))
                scaleType = ImageView.ScaleType.CENTER_CROP
                setBackgroundColor(surface)
            }
            if (cover.isNotEmpty()) loadThumb(cover, img)
            val rowView = row(img, col(
                text(c.optString("name"), 16f, Color.WHITE, true),
                text("${c.optString("count")} posts", 13f, muted)
            ).apply { setPadding(dp(12), 0, 0, 0) })
            val itemCard = card(rowView).apply {
                layoutParams = LinearLayout.LayoutParams(-2, -2).apply { rightMargin = dp(8); bottomMargin = 0 }
                setPadding(dp(10), dp(10), dp(10), dp(10))
            }
            itemCard.setOnClickListener { if (!running) loadVisual(c.optString("id")) }
            collectionsList.addView(itemCard)
        }
        if (collections.length() == 0)
            collectionsList.addView(text("No collections yet. Load collections from Automation tab.", 14f, muted))
    }
    private fun loadThumb(url: String, target: ImageView) {
        thumbCache.get(url)?.let { target.tag = url; target.setImageBitmap(it); return }
        target.setImageBitmap(null)
        target.tag = url
        io.execute {
            var conn: HttpURLConnection? = null
            try {
                conn = URL(url).openConnection() as HttpURLConnection
                conn.connectTimeout = 8000; conn.readTimeout = 8000
                val bytes = conn.inputStream.use { it.readBytes() }
                val opts = BitmapFactory.Options().apply { inSampleSize = 4 }
                val bmp = BitmapFactory.decodeByteArray(bytes, 0, bytes.size, opts) ?: return@execute
                thumbCache.put(url, bmp)
                runOnUiThread { if (target.tag == url) target.setImageBitmap(bmp) }
            } catch (e: Exception) { /* placeholder stays */ }
            finally { conn?.disconnect() }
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
                if (running) return@setOnClickListener
                if (selectedIds.contains(id)) selectedIds.remove(id) else selectedIds.add(id)
                updateSelectionUi()
                notifyDataSetChanged()
            }
            return frame
        }
    }

    override fun onPause() { super.onPause(); if (::web.isInitialized && !RunState.active) web.onPause() else EngineHost.keepAlive() }
    override fun onResume() { super.onResume(); if (::web.isInitialized && (panels[0].visibility == View.VISIBLE || RunState.active)) EngineHost.keepAlive() }
    override fun onDestroy() {
        EngineHost.activityListener = null
        if (::web.isInitialized) (web.parent as? ViewGroup)?.removeView(web)
        // Engine/WebView intentionally survive in EngineHost so background
        // runs continue; only clear-session wipes it.
        io.shutdownNow()
        super.onDestroy()
    }
    override fun dispatchTouchEvent(ev: android.view.MotionEvent): Boolean {
        if (ev.action == android.view.MotionEvent.ACTION_DOWN && ::logText.isInitialized && logText.hasSelection()) {
            val r = android.graphics.Rect()
            if (logText.getGlobalVisibleRect(r)) {
                val pad = dp(24)
                r.inset(-pad, -pad)
                if (!r.contains(ev.rawX.toInt(), ev.rawY.toInt())) {
                    (logText.text as? android.text.Spannable)?.let { android.text.Selection.removeSelection(it) }
                    logText.clearFocus()
                }
            }
        }
        return super.dispatchTouchEvent(ev)
    }
    @Deprecated("Deprecated in Java")
    override fun onBackPressed() {
        if (panels[0].visibility == View.VISIBLE && web.canGoBack()) web.goBack()
        else @Suppress("DEPRECATION") super.onBackPressed()
    }
}
