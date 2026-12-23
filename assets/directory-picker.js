(() => {
  'use strict';
  const port = window.__FloatingNativePort;
  if (window !== window.top || !port) return;

  const batchSize = 4;
  let pending;

  function isDirectoryInput(input) {
    return input instanceof HTMLInputElement && input.ownerDocument === document
      && input.type === 'file' && input.hasAttribute('webkitdirectory');
  }

  function isCurrent(request) {
    return pending === request && isDirectoryInput(request.input)
      && (!request.wasConnected || request.input.isConnected);
  }

  function send(message) {
    port.postMessage(JSON.stringify(message));
  }

  function release(request) {
    const token = request.token;
    request.token = null;
    if (token) send({ action: 'releaseDirectory', value: token });
  }

  function fail(input, error) {
    input.dispatchEvent(new CustomEvent('directorypickererror', { bubbles: true, detail: error }));
    input.dispatchEvent(new Event('cancel', { bubbles: true }));
  }

  function pick(input) {
    if (pending) return;
    const request = {
      id: crypto.randomUUID(),
      input,
      wasConnected: input.isConnected,
      controller: new AbortController()
    };
    pending = request;
    try {
      send({ action: 'pickDirectory', id: request.id });
    } catch (error) {
      pending = null;
      fail(input, error.message);
    }
  }

  async function makeFile(entry, signal) {
    const url = new URL(entry.url, location.origin);
    const name = entry.path.slice(entry.path.lastIndexOf('/') + 1);
    if (!name || url.origin !== location.origin) throw new Error('无法读取所选文件');
    const response = await fetch(url, { signal, cache: 'no-store', redirect: 'error' });
    if (!response.ok) throw new Error('无法读取文件 ' + name);
    const data = await response.blob();
    return new File([data], name, { type: entry.type || data.type, lastModified: entry.lastModified });
  }

  port.addEventListener('message', async event => {
    let reply;
    try {
      reply = JSON.parse(event.data);
    } catch {
      return;
    }
    if (reply?.action !== 'directoryResult') return;
    const request = pending;
    const token = reply.selection?.token;
    if (!request || request.id !== reply.id) {
      if (token) send({ action: 'releaseDirectory', value: token });
      return;
    }

    request.token = token;
    const input = request.input;
    try {
      if (!isCurrent(request)) return;
      if (reply.error) throw new Error(reply.error);
      if (!reply.selection) {
        input.dispatchEvent(new Event('cancel', { bubbles: true }));
        return;
      }

      const entries = reply.selection.files;
      const transfer = new DataTransfer();
      for (let start = 0; start < entries.length; start += batchSize) {
        const batch = entries.slice(start, start + batchSize);
        const files = await Promise.all(batch.map(entry => makeFile(entry, request.controller.signal)));
        if (!isCurrent(request)) return;
        for (const file of files) transfer.items.add(file);
      }
      input.files = transfer.files;
      for (let i = 0; i < input.files.length; i++) {
        Object.defineProperty(input.files[i], 'webkitRelativePath', {
          value: entries[i].path, configurable: true, enumerable: true
        });
      }
      input.dispatchEvent(new Event('input', { bubbles: true, composed: true }));
      input.dispatchEvent(new Event('change', { bubbles: true }));
    } catch (error) {
      if (isCurrent(request)) fail(input, error.message);
    } finally {
      if (pending === request) pending = null;
      request.controller.abort();
      release(request);
    }
  });

  function onClick(event) {
    if (event.defaultPrevented) return;
    const input = event.composedPath().find(isDirectoryInput);
    if (!input || input.matches(':disabled')) return;
    event.preventDefault();
    if (navigator.userActivation?.isActive ?? event.isTrusted) pick(input);
  }

  window.addEventListener('click', onClick, true);
  window.addEventListener('pagehide', () => {
    const request = pending;
    if (!request) return;
    pending = null;
    request.controller.abort();
    release(request);
  });

  const inputPrototype = HTMLInputElement.prototype;
  const nativeClick = inputPrototype.click;
  inputPrototype.click = function () {
    // A file input created in script can be clicked before it is attached to the page.
    const detachedDirectoryInput = isDirectoryInput(this) && !this.isConnected;
    if (detachedDirectoryInput) this.addEventListener('click', onClick, true);
    try {
      return nativeClick.call(this);
    } finally {
      if (detachedDirectoryInput) this.removeEventListener('click', onClick, true);
    }
  };

  const nativeShowPicker = inputPrototype.showPicker;
  if (nativeShowPicker) {
    inputPrototype.showPicker = function () {
      if (!isDirectoryInput(this)) return nativeShowPicker.call(this);
      if (this.matches(':disabled')) throw new DOMException('文件输入框已禁用', 'InvalidStateError');
      if (!navigator.userActivation?.isActive) {
        throw new DOMException('请选择文件夹', 'NotAllowedError');
      }
      pick(this);
    };
  }
})();
