(function () {
  'use strict';

  const pending = new Map();
  let sequence = 0;

  function nativeBridge() {
    if (!window.__AppsNative) {
      throw new Error('应用管理桥未就绪');
    }
    return window.__AppsNative;
  }

  function request(method, value) {
    return new Promise((resolve, reject) => {
      let native;
      try {
        native = nativeBridge();
      } catch (error) {
        reject(error);
        return;
      }

      const id = 'apps_' + Date.now().toString(36) + '_' + (++sequence).toString(36);
      pending.set(id, { resolve, reject });
      try {
        if (method === 'list') native.list(id);
        else if (method === 'install') native.install(id, String(value || ''));
        else if (method === 'uninstall') native.uninstall(id, String(value || ''));
        else if (method === 'stop') native.stop(id, String(value || ''));
        else if (method === 'reorder') native.reorder(id, String(value || '[]'));
        else throw new Error('未知操作: ' + method);
      } catch (error) {
        pending.delete(id);
        reject(error);
      }
    });
  }

  window.__appsBridgeResolve = function (id, result) {
    const task = pending.get(String(id));
    if (!task) return;
    pending.delete(String(id));
    if (result && result.ok) task.resolve(result);
    else task.reject(new Error(result && result.error ? String(result.error) : '操作失败'));
  };

  window.apps = Object.freeze({
    list: () => request('list'),
    install: path => request('install', path),
    uninstall: id => request('uninstall', id),
    stop: id => request('stop', id),
    reorder: ids => request('reorder', JSON.stringify(Array.isArray(ids) ? ids : [])),
    toast: message => nativeBridge().toast(String(message || '')),
    chooseInstall: () => nativeBridge().chooseInstall(),
    open: id => nativeBridge().open(String(id || ''))
  });
})();
