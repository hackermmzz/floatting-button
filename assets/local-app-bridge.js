(function (initial) {
  'use strict';
  if (window !== window.top || !window.__FloatingNativePort) return;

  const port = window.__FloatingNativePort;
  const send = (action, id, value, timeout) =>
    port.postMessage(JSON.stringify({ action, id, value, timeout }));

  let interactive = initial.interactive;
  window.addEventListener('floating-display-state', event => {
    interactive = Boolean(event.detail);
  });

  Object.defineProperties(window, {
    __HostNative: { value: Object.freeze({
      home: () => send('home'),
      sessionLease: () => initial.lease,
      appDirectory: initial.directory
    }) },
    __DisplayNative: { value: Object.freeze({ isInteractive: () => interactive }) },
    __RootNative: { value: Object.freeze({
      exec: (id, command, timeout) => send('exec', id, command, timeout)
    }) },
    __NotificationsNative: { value: Object.freeze({
      show: (id, payload) => send('notify', id, payload),
      cancel: (id, notificationId) => send('cancelNotification', id, notificationId),
      cancelAll: id => send('cancelAllNotifications', id)
    }) }
  });
})
