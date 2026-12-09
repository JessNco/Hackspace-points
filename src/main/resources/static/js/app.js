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

  // Installable PWA: the worker only ever caches static assets (see /sw.js).
  if ('serviceWorker' in navigator) {
    window.addEventListener('load', function () {
      navigator.serviceWorker.register('/sw.js', { scope: '/' }).catch(function () { /* optional */ });
    });
  }
})();
