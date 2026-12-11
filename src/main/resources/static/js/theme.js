// Theme: "auto" follows the OS (prefers-color-scheme); "light"/"dark" are per-device overrides.
// Loaded in <head> so the saved choice applies before first paint.
// htmx boosting swaps <body>, replacing the toggle button: so the click is delegated on document and the
// label is re-applied after every swap.
(function () {
  var KEY = 'hp-theme', order = ['auto', 'light', 'dark'];
  // icon + word; the word is hidden on narrow screens (CSS .theme-word), aria-label keeps the name for readers
  var icons = { auto: '🌓', light: '☀️', dark: '🌙' }, words = { auto: 'Auto', light: 'Light', dark: 'Dark' };
  function get() { try { return localStorage.getItem(KEY) || 'auto'; } catch (e) { return 'auto'; } }
  function apply(t) {
    if (t === 'auto') document.documentElement.removeAttribute('data-theme');
    else document.documentElement.setAttribute('data-theme', t);
    var b = document.getElementById('theme-toggle');
    if (b) {
      var word = document.createElement('span');
      word.className = 'theme-word';
      word.textContent = ' ' + words[t];
      b.replaceChildren(document.createTextNode(icons[t]), word);
      b.title = 'Theme: ' + t + ' (click to change)';
      b.setAttribute('aria-label', 'Theme: ' + words[t]);
    }
  }
  apply(get());
  document.addEventListener('DOMContentLoaded', function () { apply(get()); });
  document.addEventListener('htmx:afterSettle', function () { apply(get()); });
  document.addEventListener('click', function (e) {
    if (!e.target.closest || !e.target.closest('#theme-toggle')) return;
    var next = order[(order.indexOf(get()) + 1) % order.length];
    try { localStorage.setItem(KEY, next); } catch (err) { }
    apply(next);
  });
})();
