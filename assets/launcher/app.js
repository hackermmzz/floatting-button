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
  const appArea = document.querySelector('.app-area');

  let messageTimer = 0;
  let currentActionApp = null;
  let listedApps = [];
  let loadInFlight = null;
  let lastFocusRefresh = 0;
  let marqueeTimer = 0;
  let suppressClick = false;
  let dragSession = null;
  let holdTimer = 0;
  const HOLD_MS = 420;
  const HOLD_SLOP = 18;
  const USE_TOUCH = 'ontouchstart' in window;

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
    actionState.textContent = running
      ? '正在运行 · 长按拖动可排序'
      : '当前未运行 · 长按拖动可排序';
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

  async function persistOrder(ids) {
    const result = await window.apps.reorder(ids);
    render(result.apps);
    return result.apps;
  }

  function eventPoint(event) {
    if (event.touches && event.touches.length) {
      return { x: event.touches[0].clientX, y: event.touches[0].clientY };
    }
    if (event.changedTouches && event.changedTouches.length) {
      return { x: event.changedTouches[0].clientX, y: event.changedTouches[0].clientY };
    }
    return { x: event.clientX, y: event.clientY };
  }

  function clearHoldTimer() {
    clearTimeout(holdTimer);
    holdTimer = 0;
  }

  function abortHold() {
    if (!dragSession || dragSession.lifted) return;
    clearHoldTimer();
    dragSession.tile.classList.remove('long-pressing');
    dragSession = null;
  }

  function placeFloating(x, y) {
    const session = dragSession;
    if (!session) return;
    session.tile.style.left = Math.round(x - session.grabX) + 'px';
    session.tile.style.top = Math.round(y - session.grabY) + 'px';
  }

  function relocatePlaceholder(x, y) {
    const session = dragSession;
    if (!session) return;
    const placeholder = session.placeholder;
    const others = Array.from(grid.children).filter(el => el !== session.tile);
    let nearest = placeholder;
    let best = Infinity;
    others.forEach(el => {
      const rect = el.getBoundingClientRect();
      const dx = x - (rect.left + rect.width / 2);
      const dy = y - (rect.top + rect.height / 2);
      const distance = dx * dx + dy * dy;
      if (distance < best) {
        best = distance;
        nearest = el;
      }
    });
    if (nearest === placeholder) return;
    const children = Array.from(grid.children);
    const from = children.indexOf(placeholder);
    const to = children.indexOf(nearest);
    if (from < 0 || to < 0 || from === to) return;
    if (from < to) grid.insertBefore(placeholder, nearest.nextSibling);
    else grid.insertBefore(placeholder, nearest);
  }

  function liftTile() {
    const session = dragSession;
    if (!session || session.lifted) return;
    const tile = session.tile;
    const rect = tile.getBoundingClientRect();
    session.lifted = true;
    session.grabX = session.startX - rect.left;
    session.grabY = session.startY - rect.top;
    tile.classList.remove('long-pressing');
    const placeholder = document.createElement('div');
    placeholder.className = 'app-placeholder';
    placeholder.style.height = rect.height + 'px';
    placeholder.style.width = rect.width + 'px';
    tile.parentNode.insertBefore(placeholder, tile);
    session.placeholder = placeholder;
    document.body.appendChild(tile);
    document.body.classList.add('reordering');
    if (appArea) appArea.classList.add('no-scroll');
    tile.classList.add('dragging');
    tile.style.width = rect.width + 'px';
    tile.style.height = rect.height + 'px';
    placeFloating(session.startX, session.startY);
    suppressClick = true;
    if (navigator.vibrate) navigator.vibrate(18);
  }

  function idsFromSession(session) {
    const ids = [];
    Array.from(grid.children).forEach(child => {
      if (child === session.placeholder) ids.push(session.tile.dataset.appId);
      else if (child.classList.contains('app-tile') && child.dataset.appId) {
        ids.push(child.dataset.appId);
      }
    });
    if (session.tile.dataset.appId && ids.indexOf(session.tile.dataset.appId) < 0) {
      ids.push(session.tile.dataset.appId);
    }
    return ids;
  }

  async function dropTile() {
    const session = dragSession;
    if (!session) return;
    clearHoldTimer();
    const { tile, app, lifted, moved, placeholder } = session;
    const ids = lifted ? idsFromSession(session) : [];
    tile.classList.remove('long-pressing');
    document.body.classList.remove('reordering');
    if (appArea) appArea.classList.remove('no-scroll');
    dragSession = null;
    if (!lifted) return;
    if (placeholder && placeholder.parentNode) {
      placeholder.parentNode.insertBefore(tile, placeholder);
      placeholder.remove();
    } else if (tile.parentNode !== grid) {
      grid.appendChild(tile);
    }
    tile.classList.remove('dragging');
    tile.style.left = '';
    tile.style.top = '';
    tile.style.width = '';
    tile.style.height = '';
    if (!moved) {
      openActions(app);
      return;
    }
    const unchanged = ids.length === listedApps.length
      && ids.every((id, index) => listedApps[index] && listedApps[index].id === id);
    if (unchanged) {
      scheduleMarquees();
      return;
    }
    try {
      await persistOrder(ids);
    } catch (error) {
      render(listedApps);
      showToast(error.message || String(error), true);
    }
  }

  function onDragMove(event) {
    if (!dragSession) return;
    if (USE_TOUCH && event.type.startsWith('pointer')) return;
    if (!USE_TOUCH && event.type.startsWith('touch')) return;
    const point = eventPoint(event);
    const distance = Math.hypot(point.x - dragSession.startX, point.y - dragSession.startY);
    if (!dragSession.lifted) {
      if (distance > HOLD_SLOP) abortHold();
      return;
    }
    if (event.cancelable) event.preventDefault();
    if (distance > 6) dragSession.moved = true;
    placeFloating(point.x, point.y);
    relocatePlaceholder(point.x, point.y);
  }

  function onDragEnd(event) {
    if (!dragSession) return;
    if (USE_TOUCH && event.type.startsWith('pointer')) return;
    if (!USE_TOUCH && event.type.startsWith('touch')) return;
    if (event && event.cancelable && dragSession.lifted) event.preventDefault();
    dropTile();
  }

  function onDragCancel(event) {
    if (USE_TOUCH && event && event.type.startsWith('pointer')) return;
    if (!dragSession) return;
    if (!dragSession.lifted) {
      abortHold();
      return;
    }
    const tile = dragSession.tile;
    const placeholder = dragSession.placeholder;
    document.body.classList.remove('reordering');
    if (appArea) appArea.classList.remove('no-scroll');
    if (placeholder && placeholder.parentNode) {
      placeholder.parentNode.insertBefore(tile, placeholder);
      placeholder.remove();
    }
    tile.classList.remove('dragging', 'long-pressing');
    tile.style.left = '';
    tile.style.top = '';
    tile.style.width = '';
    tile.style.height = '';
    dragSession = null;
    render(listedApps);
  }

  function startHold(tile, app, event) {
    if (dragSession) return;
    if (event.button != null && event.button !== 0) return;
    const point = eventPoint(event);
    dragSession = {
      tile,
      app,
      startX: point.x,
      startY: point.y,
      grabX: 0,
      grabY: 0,
      lifted: false,
      moved: false,
      placeholder: null
    };
    suppressClick = false;
    tile.classList.add('long-pressing');
    holdTimer = setTimeout(liftTile, HOLD_MS);
  }

  document.addEventListener('touchmove', onDragMove, { passive: false });
  document.addEventListener('touchend', onDragEnd);
  document.addEventListener('touchcancel', onDragCancel);
  document.addEventListener('pointermove', onDragMove);
  document.addEventListener('pointerup', onDragEnd);
  document.addEventListener('pointercancel', onDragCancel);

  function attachTileGestures(tile, app) {
    if (USE_TOUCH) {
      tile.addEventListener('touchstart', event => startHold(tile, app, event), { passive: true });
    } else {
      tile.addEventListener('pointerdown', event => startHold(tile, app, event));
    }
    tile.addEventListener('contextmenu', event => {
      event.preventDefault();
      if (dragSession && dragSession.tile === tile && !dragSession.lifted) abortHold();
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
    tile.addEventListener('keydown', event => {
      if (event.key !== 'Enter' && event.key !== ' ') return;
      event.preventDefault();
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
      tile.setAttribute('aria-label', `打开 ${name}；长按拖动可调整位置`);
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
      if (!currentActionApp) closeActions();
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

  window.addEventListener('resize', scheduleMarquees);
  loadApps(true);
})();
