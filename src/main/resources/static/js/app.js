// Progressive enhancement on top of plain server-rendered pages. Everything works without this file;
// with it (and htmx), links/forms are boosted and lists poll for fresh points.
(function () {
  // CSRF for htmx requests. Boosted POST forms already carry the hidden _csrf field; this also covers
  // hx-post on GET-method forms (no-JS delete fallback) where Thymeleaf adds no hidden field. The token is
  // read from a live form in the body at request time (htmx never swaps <head>, so a <meta> would go stale,
  // and anonymous pages render no token at all so they don't create a session). Spring checks the header
  // first, then the parameter; both carry a valid (masked) token for the same session.
  document.addEventListener('htmx:configRequest', function (e) {
    // XHRs default to Accept: */*, which makes Spring Boot render errors (403/404) as JSON; we swap HTML.
    e.detail.headers['Accept'] = 'text/html';
    if (e.detail.verb === 'get') return;
    var input = document.querySelector('input[name="_csrf"]');
    if (input && input.value) e.detail.headers['X-CSRF-TOKEN'] = input.value;
  });

  // Boosting swaps only <body>. Some pages need a real page load: non-HTML responses (calendar.ics, qr.svg),
  // pages with their own <head> extras (another stylesheet, a kiosk meta refresh) or <body> attributes (class).
  // For a boosted GET whose response is like that, skip the swap and navigate for real. Generic, so new pages
  // need no per-link hx-boost="false" (adding one still saves a request).
  function abs(href) { try { return new URL(href, location.href).href; } catch (err) { return href; } }
  function sheets(doc) {
    return [].map.call(doc.querySelectorAll('link[rel~="stylesheet"][href]'), function (l) { return abs(l.getAttribute('href')); });
  }
  function bodyAttrs(body) {
    return [].filter.call(body.attributes, function (a) { return a.name !== 'hx-boost'; })
      .map(function (a) { return a.name + '=' + a.value; }).sort().join(' ');
  }
  function needsFullLoad(xhr, html) {
    if (!/^text\/html/i.test(xhr.getResponseHeader('Content-Type') || '')) return true;
    var doc = new DOMParser().parseFromString(html, 'text/html');
    var have = sheets(document);
    if (sheets(doc).some(function (h) { return have.indexOf(h) < 0; })) return true;
    if ([].some.call(doc.querySelectorAll('meta[http-equiv="refresh" i]'), function (m) { return !m.closest('noscript'); })) return true;
    return bodyAttrs(doc.body) !== bodyAttrs(document.body);
  }
  document.addEventListener('htmx:beforeSwap', function (e) {
    var d = e.detail;
    if (!d.boosted || !d.requestConfig || d.requestConfig.verb !== 'get' || d.xhr.status >= 400) return;
    if (needsFullLoad(d.xhr, d.serverResponse || '')) {
      d.shouldSwap = false;
      window.location.href = d.xhr.responseURL || d.requestConfig.path;
    }
  });

  // htmx 2 does not swap 4xx/5xx by default. For whole-page (body-target) requests such as boosted links and
  // forms, show the server's error page like a normal navigation would (403 "Not allowed", 404, ...).
  // Polls and other partial targets keep the old content instead of injecting an error page.
  document.addEventListener('htmx:beforeSwap', function (e) {
    var status = e.detail.xhr.status;
    if (status >= 400 && e.detail.target === document.body && e.detail.serverResponse) {
      e.detail.shouldSwap = true;
      e.detail.isError = false;
    }
  });

  // Live updates (htmx SSE extension, sse-connect="/events"): fragments re-render on events, so the 20 s polls are
  // only a fallback. While the stream is open, let only every third poll of an element through (about once a
  // minute). After the stream comes back from an error, fire hp:resync so the fragments catch up on anything
  // missed meanwhile (hx-trigger="... hp:resync from:body").
  var live = false, broken = false;
  document.addEventListener('htmx:sseOpen', function () {
    live = true;
    if (broken) {
      broken = false;
      htmx.trigger(document.body, 'hp:resync');
    }
  });
  document.addEventListener('htmx:sseError', function () { live = false; broken = true; });
  document.addEventListener('htmx:sseClose', function () { live = false; });
  document.addEventListener('htmx:confirm', function (e) {
    // polls are the GETs htmx makes without a triggering event from an element with an "every" trigger
    // (htmx.ajax() and other programmatic requests have no triggering event either: never drop those)
    var el = e.detail.elt;
    if (e.detail.triggeringEvent || e.detail.verb !== 'get' || !el || !el.getAttribute
        || !/(^|,)\s*every\s/.test(el.getAttribute('hx-trigger') || '')) return;
    el.__hpPolls = (el.__hpPolls || 0) + 1;
    if (live && el.__hpPolls % 3 !== 0) e.preventDefault();
  });

  // Installable PWA: the worker only ever caches static assets (see /sw.js).
  if ('serviceWorker' in navigator) {
    window.addEventListener('load', function () {
      navigator.serviceWorker.register('/sw.js', { scope: '/' }).catch(function () { /* optional */ });
    });
  }
})();
