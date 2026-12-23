(() => {
  const pending = new Map();
  let sequence = 0;

  const nextId = () => {
    sequence += 1;
    return `r_${Date.now().toString(36)}_${sequence.toString(36)}`;
  };

  const complete = (id, result) => {
    const job = pending.get(id);
    if (!job) return;
    pending.delete(id);
    if (result && result.error) {
      const error = new Error(result.error);
      error.result = result;
      job.reject(error);
      return;
    }
    job.resolve(result);
  };

  Object.defineProperty(window, '__rootBridgeResolve', {
    value: complete,
    writable: false,
    configurable: false
  });

  const api = Object.freeze({
    exec(command) {
      if (typeof command !== 'string' || command.length === 0) {
        return Promise.reject(new TypeError('command must be a non-empty string'));
      }
      if (!window.__RootNative || typeof window.__RootNative.exec !== 'function') {
        return Promise.reject(new Error('native root bridge is unavailable'));
      }
      const id = nextId();
      return new Promise((resolve, reject) => {
        pending.set(id, { resolve, reject });
        try {
          window.__RootNative.exec(id, command, 0);
        } catch (error) {
          pending.delete(id);
          reject(error);
        }
      });
    }
  });

  Object.defineProperty(window, 'root', {
    value: api,
    writable: false,
    configurable: false
  });
})();
