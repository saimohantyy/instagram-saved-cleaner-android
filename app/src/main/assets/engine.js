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
  var state = { running: false, paused: false, cancelled: false, generation: 0 };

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
    return pageToken([/"viewer":\{[^}]*"username":"([^"]+)"/,
      /"username":"([^"]+)","is_private":(?:false|true),"is_verified":[^}]*"profile_pic_url"/]);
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

  async function fetchSavedFeed(maxId) {
    var url = "/api/v1/feed/saved/posts/?count=120" + (maxId ? "&max_id=" + encodeURIComponent(maxId) : "");
    var res = await fetch(url, { headers: headers(), credentials: "include" });
    if (res.status === 401 || res.status === 403) throw new Error("Not logged in. Log in to Instagram in the Instagram tab first.");
    if (res.status === 429) throw new Error("429 Rate Limit");
    if (!res.ok) throw new Error("Instagram returned HTTP " + res.status + " loading saved posts.");
    return res.json();
  }

  async function fetchCollectionMedia(collectionId, maxId) {
    if (!collectionId) throw new Error("No collection selected.");
    if (collectionId === "ALL_MEDIA_AUTO_COLLECTION") {
      var feed = await fetchSavedFeed(maxId);
      return { items: extractItems(feed), next_max_id: feed.next_max_id || null, more_available: !!feed.more_available };
    }
    var fbDtsg = getFbDtsg();
    if (!fbDtsg) throw new Error("Missing page token. Reload the Instagram tab.");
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
    var res = await fetch("/api/graphql", {
      method: "POST", credentials: "include", body: body.toString(),
      headers: headers({ "Content-Type": "application/x-www-form-urlencoded", "X-Instagram-AJAX": "1", "X-FB-LSD": getLsd() || "", "X-FB-Friendly-Name": "PolarisSavedCollectionPageWWWQuery" })
    });
    if (res.status === 429) throw new Error("429 Rate Limit");
    var text = await res.text(); var json;
    try { json = JSON.parse(text); } catch (e) { throw new Error("HTTP " + res.status + " loading collection posts"); }
    var media = json.data && json.data.fetch__MediaCollection && json.data.fetch__MediaCollection.media;
    if (!res.ok || json.errors || !media) throw new Error("Collection feed failed: HTTP " + res.status + " " + text.slice(0, 160));
    return {
      items: (media.edges || []).map(function (e) { return e.node; }).filter(Boolean),
      next_max_id: media.page_info && media.page_info.has_next_page ? media.page_info.end_cursor : null,
      more_available: !!(media.page_info && media.page_info.has_next_page)
    };
  }

  async function unsavePost(mediaId) {
    var rawId = mediaId ? String(mediaId).split("_")[0] : mediaId;
    var fbDtsg = getFbDtsg(); var actorId = getActorId();
    if (!fbDtsg || !actorId) {
      window.__lastUnsaveError = "missing page token (fb_dtsg " + (fbDtsg ? "ok" : "MISSING") + ", actor_id " + (actorId ? "ok" : "MISSING") + ") - reload the Instagram tab";
      return false;
    }
    var body = new URLSearchParams({
      fb_dtsg: fbDtsg, lsd: getLsd() || "", fb_api_caller_class: "RelayModern",
      fb_api_req_friendly_name: "PolarisAPIUnsavePostMutation", server_timestamps: "true",
      variables: JSON.stringify({ input: { media_id: rawId, actor_id: actorId, client_mutation_id: String(++clientMutationId) } }),
      doc_id: UNSAVE_DOC_ID
    });
    var controller = new AbortController();
    var timeoutId = setTimeout(function () { controller.abort(); }, 15000);
    try {
      var res = await fetch("/api/graphql", {
        method: "POST", credentials: "include", body: body.toString(), signal: controller.signal,
        headers: headers({ "Content-Type": "application/x-www-form-urlencoded", "X-Instagram-AJAX": "1", "X-FB-LSD": getLsd() || "", "X-FB-Friendly-Name": "PolarisAPIUnsavePostMutation" })
      });
      if (res.status === 429) throw new Error("429 Rate Limit");
      var text = await res.text();
      if (!res.ok || /"errors"/.test(text)) {
        window.__lastUnsaveError = "HTTP " + res.status + " at /api/graphql " + text.slice(0, 200);
        return false;
      }
      return true;
    } catch (err) {
      if (err.name === "AbortError") { window.__lastUnsaveError = "request timed out after 15 seconds"; return false; }
      throw err;
    } finally { clearTimeout(timeoutId); }
  }

  async function waitWhilePaused(gen) {
    while (state.paused && !state.cancelled && gen === state.generation) await sleep(400);
  }
  async function rateLimitWait(gen) {
    for (var s = 60; s > 0; s--) {
      if (state.cancelled || gen !== state.generation) return;
      post("status", { text: "Instagram rate limit (429). Pausing " + s + "s to safeguard your account..." });
      await sleep(1000);
    }
  }

  // Shared unsave loop for a fixed id list (Visual) - mirrors extension logic.
  async function unsaveIds(ids, speed, gen, done) {
    var failures = 0;
    for (var i = 0; i < ids.length; i++) {
      if (state.cancelled || gen !== state.generation) return { done: done, cancelled: true };
      await waitWhilePaused(gen);
      try {
        var ok = await unsavePost(ids[i]);
        if (ok) { done++; failures = 0; post("progress", { done: done, total: ids.length }); }
        else {
          failures++;
          post("log", { text: "Failed to unsave a post: " + (window.__lastUnsaveError || "unknown error") + ". Retrying next post after a " + Math.round(Math.max(speed, 3000) / 1000) + "s backoff (failure " + failures + "/5).", level: "error" });
          if (failures >= 5) { post("blocked", { done: done }); return { done: done, blocked: true }; }
          await sleep(Math.max(speed, 3000) + jitter()); continue;
        }
      } catch (err) {
        if (String(err.message).indexOf("429") >= 0) { await rateLimitWait(gen); i--; continue; }
        failures++;
        post("log", { text: "Error: " + err.message, level: "error" });
        if (failures >= 5) { post("blocked", { done: done }); return { done: done, blocked: true }; }
        await sleep(Math.max(speed, 3000) + jitter()); continue;
      }
      if (i < ids.length - 1) await sleep(speed + jitter());
    }
    return { done: done };
  }

  window.ISC = {
    status: function () {
      post("session", { username: getUsername() || "", hasToken: !!getFbDtsg(), actor: !!getActorId() });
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
        try {
          var username = getUsername();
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
        post("collections", { collections: collections, username: getUsername() || "" });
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
      state.running = true; state.paused = false; state.cancelled = false;
      var gen = ++state.generation; var done = 0; var cursor = ""; var emptyStreak = 0;
      post("started", {});
      try {
        while (!state.cancelled && gen === state.generation) {
          await waitWhilePaused(gen);
          var page;
          try { page = await fetchCollectionMedia(collectionId, cursor); }
          catch (err) {
            if (String(err.message).indexOf("429") >= 0) { await rateLimitWait(gen); continue; }
            throw err;
          }
          var ids = page.items.map(function (m) { var media = m.media || m; return String(media.id || media.pk || ""); }).filter(Boolean);
          if (!ids.length) {
            emptyStreak++;
            if (!page.more_available || emptyStreak >= 3) break;
            cursor = page.next_max_id || ""; await sleep(3000); continue;
          }
          emptyStreak = 0;
          var r = await unsaveIds(ids, speed, gen, done);
          done = r.done;
          if (r.cancelled || r.blocked) { state.running = false; post(r.blocked ? "blocked" : "cancelled", { done: done }); return; }
          if (!page.more_available) break;
          // All-posts feed refills from the top as items are removed; custom
          // collections paginate by cursor. Re-fetching page 1 for All posts
          // is what the extension does via max_id persistence + refill.
          cursor = collectionId === "ALL_MEDIA_AUTO_COLLECTION" ? "" : (page.next_max_id || "");
          await sleep(1000);
        }
        state.running = false;
        post(state.cancelled ? "cancelled" : "finished", { done: done });
      } catch (err) {
        state.running = false;
        post("error", { text: err.message, done: done });
      }
    },
    unsaveSelected: async function (idsJson, speed) {
      if (state.running) return;
      var ids = JSON.parse(idsJson);
      state.running = true; state.paused = false; state.cancelled = false;
      var gen = ++state.generation;
      post("started", {});
      var r = await unsaveIds(ids, speed, gen, 0);
      state.running = false;
      if (r.blocked) post("blocked", { done: r.done });
      else post(state.cancelled || r.cancelled ? "cancelled" : "finished", { done: r.done });
    },
    pause: function () { state.paused = true; post("paused", {}); },
    resume: function () { state.paused = false; post("resumed", {}); },
    cancel: function () { state.cancelled = true; state.paused = false; }
  };
  post("ready", { username: getUsername() || "" });
})();
