// Talks to the Android app shell (android/), when the app runs inside it.
// The shell adds "NutriJournalApp/<n>" to the user agent and injects a
// `NutriNative` message port that only accepts messages from the app's own
// origin (WebViewCompat.addWebMessageListener). In a normal browser none of
// this exists and every function falls back to doing nothing.

export const IN_APP = /\bNutriJournalApp\/\d+/.test(globalThis.navigator?.userAgent || '');

const port = () => (IN_APP ? globalThis.NutriNative : undefined);
const pending = new Map();
let nextId = 1;

function listen() {
  const p = port();
  if (!p || p.__nutriListening) return;
  p.__nutriListening = true;
  p.onmessage = (event) => {
    let msg;
    try {
      msg = JSON.parse(event.data);
    } catch {
      return;
    }
    const done = pending.get(msg?.id);
    if (!done) return;
    pending.delete(msg.id);
    if (msg.ok) done.resolve(msg);
    else done.reject(Object.assign(new Error(msg.error || 'failed'), { name: msg.cancelled ? 'AbortError' : 'Error' }));
  };
}

/** Send a request to the shell; resolves with its reply. */
function call(type, payload = {}) {
  const p = port();
  if (!p) return Promise.reject(new Error('not in the app'));
  listen();
  const id = nextId++;
  return new Promise((resolve, reject) => {
    pending.set(id, { resolve, reject });
    p.postMessage(JSON.stringify({ id, type, ...payload }));
  });
}

/** True when the shell can save files (backups) through Android's file picker. */
export const canSaveFile = () => !!port();

/**
 * Save text through Android's "save as" screen. Rejects with an AbortError
 * when the person cancels.
 */
export const saveFile = (name, mime, text) => call('saveFile', { name, mime, text });

/** Shell details: { shell, versionName, webVersion }. */
export const appInfo = () => call('appInfo');

/** Send today's summary to the home-screen widget (js/widget.js). */
export const updateWidget = (summary) => call('widgetData', { summary });

/** Water added with the widget's button that the journal doesn't have yet. */
export const pendingWater = () => call('pendingWater');

/** Confirm widget water was added to the journal, so the shell forgets it. */
export const ackWater = (ids) => call('ackWater', { ids });

/**
 * Check for updates now. Resolves with { versionName, webVersion, apkUrl?,
 * apkVersion?, webReady? }: apkUrl = a newer app to install, webReady = newer
 * app files downloaded and ready to use.
 */
export const checkUpdates = () => call('checkUpdates');

/** Start using downloaded app files now (reloads the app). */
export const applyUpdate = () => call('applyUpdate');

/** Open the download of a newer APK (only GitHub release links of this app). */
export const openApk = (url) => call('openApk', { url });
