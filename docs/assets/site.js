(() => {
  'use strict';

  const root = document.documentElement;
  const theme = document.querySelector('.theme');
  const select = theme.querySelector('select');
  const system = matchMedia('(prefers-color-scheme: dark)');
  try {
    const saved = localStorage.getItem('freezerx-theme');
    if (saved === 'light' || saved === 'dark') select.value = saved;
  } catch { /* Default to the system theme. */ }

  function applyTheme() {
    const choice = select.value;
    root.dataset.theme = choice === 'system' ? (system.matches ? 'dark' : 'light') : choice;
    theme.querySelector('use').setAttribute('href', '#' + ({system: 'system', light: 'sun', dark: 'moon'})[choice]);
    theme.title = '网页主题：' + select.selectedOptions[0].textContent;
  }
  select.addEventListener('change', () => {
    applyTheme();
    try { localStorage.setItem('freezerx-theme', select.value); } catch { /* In-memory only. */ }
  });
  system.addEventListener('change', applyTheme);
  applyTheme();
  theme.hidden = false;

  const menu = document.querySelector('.menu');
  const nav = document.querySelector('#nav');
  function setMenu(open) {
    if (menu.getAttribute('aria-expanded') === String(open)) return;
    menu.setAttribute('aria-expanded', String(open));
    menu.querySelector('path').setAttribute('d', open ? 'm6 6 12 12M6 18 18 6' : 'M3 8h18M3 16h18');
  }
  // Older browsers keep the plain row of links.
  if (CSS.supports('selector(:has(*))')) menu.hidden = false;
  menu.addEventListener('click', () => {
    const open = menu.getAttribute('aria-expanded') !== 'true';
    setMenu(open);
    if (open) nav.querySelector('a').focus({preventScroll: true});
  });
  document.addEventListener('click', event => {
    if (!menu.contains(event.target)) setMenu(false);
  });
  document.addEventListener('focusin', event => {
    if (!nav.contains(event.target) && !menu.contains(event.target)) setMenu(false);
  });
  document.addEventListener('keydown', event => {
    if (event.key === 'Escape' && menu.getAttribute('aria-expanded') === 'true') {
      setMenu(false);
      menu.focus();
    }
  });

  // Keep the static APK links usable offline or if the app's update feed is unavailable.
  if (location.protocol === 'https:' || location.protocol === 'http:') {
    fetch('version.json', {cache: 'no-cache'})
      .then(response => response.ok ? response.json() : null)
      .then(release => {
        if (!release || !/^\d+\.\d+\.\d+$/.test(release.versionName)) return;
        const version = 'v' + release.versionName;
        const directUrl = `https://freezerx.liancan.top/downloads/FreezerX-${version}-release.apk`;
        const ghUrl = `https://github.com/yunyu614/FreezerX/releases/download/${version}/FreezerX-${version}-release.apk`;
        const targetUrl = (release.downloadUrl === directUrl || release.downloadUrl === ghUrl) ? release.downloadUrl : directUrl;
        document.querySelectorAll('[data-apk]').forEach(link => { link.href = targetUrl; });
        document.querySelectorAll('[data-version]').forEach(label => { label.textContent = version; });
      })
      .catch(() => {});
  }

  const dialog = document.querySelector('#viewer');
  if (typeof dialog.showModal !== 'function') return;

  // Each unique full-resolution capture is already linked in the page.
  const names = ['运行中枢', '能效中心', '应用托管', '偏好设置', '首次授权'];
  const sources = names.map((_, i) => document.querySelector(`[data-shot="${i}"]`).href);
  const image = dialog.querySelector('.full-shot');
  let index = 0;
  function show(i) {
    index = (i + names.length) % names.length;
    image.src = sources[index];
    image.alt = names[index] + '实机截图';
    dialog.querySelector('.original').href = image.src;
    dialog.querySelector('#caption').textContent = names[index];
    dialog.querySelector('.counter').textContent = `${index + 1} / ${names.length}`;
  }
  document.querySelectorAll('[data-shot]').forEach(link => {
    link.addEventListener('click', event => {
      if (event.ctrlKey || event.metaKey || event.shiftKey || event.altKey) return;
      event.preventDefault();
      show(Number(link.dataset.shot));
      dialog.showModal();
    });
  });
  dialog.querySelector('.close').addEventListener('click', () => dialog.close());
  dialog.querySelector('.prev').addEventListener('click', () => show(index - 1));
  dialog.querySelector('.next').addEventListener('click', () => show(index + 1));
  dialog.addEventListener('click', event => {
    if (event.target === dialog) dialog.close();
  });
  dialog.addEventListener('keydown', event => {
    if (event.key === 'ArrowLeft') show(index - 1);
    if (event.key === 'ArrowRight') show(index + 1);
  });
  let start;
  image.addEventListener('touchstart', event => {
    start = event.touches.length === 1 ? event.touches[0] : null;
  }, {passive: true});
  image.addEventListener('touchend', event => {
    if (!start || window.visualViewport?.scale > 1) return;
    const dx = event.changedTouches[0].clientX - start.clientX;
    const dy = event.changedTouches[0].clientY - start.clientY;
    if (Math.abs(dx) > Math.max(45, Math.abs(dy) * 1.5)) show(index - Math.sign(dx));
    start = null;
  });
})();
