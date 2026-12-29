// Instagram Saved Cleaner - Android engine.
// Adapted from the Chrome extension content.js (v1.4). Runs in the
// instagram.com page context inside the app WebView, same-origin only.
// Native code never sees the password; this script only calls the same
// endpoints Instagram's own web client calls, in the signed-in session.
(function () {
  if (window.__iscAndroidInjected) return;
  window.__iscAndroidInjected = true;
  var IG_APP_ID = "936619743392459";
  var UNSAVE_DOC_ID = "27203919972607144";
  var COLLECTION_DOC_ID = "30136462645946287";
  var clientMutationId = 0;
  var cachedUsername = "";
  var state = { running: false, paused: false, cancelled: false, blocked: false, generation: 0, pending: null, currentDone: 0, cancelPosted: false, unsavedIds: [] };
  var activeControllers = [];
  // Retry/circuit-breaker policy, mirrored in RetryPolicy (Pacing.kt).
  var UNSAVE_TIMEOUT_MS = 30000;
  var RETRY_DELAYS_MS = [3000, 8000, 20000];
  var CIRCUIT_BREAKER_FAILURES = 3;

  function post(type, data) {
    try {
      var msg = data || {}; msg.type = type;
      if (window.ISCBridge && window.ISCBridge.post) window.ISCBridge.post(JSON.stringify(msg));
    } catch (e) { /* bridge gone */ }
  }
  function sleep(ms) { return new Promise(function (r) { setTimeout(r, ms); }); }
  function jitter() { return Math.floor(Math.random() * 300); }

  function pageToken(patterns) {
    var html = document.documentElement.innerHTML;
    for (var i = 0; i < patterns.length; i++) {
      var m = html.match(patterns[i]);
      if (m && m[1]) return m[1];
    }
    return null;
  }
  function getFbDtsg() { return pageToken([/"DTSGInitialData",\[\],\{"token":"([^"]+)"/, /"fb_dtsg":"([^"]+)"/, /name="fb_dtsg" value="([^"]+)"/]); }
  function getLsd() { return pageToken([/"LSD",\[\],\{"token":"([^"]+)"/, /"lsd":"([^"]+)"/]); }
  function getActorId() { return pageToken([/"actor_id":"(\d+)"/, /"USER_ID":"(\d+)"/, /"IG_USER_EIMU":"(\d+)"/]); }
  function getUsername() {
    if (cachedUsername) return cachedUsername;
    var u = pageToken([
      /"viewer":\{[^}]{0,300}"username":"([^"]+)"/,
      /"username":"([^"]+)","is_private":(?:false|true),"is_verified":[^}]*"profile_pic_url"/
    ]);
    if (u) cachedUsername = u;
    return u;
  }
  async function resolveUsername() {
    var u = getUsername();
    if (u) return u;
    if (!getActorId() && document.cookie.indexOf("ds_user_id=") < 0) return "";
    try {
      var res = await fetchTimeout("/api/v1/accounts/current_user/?edit=true", { headers: headers(), credentials: "include" }, 10000);
      if (res.ok) {
        var json = await res.json();
        if (json && json.user && json.user.username) {
          cachedUsername = json.user.username;
          return cachedUsername;
        }
      }
    } catch (e) { /* fallback to empty */ }
    return "";
  }
  function getCsrfToken() {
    var m = document.cookie.match(/(?:^|;\s*)csrftoken=([^;]+)/);
    if (m && m[1]) return m[1];
    var meta = document.querySelector('meta[name="csrf-token"]');
    return meta ? meta.content : "";
  }
  function headers(extra) {
    var h = { "X-IG-App-ID": IG_APP_ID, "X-CSRFToken": getCsrfToken(), "X-Requested-With": "XMLHttpRequest" };
    if (extra) for (var k in extra) h[k] = extra[k];
    return h;
  }
  function extractItems(feed) {
    if (!feed) return [];
    if (Array.isArray(feed.items)) return feed.items;
    if (Array.isArray(feed.medias)) return feed.medias;
    if (Array.isArray(feed.sections)) {
      var out = [];
      feed.sections.forEach(function (sec) {
        if (sec.layout_content && sec.layout_content.medias)
          sec.layout_content.medias.forEach(function (m) { out.push(m.media || m); });
      });
      if (out.length) return out;
    }
    return [];
  }
  function thumbOf(m) {
    return (m.image_versions2 && m.image_versions2.candidates && m.image_versions2.candidates[0] && m.image_versions2.candidates[0].url)
      || m.display_url || m.thumbnail_src || "";
  }

  function classifiedError(kind, message) { var e = new Error(message); e.kind = kind; return e; }
  function classifyBody(status, text) {
    var t = (text || "").toLowerCase();
    if (status === 429 || t.indexOf("rate limit") >= 0 || t.indexOf("too many requests") >= 0) return "rate_limit";
    if (t.indexOf("checkpoint") >= 0 || t.indexOf("challenge") >= 0 || t.indexOf("feedback_required") >= 0 || t.indexOf("suspicious") >= 0) return "checkpoint";
    if (status === 401 || t.indexOf("login_required") >= 0 || t.indexOf("not logged in") >= 0) return "login";
    if (status === 403) return "checkpoint";
    return null;
  }
  function kindMessage(kind) {
    return {
      timeout: "Instagram did not respond in 30s (slow network or throttling).",
      network: "Network request failed (connection lost or reset). Check your connection.",
      rate_limit: "Instagram rate limit (429). Pausing to safeguard your account.",
      checkpoint: "Instagram checkpoint/challenge. Open the Instagram tab and complete the check, then tap Resume.",
      login: "Instagram session expired. Log in again in the Instagram tab, then tap Resume.",
      token: "Instagram page token missing. Reload the Instagram tab, then tap Resume.",
      http: "Instagram returned an error.",
      graphql: "Instagram rejected the unsave request."
    }[kind] || "Unknown error.";
  }
  async function fetchTimeout(url, opts, timeoutMs) {
    var controller = new AbortController();
    activeControllers.push(controller);
    var id = setTimeout(function () { controller.abort(); }, timeoutMs || UNSAVE_TIMEOUT_MS);
    try {
      opts = opts || {}; opts.signal = controller.signal;
      return await fetch(url, opts);
    } catch (err) {
      if (err.name === "AbortError") {
        if (state.cancelled) throw classifiedError("cancelled", "Cancelled.");
        throw classifiedError("timeout", kindMessage("timeout"));
      }
      throw classifiedError("network", kindMessage("network") + " (" + err.message + ")");
    } finally {
      clearTimeout(id);
      var i = activeControllers.indexOf(controller);
      if (i >= 0) activeControllers.splice(i, 1);
    }
  }

  async function fetchSavedFeed(maxId) {
    var url = "/api/v1/feed/saved/posts/?count=120" + (maxId ? "&max_id=" + encodeURIComponent(maxId) : "");
    var res = await fetchTimeout(url, { headers: headers(), credentials: "include" });
    if (!res.ok) {
      var kind = classifyBody(res.status, "") || "http";
      throw classifiedError(kind, kindMessage(kind) + " (HTTP " + res.status + " loading saved posts)");
    }
    return res.json();
  }

  async function fetchCollectionMedia(collectionId, maxId) {
    if (!collectionId) throw new Error("No collection selected.");
    if (collectionId === "ALL_MEDIA_AUTO_COLLECTION") {
      var feed = await fetchSavedFeed(maxId);
      return { items: extractItems(feed), next_max_id: feed.next_max_id || null, more_available: !!feed.more_available };
    }
    var fbDtsg = getFbDtsg();
    if (!fbDtsg) throw classifiedError("token", kindMessage("token"));
    var body = new URLSearchParams({
      fb_dtsg: fbDtsg, lsd: getLsd() || "", fb_api_caller_class: "RelayModern",
      fb_api_req_friendly_name: "PolarisSavedCollectionPageWWWQuery", server_timestamps: "true",
      variables: JSON.stringify({
        after: maxId || null, collection_id: String(collectionId), first: 12,
        __relay_internal__pv__PolarisShortDramaEnabledrelayprovider: true,
        __relay_internal__pv__PolarisFeaturesViewCountEnabledrelayprovider: true,
        __relay_internal__pv__PolarisSEOIsCrawlerrelayprovider: false
      }),
      doc_id: COLLECTION_DOC_ID
    });
    var res = await fetchTimeout("/api/graphql", {
      method: "POST", credentials: "include", body: body.toString(),
      headers: headers({ "Content-Type": "application/x-www-form-urlencoded", "X-Instagram-AJAX": "1", "X-FB-LSD": getLsd() || "", "X-FB-Friendly-Name": "PolarisSavedCollectionPageWWWQuery" })
    });
    var text = await res.text(); var json;
    try { json = JSON.parse(text); } catch (e) {
      var k0 = classifyBody(res.status, text) || "http";
      throw classifiedError(k0, kindMessage(k0) + " (HTTP " + res.status + " loading collection posts)");
    }
    var media = json.data && json.data.fetch__MediaCollection && json.data.fetch__MediaCollection.media;
    if (!res.ok || json.errors || !media) {
      var k1 = classifyBody(res.status, text) || "graphql";
      throw classifiedError(k1, kindMessage(k1) + " (collection feed HTTP " + res.status + ")");
    }
    return {
      items: (media.edges || []).map(function (e) { return e.node; }).filter(Boolean),
      next_max_id: media.page_info && media.page_info.has_next_page ? media.page_info.end_cursor : null,
      more_available: !!(media.page_info && media.page_info.has_next_page)
    };
  }

  // Returns {ok:true} or {ok:false, kind, detail}. Never throws for
  // expected Instagram/network failures, so the loop can retry/classify.
  async function unsavePost(mediaId) {
    var rawId = mediaId ? String(mediaId).split("_")[0] : mediaId;
    var fbDtsg = getFbDtsg(); var actorId = getActorId();
    if (!fbDtsg || !actorId) return { ok: false, kind: "token", detail: kindMessage("token") };
    var body = new URLSearchParams({
      fb_dtsg: fbDtsg, lsd: getLsd() || "", fb_api_caller_class: "RelayModern",
      fb_api_req_friendly_name: "PolarisAPIUnsavePostMutation", server_timestamps: "true",
      variables: JSON.stringify({ input: { media_id: rawId, actor_id: actorId, client_mutation_id: String(++clientMutationId) } }),
      doc_id: UNSAVE_DOC_ID
    });
    try {
      var res = await fetchTimeout("/api/graphql", {
        method: "POST", credentials: "include", body: body.toString(),
        headers: headers({ "Content-Type": "application/x-www-form-urlencoded", "X-Instagram-AJAX": "1", "X-FB-LSD": getLsd() || "", "X-FB-Friendly-Name": "PolarisAPIUnsavePostMutation" })
      }, UNSAVE_TIMEOUT_MS);
      var text = await res.text();
      if (!res.ok || /"errors"/.test(text)) {
        var kind = classifyBody(res.status, text) || (res.ok ? "graphql" : "http");
        return { ok: false, kind: kind, detail: kindMessage(kind) + " (HTTP " + res.status + ")" };
      }
      return { ok: true };
    } catch (err) {
      return { ok: false, kind: err.kind || "network", detail: err.message };
    }
  }

  async function interruptibleSleep(ms, gen) {
    var end = Date.now() + ms;
    while (Date.now() < end) {
      if (state.cancelled || gen !== state.generation) return false;
      await sleep(Math.min(400, end - Date.now()));
    }
    return true;
  }

  // One post, up to 3 retries (3s/8s/20s). 429 waits 60s and retries the
  // same post without consuming a retry. Checkpoint/login/token are fatal
  // for the run: no retry, circuit breaker pauses for manual Resume.
  async function unsaveWithRetry(mediaId, gen) {
    var retries = 0;
    while (true) {
      if (state.cancelled || gen !== state.generation) return { ok: false, kind: "cancelled" };
      await waitWhilePaused(gen);
      var r = await unsavePost(mediaId);
      if (r.ok) return r;
      if (r.kind === "rate_limit") {
        post("log", { text: kindMessage("rate_limit"), level: "warn" });
        await rateLimitWait(gen);
        continue;
      }
      if (r.kind === "checkpoint" || r.kind === "login" || r.kind === "token") return r;
      if (retries >= RETRY_DELAYS_MS.length) return r;
      var delay = RETRY_DELAYS_MS[retries]; retries++;
      post("log", { text: r.detail + " Retrying same post in " + (delay / 1000) + "s (retry " + retries + "/3).", level: "warn" });
      post("status", { text: "Retrying post in " + (delay / 1000) + "s (" + r.kind + ")..." });
      if (!(await interruptibleSleep(delay, gen))) return { ok: false, kind: "cancelled" };
    }
  }

  async function waitWhilePaused(gen) {
    while (state.paused && !state.cancelled && gen === state.generation) await sleep(200);
  }
  async function rateLimitWait(gen) {
    for (var s = 60; s > 0; s--) {
      if (state.cancelled || gen !== state.generation) return;
      post("status", { text: "Instagram rate limit (429). Pausing " + s + "s to safeguard your account..." });
      if (!(await interruptibleSleep(1000, gen))) return;
    }
  }

  // Shared unsave loop. ctx: {done,total,index}. On circuit-breaker trip
  // returns blocked with index pointing at the failed post (not skipped,
  // not counted), so Resume retries exactly there. Done count is exact:
  // only confirmed unsaves increment it.
  async function unsaveIds(ids, speed, gen, ctx, metaMap) {
    var consecutive = 0;
    for (var i = ctx.index; i < ids.length; i++) {
      if (state.cancelled || gen !== state.generation) return { done: ctx.done, index: i, cancelled: true };
      await waitWhilePaused(gen);
      var meta = metaMap && metaMap[ids[i]];
      var label = (meta && meta.author ? "by @" + meta.author : "") + (meta && meta.code ? " (p/" + meta.code + ")" : "");
      post("log", { text: "Unsaving post" + (label ? " " + label : "") + "...", level: "info" });
      var r = await unsaveWithRetry(ids[i], gen);
      if (r.ok) {
        ctx.done++; state.currentDone = ctx.done; consecutive = 0;
        state.unsavedIds.push(ids[i]);
        post("progress", { done: ctx.done, total: ctx.total });
        post("log", { text: "Unsaved post" + (label ? " " + label : "") + ".", level: "success" });
      } else if (r.kind === "cancelled") {
        return { done: ctx.done, index: i, cancelled: true };
      } else {
        consecutive++;
        var fatal = (r.kind === "checkpoint" || r.kind === "login" || r.kind === "token");
        post("log", { text: "Failed to unsave a post after retries: " + r.detail + " (failure " + consecutive + "/" + CIRCUIT_BREAKER_FAILURES + ")", level: "error" });
        if (fatal || consecutive >= CIRCUIT_BREAKER_FAILURES) {
          return { done: ctx.done, index: i, blocked: true, kind: r.kind, reason: r.detail };
        }
        post("log", { text: "Skipping that post for now and continuing.", level: "warn" });
        await interruptibleSleep(Math.max(speed, 3000) + jitter(), gen);
        continue;
      }
      if (i < ids.length - 1) await interruptibleSleep(speed + jitter(), gen);
    }
    return { done: ctx.done, index: ids.length };
  }

  async function verifySession() {
    if (!getFbDtsg() || !getActorId()) return { ok: false, kind: "token", detail: kindMessage("token") };
    try {
      var res = await fetchTimeout("/api/v1/feed/saved/posts/?count=1", { headers: headers(), credentials: "include" });
      var text = res.ok ? "" : await res.text();
      if (!res.ok) {
        var kind = classifyBody(res.status, text) || "http";
        return { ok: false, kind: kind, detail: kindMessage(kind) + " (HTTP " + res.status + ")" };
      }
      return { ok: true, username: getUsername() || "" };
    } catch (err) { return { ok: false, kind: err.kind || "network", detail: err.message }; }
  }

  function tripBlocked(pending, reason) {
    state.blocked = true; state.paused = false; state.pending = pending;
    post("blocked", { done: pending.ctx.done, total: pending.ctx.total, reason: reason,
      text: "Paused at " + pending.ctx.done + " unsaved. " + reason + " Tap Resume to continue exactly where it stopped." });
  }

  function postCancelled(done) {
    if (state.cancelPosted) return;
    var removed = state.unsavedIds.slice();
    state.cancelPosted = true; state.running = false; state.blocked = false; state.paused = false; state.pending = null;
    post("cancelled", { done: done, unsavedIds: removed });
  }

  async function visualLoop(ids, speed, gen, ctx) {
    state.currentDone = ctx.done;
    var r = await unsaveIds(ids, speed, gen, ctx);
    ctx.done = r.done; ctx.index = r.index;
    if (r.blocked) { tripBlocked({ mode: "visual", ids: ids, speed: speed, gen: gen, ctx: ctx }, r.reason); return; }
    if (r.cancelled) { postCancelled(r.done); return; }
    state.running = false;
    post("finished", { done: r.done, unsavedIds: state.unsavedIds.slice() });
  }

  // rs: {done,cursor,ids,index,more} - ids/index carry a blocked page so
  // Resume continues the same page; cursor/more carry pagination.
  async function automationLoop(collectionId, speed, gen, rs) {
    state.currentDone = rs.done;
    var emptyStreak = 0;
    try {
      while (!state.cancelled && gen === state.generation) {
        await waitWhilePaused(gen);
        if (!rs.ids) {
          rs.batch = (rs.batch || 0) + 1;
          post("log", { text: "Fetching batch " + rs.batch + " of saved posts...", level: "info" });
          var page = null; var pageErr = null;
          for (var attempt = 0; attempt <= RETRY_DELAYS_MS.length; attempt++) {
            try { page = await fetchCollectionMedia(collectionId, rs.cursor); pageErr = null; break; }
            catch (err) {
              pageErr = err;
              if (err.kind === "rate_limit") { await rateLimitWait(gen); attempt--; continue; }
              if (err.kind === "checkpoint" || err.kind === "login" || err.kind === "token") break;
              if (attempt < RETRY_DELAYS_MS.length) {
                post("log", { text: "Loading next batch failed: " + err.message + " Retrying in " + (RETRY_DELAYS_MS[attempt] / 1000) + "s.", level: "warn" });
                if (!(await interruptibleSleep(RETRY_DELAYS_MS[attempt], gen))) break;
              }
            }
          }
          if (state.cancelled || gen !== state.generation) break;
          if (!page) {
            var ctx0 = { done: rs.done, total: 0, index: 0 };
            tripBlocked({ mode: "automation", collectionId: collectionId, speed: speed, gen: gen, ctx: ctx0, resumeState: rs },
              pageErr ? pageErr.message : kindMessage("network"));
            return;
          }
          rs.meta = rs.meta || {};
          rs.ids = page.items.map(function (m) {
            var media = m.media || m;
            var id = String(media.id || media.pk || "");
            if (id) rs.meta[id] = {
              author: (media.user && media.user.username) || (media.owner && media.owner.username) || "",
              code: media.code || media.shortcode || ""
            };
            return id;
          }).filter(Boolean);
          rs.index = 0; rs.more = page.more_available;
          rs.nextCursor = page.next_max_id || "";
          if (!rs.ids.length) {
            rs.ids = null; emptyStreak++;
            if (!rs.more || emptyStreak >= 3) break;
            rs.cursor = rs.nextCursor; await interruptibleSleep(3000, gen); continue;
          }
          emptyStreak = 0;
          post("progress", { done: rs.done, total: rs.done + rs.ids.length });
          post("log", { text: "Batch " + rs.batch + ": fetched " + rs.ids.length + " posts, total now " + (rs.done + rs.ids.length) + ". Unsaving batch " + rs.batch + "...", level: "success" });
        }
        var ctx = { done: rs.done, total: rs.done + (rs.ids.length - rs.index), index: rs.index };
        var r = await unsaveIds(rs.ids, speed, gen, ctx, rs.meta);
        rs.done = r.done; rs.index = r.index;
        if (r.blocked) {
          tripBlocked({ mode: "automation", collectionId: collectionId, speed: speed, gen: gen, ctx: ctx, resumeState: rs }, r.reason);
          return;
        }
        if (r.cancelled) break;
        rs.ids = null; rs.index = 0;
        if (!rs.more) break;
        post("log", { text: "Batch " + (rs.batch || 1) + " complete (" + rs.done + " unsaved so far). Fetching next batch...", level: "success" });
        // All-posts feed refills from the top as items are removed; custom
        // collections paginate by cursor.
        rs.cursor = collectionId === "ALL_MEDIA_AUTO_COLLECTION" ? "" : (rs.nextCursor || "");
        await interruptibleSleep(1000, gen);
      }
      if (state.cancelled || gen !== state.generation) { postCancelled(rs.done); return; }
      state.running = false;
      post("finished", { done: rs.done });
    } catch (err) {
      if (state.cancelled || gen !== state.generation || err.kind === "cancelled") { postCancelled(rs.done); return; }
      state.running = false;
      post("error", { text: err.message, done: rs.done });
    }
  }

  window.ISC = {
    status: async function () {
      var username = await resolveUsername();
      post("session", { username: username || "", hasToken: !!getFbDtsg(), actor: !!getActorId(), hasSession: document.cookie.indexOf("ds_user_id=") >= 0 });
    },
    collections: async function () {
      try {
        var feed = await fetchSavedFeed("");
        var items = extractItems(feed);
        var covers = [];
        items.forEach(function (it) { var m = it.media || it; if (covers.length < 4 && thumbOf(m)) covers.push(thumbOf(m)); });
        var collections = [{
          id: "ALL_MEDIA_AUTO_COLLECTION", name: "All posts",
          count: feed.more_available ? items.length + "+" : String(items.length), covers: covers
        }];
        // Custom collections: read links from the Saved page (REST list is gone).
        var username = await resolveUsername();
        try {
          if (username) {
            var pageRes = await fetch("/" + username + "/saved/", { credentials: "include" });
            if (pageRes.ok) {
              var html = await pageRes.text();
              var re = new RegExp("/" + username + "/saved/([^/\"]+)/(\\d+)/", "g");
              var seen = {}; var m;
              while ((m = re.exec(html)) !== null) {
                if (seen[m[2]]) continue; seen[m[2]] = true;
                collections.push({ id: m[2], name: decodeURIComponent(m[1]).replace(/-/g, " "), count: "?", covers: [] });
              }
            }
          }
          for (var i = 1; i < collections.length; i++) {
            try {
              var page = await fetchCollectionMedia(collections[i].id, "");
              collections[i].count = page.more_available ? page.items.length + "+" : String(page.items.length);
              collections[i].covers = page.items.slice(0, 4).map(thumbOf).filter(Boolean);
            } catch (e) { /* name-only tile */ }
          }
        } catch (e) {
          post("log", { text: "Could not load custom collections: " + e.message + " All posts is still available.", level: "warn" });
        }
        post("collections", { collections: collections, username: username || "" });
      } catch (err) { post("error", { text: err.message }); }
    },
    media: async function (collectionId, maxId) {
      try {
        var page = await fetchCollectionMedia(collectionId, maxId || "");
        var items = page.items.map(function (m) {
          var media = m.media || m;
          var dl = (media.video_versions && media.video_versions[0] && media.video_versions[0].url) || thumbOf(media);
          return { id: String(media.id || media.pk || ""), thumb: thumbOf(media), download: dl, isVideo: !!media.video_versions };
        }).filter(function (x) { return x.id; });
        post("media", { items: items, nextMaxId: page.next_max_id || "", more: page.more_available });
      } catch (err) { post("error", { text: err.message }); }
    },
    automation: async function (collectionId, speed) {
      if (state.running) return;
      state.running = true; state.paused = false; state.cancelled = false; state.blocked = false; state.pending = null; state.cancelPosted = false; state.currentDone = 0; state.unsavedIds = [];
      var gen = ++state.generation;
      post("started", {});
      await automationLoop(collectionId, speed, gen, { done: 0, cursor: "", ids: null, index: 0, more: true });
    },
    unsaveSelected: async function (idsJson, speed) {
      if (state.running) return;
      var ids = JSON.parse(idsJson);
      state.running = true; state.paused = false; state.cancelled = false; state.blocked = false; state.pending = null; state.cancelPosted = false; state.currentDone = 0; state.unsavedIds = [];
      var gen = ++state.generation;
      post("started", {});
      await visualLoop(ids, speed, gen, { done: 0, total: ids.length, index: 0 });
    },
    pause: function () { if (!state.blocked) { state.paused = true; post("paused", {}); } },
    resume: function () {
      if (state.blocked) { window.ISC.resumeBlocked(); return; }
      state.paused = false; post("resumed", {});
    },
    // Resume after circuit breaker: verify session first, then continue
    // exactly at the failed post with the exact done count.
    resumeBlocked: async function () {
      if (!state.blocked || !state.pending) return;
      var pending = state.pending;
      post("status", { text: "Checking Instagram session before resuming..." });
      var v = await verifySession();
      if (!v.ok) {
        post("log", { text: "Cannot resume yet: " + v.detail, level: "error" });
        tripBlocked(pending, v.detail);
        return;
      }
      state.blocked = false; state.pending = null; state.paused = false; state.cancelled = false;
      post("resumed", {});
      post("log", { text: "Session OK. Resuming at " + pending.ctx.done + " unsaved.", level: "success" });
      if (pending.mode === "automation")
        await automationLoop(pending.collectionId, pending.speed, pending.gen, pending.resumeState);
      else
        await visualLoop(pending.ids, pending.speed, pending.gen, pending.ctx);
    },
    // Immediate cancel: abort in-flight fetches, interrupt every sleep
    // (pacing, retry backoff, 429 countdown, paused wait all poll the
    // cancelled flag/generation in <=400ms chunks), post terminal state
    // now. At most an already-sent request may still land server-side.
    cancel: function () {
      if (!state.running && !state.blocked) return;
      state.cancelled = true; state.paused = false; state.generation++;
      activeControllers.slice().forEach(function (c) { try { c.abort(); } catch (e) {} });
      postCancelled(state.currentDone);
    }
  };
  post("ready", { username: getUsername() || "" });
})();
