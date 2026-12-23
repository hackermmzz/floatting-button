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
  const moveUpButton = document.getElementById('action-move-up');
  const moveDownButton = document.getElementById('action-move-down');
  const uninstallButton = document.getElementById('action-uninstall');
  const cancelButton = document.getElementById('action-cancel');

  let messageTimer = 0;
  let currentActionApp = null;
  let listedApps = [];
  let loadInFlight = null;
  let lastFocusRefresh = 0;
  let marqueeTimer = 0;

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

  function appIndex(appId) {
    return listedApps.findIndex(app => app.id === appId);
  }

  function refreshMoveButtons(app) {
    const index = app ? appIndex(app.id) : -1;
    moveUpButton.disabled = index <= 0;
    moveDownButton.disabled = index < 0 || index >= listedApps.length - 1;
  }

  function openActions(app) {
    currentActionApp = app;
    const running = Boolean(app.running);
    actionName.textContent = safeName(app.name);
    actionState.textContent = running
      ? '正在运行 · 长按拖动可排序'
      : '当前未运行 · 长按拖动可排序';
    iconInto(actionIcon, app);
    refreshMoveButtons(app);
    stopButton.disabled = !running;
    setActionLabel(stopButton, running ? '强制停止运行' : '应用未运行', running ? '停止' : '未运行');
    uninstallButton.disabled = false;
    uninstallButton.dataset.confirm = '';
    uninstallButton.classList.remove('confirm');
    setActionLabel(uninstallButton, '卸载应用', '卸载');
    backdrop.hidden = false;
    cancelButton.focus();
  }

  function setupMarquee(nameEl, text) {
    nameEl.dataset.name = text;
    nameEl.classList.remove('marquee');
    const inner = document.createElement('span');
    inner.className = 'app-name-inner';
    inner.textContent = text;
    nameEl.replaceChildren(inner);
    requestAnimationFrame(() => {
      requestAnimationFrame(() => {
        if (!nameEl.isConnected || inner.scrollWidth <= nameEl.clientWidth + 1) return;
        nameEl.classList.add('marquee');
        const copy = inner.cloneNode(true);
        copy.setAttribute('aria-hidden', 'true');
        const track = document.createElement('span');
        track.className = 'app-name-track';
        track.append(inner, copy);
        nameEl.replaceChildren(track);
        const distance = inner.scrollWidth + 24;
        track.style.setProperty('--marquee-distance', distance + 'px');
        track.style.setProperty('--marquee-duration', Math.max(5, distance / 24) + 's');
      });
    });
  }

  function scheduleMarquees() {
    clearTimeout(marqueeTimer);
    marqueeTimer = setTimeout(() => {
      grid.querySelectorAll('.app-name').forEach(nameEl => {
        setupMarquee(nameEl, nameEl.dataset.name || nameEl.textContent || '');
      });
    }, 40);
  }

  function currentGridIds() {
    return Array.from(grid.querySelectorAll('.app-tile')).map(tile => tile.dataset.appId);
  }

  async function persistOrder(ids) {
    const result = await window.apps.reorder(ids);
    render(result.apps);
    return result.apps;
  }

  function attachTileGestures(tile, app) {
    let timer = 0;
    let armed = false;
    let dragging = false;
    let suppressClick = false;
    let startX = 0;
    let startY = 0;

    const clearTimer = () => {
      clearTimeout(timer);
      timer = 0;
      tile.classList.remove('long-pressing');
    };

    const finishLift = () => {
      tile.classList.remove('lifting');
      tile.style.touchAction = '';
      tile.style.pointerEvents = '';
      armed = false;
      dragging = false;
    };

    tile.addEventListener('pointerdown', event => {
      if (event.button != null && event.button !== 0) return;
      armed = false;
      dragging = false;
      suppressClick = false;
      startX = event.clientX;
      startY = event.clientY;
      tile.classList.add('long-pressing');
      try { tile.setPointerCapture(event.pointerId); } catch (error) {}
      timer = setTimeout(() => {
        timer = 0;
        armed = true;
        suppressClick = true;
        tile.classList.remove('long-pressing');
        tile.classList.add('lifting');
        tile.style.touchAction = 'none';
        if (navigator.vibrate) navigator.vibrate(24);
      }, 600);
    });

    tile.addEventListener('pointermove', event => {
      const distance = Math.hypot(event.clientX - startX, event.clientY - startY);
      if (!armed) {
        if (distance > 10) clearTimer();
        return;
      }
      if (distance <= 10) return;
      dragging = true;
      tile.style.pointerEvents = 'none';
      const over = document.elementFromPoint(event.clientX, event.clientY);
      tile.style.pointerEvents = '';
      const target = over && over.closest && over.closest('#app-grid > .app-tile');
      if (!target || target === tile) return;
      const tiles = Array.from(grid.querySelectorAll('.app-tile'));
      const from = tiles.indexOf(tile);
      const to = tiles.indexOf(target);
      if (from < 0 || to < 0 || from === to) return;
      if (from < to) grid.insertBefore(tile, target.nextSibling);
      else grid.insertBefore(tile, target);
    });

    const endGesture = async event => {
      clearTimer();
      const wasDragging = dragging;
      const wasArmed = armed;
      finishLift();
      try { tile.releasePointerCapture(event.pointerId); } catch (error) {}
      if (wasDragging) {
        suppressClick = true;
        const ids = currentGridIds();
        const unchanged = ids.length === listedApps.length
          && ids.every((id, index) => listedApps[index] && listedApps[index].id === id);
        if (unchanged) return;
        try {
          await persistOrder(ids);
        } catch (error) {
          render(listedApps);
          showToast(error.message || String(error), true);
        }
        return;
      }
      if (wasArmed) openActions(app);
    };

    tile.addEventListener('pointerup', endGesture);
    tile.addEventListener('pointercancel', event => {
      clearTimer();
      const wasDragging = dragging;
      finishLift();
      try { tile.releasePointerCapture(event.pointerId); } catch (error) {}
      if (wasDragging) render(listedApps);
    });
    tile.addEventListener('contextmenu', event => {
      event.preventDefault();
      clearTimer();
      finishLift();
      suppressClick = true;
      openActions(app);
    });
    tile.addEventListener('click', event => {
      if (suppressClick) {
        event.preventDefault();
        suppressClick = false;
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
    listedApps = Array.isArray(apps) ? apps.slice() : [];

    listedApps.forEach(app => {
      const tile = template.content.firstElementChild.cloneNode(true);
      const name = safeName(app.name);
      const image = tile.querySelector('.app-icon');
      const fallback = tile.querySelector('.icon-fallback');
      const runningDot = tile.querySelector('.running-dot');
      const nameEl = tile.querySelector('.app-name');

      tile.dataset.appId = app.id;
      nameEl.dataset.name = name;
      setupMarquee(nameEl, name);
      tile.setAttribute('aria-label', `打开 ${name}；长按拖动排序或打开菜单`);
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
      attachTileGestures(tile, app);
      grid.appendChild(tile);
    });
    if (currentActionApp) {
      const still = listedApps.find(app => app.id === currentActionApp.id);
      currentActionApp = still || null;
      if (currentActionApp) refreshMoveButtons(currentActionApp);
      else closeActions();
    }
    scheduleMarquees();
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

  async function moveCurrent(delta) {
    if (!currentActionApp) return;
    const ids = listedApps.map(app => app.id);
    const index = ids.indexOf(currentActionApp.id);
    const next = index + delta;
    if (index < 0 || next < 0 || next >= ids.length) return;
    const swapped = ids[index];
    ids[index] = ids[next];
    ids[next] = swapped;
    const appId = currentActionApp.id;
    try {
      const apps = await persistOrder(ids);
      const updated = apps.find(app => app.id === appId);
      if (updated) openActions(updated);
    } catch (error) {
      showToast(error.message || String(error), true);
    }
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

  moveUpButton.addEventListener('click', () => moveCurrent(-1));
  moveDownButton.addEventListener('click', () => moveCurrent(1));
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

  window.addEventListener('resize', scheduleMarquees);
  loadApps(true);
})();
