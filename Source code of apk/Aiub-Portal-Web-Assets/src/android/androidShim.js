// Android WebView shim providing chrome.storage.sync, chrome.runtime,
// print bridging, and data: URL PNG download bridging for AIUB Portal+.

(function initAndroidShim() {
  if (window.__aiubAndroidShimLoaded) return;
  window.__aiubAndroidShimLoaded = true;

  const DEFAULT_STATE = {
    extensionEnabled: true,
    featureToggles: {
      generalUI: true,
      offeredFilters: true,
      registration: true,
      dropApplication: true,
      courseAndResults: true,
      gradeReport: true,
      examRoutine: true,
      curriculum: true,
      financials: true,
      paymentHistory: true,
      profile: true,
    },
  };

  function clone(obj) {
    return JSON.parse(JSON.stringify(obj));
  }

  function readBridgeState() {
    try {
      if (window.AiubAndroidBridge && typeof window.AiubAndroidBridge.getExtensionStateJson === 'function') {
        const raw = window.AiubAndroidBridge.getExtensionStateJson();
        if (raw) {
          const parsed = JSON.parse(raw);
          return {
            extensionEnabled: parsed.extensionEnabled !== false,
            featureToggles: Object.assign({}, DEFAULT_STATE.featureToggles, parsed.featureToggles || {}),
          };
        }
      }
    } catch (e) {
      console.warn('[AIUB+ Android] Failed to read bridge state:', e);
    }
    return clone(DEFAULT_STATE);
  }

  let cachedState = readBridgeState();
  const storageListeners = new Set();
  const pendingMessages = new Map();
  let msgSeq = 0;

  function notifyListeners(oldState, newState) {
    const changes = {};
    if (oldState.extensionEnabled !== newState.extensionEnabled) {
      changes.extensionEnabled = {
        oldValue: oldState.extensionEnabled,
        newValue: newState.extensionEnabled,
      };
    }
    if (JSON.stringify(oldState.featureToggles) !== JSON.stringify(newState.featureToggles)) {
      changes.featureToggles = {
        oldValue: oldState.featureToggles,
        newValue: newState.featureToggles,
      };
    }
    if (Object.keys(changes).length > 0) {
      storageListeners.forEach((fn) => {
        try {
          fn(changes, 'sync');
        } catch (err) {
          console.error('[AIUB+ Android] storage listener error:', err);
        }
      });
    }
  }

  window.__aiubNotifyStorageChanged = function (jsonStr) {
    try {
      const prev = clone(cachedState);
      const parsed = typeof jsonStr === 'string' ? JSON.parse(jsonStr) : jsonStr;
      cachedState = {
        extensionEnabled: parsed.extensionEnabled !== false,
        featureToggles: Object.assign({}, DEFAULT_STATE.featureToggles, parsed.featureToggles || {}),
      };
      notifyListeners(prev, cachedState);
    } catch (e) {
      console.warn('[AIUB+ Android] __aiubNotifyStorageChanged failed:', e);
    }
  };

  window.__aiubResolveMessage = function (reqId, jsonStr) {
    const cb = pendingMessages.get(reqId);
    if (!cb) return;
    pendingMessages.delete(reqId);
    try {
      const payload = typeof jsonStr === 'string' ? JSON.parse(jsonStr) : jsonStr;
      cb(payload);
    } catch (e) {
      cb({ success: false, error: String(e) });
    }
  };

  window.__aiubDownloadDataUrl = function (dataUrl, fileName) {
    const safeName = fileName || 'aiub-routine.png';
    if (window.AiubAndroidBridge && typeof window.AiubAndroidBridge.saveDataUrl === 'function') {
      window.AiubAndroidBridge.saveDataUrl(dataUrl, safeName);
      return true;
    }
    try {
      const link = document.createElement('a');
      link.href = dataUrl;
      link.download = safeName;
      document.body.appendChild(link);
      link.click();
      link.remove();
      return true;
    } catch (e) {
      console.error('[AIUB+ Android] Download fallback failed:', e);
      return false;
    }
  };

  // Override window.print so Portal Print pages trigger Android PrintManager
  if (window.AiubAndroidBridge && typeof window.AiubAndroidBridge.printPage === 'function') {
    window.print = function () {
      try {
        window.AiubAndroidBridge.printPage();
      } catch (e) {
        console.error('[AIUB+ Android] printPage failed:', e);
      }
    };
  }

  // Intercept any <a download href="data:..."> click as a safety net
  document.addEventListener(
    'click',
    (e) => {
      const a = e.target && e.target.closest ? e.target.closest('a[download][href^="data:"]') : null;
      if (!a) return;
      if (window.AiubAndroidBridge && typeof window.AiubAndroidBridge.saveDataUrl === 'function') {
        e.preventDefault();
        e.stopPropagation();
        window.AiubAndroidBridge.saveDataUrl(a.getAttribute('href'), a.getAttribute('download') || 'download.png');
      }
    },
    true
  );

  // Install chrome.* shim if missing or incomplete
  const existingChrome = window.chrome && typeof window.chrome === 'object' ? window.chrome : {};
  if (!existingChrome.storage || !existingChrome.runtime || !existingChrome.runtime.getURL) {
    const chromeShim = Object.assign({}, existingChrome, {
      storage: {
        sync: {
          get(keys, cb) {
            cachedState = readBridgeState();
            let result = {};
            if (keys == null) {
              result = clone(cachedState);
            } else if (typeof keys === 'string') {
              result[keys] = cachedState[keys];
            } else if (Array.isArray(keys)) {
              keys.forEach((k) => {
                result[k] = cachedState[k];
              });
            } else if (typeof keys === 'object') {
              Object.keys(keys).forEach((k) => {
                result[k] = cachedState[k] !== undefined ? clone(cachedState[k]) : keys[k];
              });
            }
            if (typeof cb === 'function') cb(result);
            return Promise.resolve(result);
          },
          set(items, cb) {
            const prev = clone(cachedState);
            if (items && typeof items === 'object') {
              if ('extensionEnabled' in items) cachedState.extensionEnabled = Boolean(items.extensionEnabled);
              if ('featureToggles' in items && items.featureToggles) {
                cachedState.featureToggles = Object.assign({}, cachedState.featureToggles, items.featureToggles);
              }
            }
            try {
              if (window.AiubAndroidBridge && typeof window.AiubAndroidBridge.setExtensionStateJson === 'function') {
                window.AiubAndroidBridge.setExtensionStateJson(JSON.stringify(cachedState));
              }
            } catch (e) {
              console.warn('[AIUB+ Android] setExtensionStateJson error:', e);
            }
            notifyListeners(prev, cachedState);
            if (typeof cb === 'function') cb();
            return Promise.resolve();
          },
        },
        onChanged: {
          addListener(fn) {
            if (typeof fn === 'function') storageListeners.add(fn);
          },
          removeListener(fn) {
            storageListeners.delete(fn);
          },
          hasListener(fn) {
            return storageListeners.has(fn);
          },
        },
      },
      runtime: {
        lastError: null,
        getURL(path) {
          const clean = String(path || '').replace(/^\/+/, '');
          return 'https://portal.aiub.edu/__aiub_plus_assets__/' + clean;
        },
        sendMessage(request, cb) {
          if (!request) {
            if (typeof cb === 'function') cb({ success: false, error: 'Empty request' });
            return;
          }
          if (request.type === 'FETCH_NOTICES') {
            if (window.AiubAndroidBridge && typeof window.AiubAndroidBridge.fetchNotices === 'function') {
              const reqId = 'msg_' + ++msgSeq + '_' + Date.now();
              if (typeof cb === 'function') pendingMessages.set(reqId, cb);
              try {
                window.AiubAndroidBridge.fetchNotices(reqId);
              } catch (err) {
                pendingMessages.delete(reqId);
                if (typeof cb === 'function') cb({ success: false, error: String(err) });
              }
              return;
            }
            fetch('https://aiub.edu/category/notices')
              .then((r) => {
                if (!r.ok) throw new Error(String(r.status));
                return r.text();
              })
              .then((html) => cb && cb({ success: true, html }))
              .catch((err) => cb && cb({ success: false, error: err.message }));
            return;
          }
          if (request.action === 'openOptions') {
            if (window.AiubAndroidBridge && typeof window.AiubAndroidBridge.openSettings === 'function') {
              window.AiubAndroidBridge.openSettings();
            }
            if (typeof cb === 'function') cb({ success: true });
            return;
          }
          if (typeof cb === 'function') cb({ success: false, error: 'Unsupported action' });
        },
      },
    });
    window.chrome = chromeShim;
  }
})();
