(function () {
  'use strict';

  const grid = document.getElementById('app-grid');
  const loading = document.getElementById('loading');
  const installButton = document.getElementById('install');
  const message = document.getElementById('message');
  const template = document.getElementById('app-card-template');
  const backdrop = document.getElementById('action-backdrop');
  const actionIcon = document.getElementById('action-icon');
  const actionName = document.getElementById('action-name');
  const actionState = document.getElementById('action-state');
  const stopButton = document.getElementById('action-stop');
  const uninstallButton = document.getElementById('action-uninstall');
  const cancelButton = document.getElementById('action-cancel');

  let messageTimer = 0;
  let currentActionApp = null;
  let loadInFlight = null;
  let lastFocusRefresh = 0;

  (function applyIconSize() {
    const raw = Number(new URLSearchParams(location.search).get('icon'));
    const size = Number.isFinite(raw) ? Math.min(88, Math.max(36, Math.round(raw))) : 58;
    const root = document.documentElement;
    root.style.setProperty('--icon-size', size + 'px');
    root.style.setProperty('--tile-min', (size + 28) + 'px');
    root.style.setProperty('--icon-radius', Math.max(10, Math.round(size * 0.29)) + 'px');
    root.style.setProperty('--icon-font', Math.max(12, Math.round(size * 0.4)) + 'px');
    root.style.setProperty('--dot-size', Math.max(9, Math.round(size * 0.22)) + 'px');
  })();

  function showMessage(text, isError) {
    clearTimeout(messageTimer);
    message.textContent = text;
    message.classList.toggle('error', Boolean(isError));
    message.hidden = false;
    messageTimer = setTimeout(() => { message.hidden = true; }, isError ? 6500 : 3500);
  }

  function showToast(text, isError) {
    try {
      window.apps.toast(String(text || ''));
    } catch (error) {
      console.warn('toast unavailable', error, text, isError);
    }
  }

  function setActionLabel(button, fullLabel, shortLabel) {
    button.textContent = fullLabel;
    button.dataset.shortLabel = shortLabel || fullLabel;
  }

  function safeName(value) {
    const text = String(value || '').trim();
    return text || '未命名应用';
  }

  function iconInto(container, app) {
    container.replaceChildren();
    const name = safeName(app.name);
    if (typeof app.icon === 'string' && app.icon.startsWith('data:')) {
      const image = new Image();
      image.alt = '';
      image.src = app.icon;
      image.addEventListener('error', () => {
        container.textContent = Array.from(name)[0] || 'A';
      }, { once: true });
      container.appendChild(image);
    } else {
      container.textContent = Array.from(name)[0] || 'A';
    }
  }

  function closeActions() {
    backdrop.hidden = true;
    currentActionApp = null;
    stopButton.disabled = false;
    uninstallButton.disabled = false;
    uninstallButton.dataset.confirm = '';
    uninstallButton.classList.remove('confirm');
    setActionLabel(uninstallButton, '卸载应用', '卸载');
  }

  function openActions(app) {
    currentActionApp = app;
    const running = Boolean(app.running);
    actionName.textContent = safeName(app.name);
    actionState.textContent = running ? '正在运行 · 长按菜单' : '当前未运行 · 长按菜单';
    iconInto(actionIcon, app);
    stopButton.disabled = !running;
    setActionLabel(stopButton, running ? '强制停止运行' : '应用未运行', running ? '停止' : '未运行');
    uninstallButton.disabled = false;
    uninstallButton.dataset.confirm = '';
    uninstallButton.classList.remove('confirm');
    setActionLabel(uninstallButton, '卸载应用', '卸载');
    backdrop.hidden = false;
    cancelButton.focus();
  }

  function attachLongPress(tile, app) {
    let timer = 0;
    let longPressed = false;
    let startX = 0;
    let startY = 0;

    const clear = () => {
      clearTimeout(timer);
      timer = 0;
      tile.classList.remove('long-pressing');
    };

    tile.addEventListener('pointerdown', event => {
      if (event.button != null && event.button !== 0) return;
      longPressed = false;
      startX = event.clientX;
      startY = event.clientY;
      tile.classList.add('long-pressing');
      timer = setTimeout(() => {
        timer = 0;
        longPressed = true;
        tile.classList.remove('long-pressing');
        if (navigator.vibrate) navigator.vibrate(24);
        openActions(app);
      }, 600);
    });

    tile.addEventListener('pointermove', event => {
      if (Math.hypot(event.clientX - startX, event.clientY - startY) > 10) clear();
    });
    tile.addEventListener('pointerup', clear);
    tile.addEventListener('pointercancel', clear);
    tile.addEventListener('pointerleave', clear);
    tile.addEventListener('contextmenu', event => {
      event.preventDefault();
      clear();
      longPressed = true;
      openActions(app);
    });
    tile.addEventListener('click', event => {
      if (longPressed) {
        event.preventDefault();
        longPressed = false;
        return;
      }
      try {
        window.apps.open(app.id);
      } catch (error) {
        showMessage(error.message || String(error), true);
      }
    });
  }

  function render(apps) {
    grid.replaceChildren();
    const list = Array.isArray(apps) ? apps : [];

    list.forEach(app => {
      const tile = template.content.firstElementChild.cloneNode(true);
      const name = safeName(app.name);
      const image = tile.querySelector('.app-icon');
      const fallback = tile.querySelector('.icon-fallback');
      const runningDot = tile.querySelector('.running-dot');

      tile.querySelector('.app-name').textContent = name;
      tile.setAttribute('aria-label', `打开 ${name}；长按管理`);
      fallback.textContent = Array.from(name)[0] || 'A';
      if (typeof app.icon === 'string' && app.icon.startsWith('data:')) {
        image.src = app.icon;
        image.hidden = false;
        fallback.hidden = true;
        image.addEventListener('error', () => {
          image.hidden = true;
          fallback.hidden = false;
        }, { once: true });
      }

      runningDot.hidden = !app.running;
      attachLongPress(tile, app);
      grid.appendChild(tile);
    });
  }

  async function loadApps(showLoader) {
    if (loadInFlight) return loadInFlight;
    loadInFlight = (async () => {
      if (showLoader) loading.hidden = false;
      try {
        const result = await window.apps.list();
        render(result.apps);
      } catch (error) {
        render([]);
        showMessage(error.message || String(error), true);
      } finally {
        loading.hidden = true;
        loadInFlight = null;
      }
    })();
    return loadInFlight;
  }

  installButton.addEventListener('click', () => {
    try {
      window.apps.chooseInstall();
    } catch (error) {
      showMessage(error.message || String(error), true);
    }
  });

  stopButton.addEventListener('click', async () => {
    if (!currentActionApp) return;
    const app = currentActionApp;
    closeActions();
    try {
      await window.apps.stop(app.id);
      showToast(`已停止 ${safeName(app.name)}`, false);
      await loadApps(false);
    } catch (error) {
      showToast(error.message || String(error), true);
    }
  });

  uninstallButton.addEventListener('click', async () => {
    if (!currentActionApp) return;
    if (uninstallButton.dataset.confirm !== 'yes') {
      uninstallButton.dataset.confirm = 'yes';
      uninstallButton.classList.add('confirm');
      showToast('再次点击确认卸载；只删除悬浮球内的安装副本', false);
      return;
    }
    const app = currentActionApp;
    closeActions();
    try {
      await window.apps.uninstall(app.id);
      showToast(`已卸载 ${safeName(app.name)}`, false);
      await loadApps(false);
    } catch (error) {
      showToast(error.message || String(error), true);
    }
  });

  cancelButton.addEventListener('click', closeActions);
  backdrop.addEventListener('click', event => {
    if (event.target === backdrop) closeActions();
  });
  document.addEventListener('keydown', event => {
    if (event.key === 'Escape' && !backdrop.hidden) closeActions();
  });

  function refreshAfterPicker() {
    const now = Date.now();
    if (now - lastFocusRefresh < 500) return;
    lastFocusRefresh = now;
    loadApps(false);
  }
  window.addEventListener('focus', refreshAfterPicker);
  window.addEventListener('pageshow', refreshAfterPicker);
  document.addEventListener('visibilitychange', () => {
    if (!document.hidden) refreshAfterPicker();
  });

  loadApps(true);
})();
