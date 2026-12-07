// Nirobo Browser for Windows/Mac - Electron main process.
// Keeps one BrowserWindow with a BrowserView per tab (the real web page),
// plus a small chrome UI (address bar, tabs) rendered in the window itself.

const { app, BrowserWindow, BrowserView, ipcMain, session } = require('electron')
const path = require('path')
const fs = require('fs')

const CHROME_HEIGHT = 76 // px reserved at the top for our own tab bar + address bar

let mainWindow = null
let views = [] // { id, view, title, url }
let activeId = null
let nextId = 1

const userDataDir = app.getPath('userData')
const storeFile = path.join(userDataDir, 'nirobo-store.json')

function loadStore() {
  try {
    return JSON.parse(fs.readFileSync(storeFile, 'utf8'))
  } catch (e) {
    return { bookmarks: [], history: [], homepage: 'https://nirobo.pages.dev', engine: 'google' }
  }
}
let store = loadStore()
function saveStore() {
  try { fs.writeFileSync(storeFile, JSON.stringify(store)) } catch (e) { /* ignore */ }
}

const ENGINES = {
  google: 'https://www.google.com/search?q=',
  bing: 'https://www.bing.com/search?q=',
  duckduckgo: 'https://duckduckgo.com/?q=',
  yandex: 'https://yandex.com/search/?text='
}

// A small, built-in ad/tracker blocklist (same spirit as the phone app's blocklist.txt,
// trimmed down - the desktop app can grow its own list over time).
const BLOCK_HOSTS = [
  'doubleclick.net', 'googlesyndication.com', 'googleadservices.com', 'google-analytics.com',
  'adservice.google.com', 'facebook.com/tr', 'connect.facebook.net', 'ads.yahoo.com',
  'adnxs.com', 'scorecardresearch.com', 'outbrain.com', 'taboola.com', 'criteo.com',
  'adsrvr.org', 'quantserve.com', 'moatads.com'
]

function toUrl(input) {
  const t = input.trim()
  if (/^https?:\/\//i.test(t)) return t
  if (/^[\w-]+(\.[\w-]+)+(\/.*)?$/.test(t) && !t.includes(' ')) return 'https://' + t
  const base = ENGINES[store.engine] || ENGINES.google
  return base + encodeURIComponent(t)
}

function sendState() {
  if (!mainWindow) return
  const tabs = views.map(v => ({ id: v.id, title: v.title || 'New tab', url: v.url || '', active: v.id === activeId }))
  mainWindow.webContents.send('state', { tabs, activeId, homepage: store.homepage, engine: store.engine })
}

function layoutActiveView() {
  const entry = views.find(v => v.id === activeId)
  if (!entry || !mainWindow) return
  const [w, h] = mainWindow.getContentSize()
  entry.view.setBounds({ x: 0, y: CHROME_HEIGHT, width: w, height: Math.max(0, h - CHROME_HEIGHT) })
}

function newTab(url) {
  const id = nextId++
  const view = new BrowserView({
    webPreferences: {
      contextIsolation: true,
      sandbox: true
    }
  })
  const entry = { id, view, title: 'New tab', url: url || store.homepage }
  views.push(entry)

  view.webContents.on('page-title-updated', (e, title) => { entry.title = title; sendState() })
  view.webContents.on('did-navigate', (e, u) => { entry.url = u; pushHistory(u, entry.title); sendState() })
  view.webContents.on('did-navigate-in-page', (e, u) => { entry.url = u; sendState() })

  activeId = id
  mainWindow.addBrowserView(view)
  layoutActiveView()
  view.webContents.loadURL(toUrl(entry.url))
  sendState()
}

function closeTab(id) {
  const idx = views.findIndex(v => v.id === id)
  if (idx === -1) return
  const [entry] = views.splice(idx, 1)
  mainWindow.removeBrowserView(entry.view)
  entry.view.webContents.destroy()
  if (views.length === 0) {
    newTab(store.homepage)
    return
  }
  if (activeId === id) {
    const next = views[Math.max(0, idx - 1)]
    switchTab(next.id)
  } else {
    sendState()
  }
}

function switchTab(id) {
  const entry = views.find(v => v.id === id)
  if (!entry) return
  views.forEach(v => { if (v.id !== id) mainWindow.removeBrowserView(v.view) })
  activeId = id
  mainWindow.addBrowserView(entry.view)
  layoutActiveView()
  sendState()
}

function pushHistory(url, title) {
  if (!url || url.startsWith('about:') || url.startsWith('file:')) return
  store.history.unshift({ url, title: title || url, at: Date.now() })
  if (store.history.length > 2000) store.history.length = 2000
  saveStore()
}

function setupAdBlock() {
  const filter = { urls: ['*://*/*'] }
  session.defaultSession.webRequest.onBeforeRequest(filter, (details, callback) => {
    const blocked = BLOCK_HOSTS.some(h => details.url.includes(h))
    callback({ cancel: blocked })
  })
}

function createWindow() {
  mainWindow = new BrowserWindow({
    width: 1100,
    height: 760,
    webPreferences: {
      preload: path.join(__dirname, 'preload.js'),
      contextIsolation: true
    }
  })
  mainWindow.loadFile(path.join(__dirname, 'index.html'))
  mainWindow.on('resize', layoutActiveView)

  mainWindow.webContents.on('did-finish-load', () => {
    newTab(store.homepage)
  })
}

app.whenReady().then(() => {
  setupAdBlock()
  createWindow()
  app.on('activate', () => {
    if (BrowserWindow.getAllWindows().length === 0) createWindow()
  })
})

app.on('window-all-closed', () => {
  if (process.platform !== 'darwin') app.quit()
})

// ---- chrome UI -> main process ----
ipcMain.on('nav', (e, url) => {
  const entry = views.find(v => v.id === activeId)
  if (entry) entry.view.webContents.loadURL(toUrl(url))
})
ipcMain.on('back', () => {
  const entry = views.find(v => v.id === activeId)
  if (entry && entry.view.webContents.canGoBack()) entry.view.webContents.goBack()
})
ipcMain.on('forward', () => {
  const entry = views.find(v => v.id === activeId)
  if (entry && entry.view.webContents.canGoForward()) entry.view.webContents.goForward()
})
ipcMain.on('reload', () => {
  const entry = views.find(v => v.id === activeId)
  if (entry) entry.view.webContents.reload()
})
ipcMain.on('new-tab', () => newTab(store.homepage))
ipcMain.on('close-tab', (e, id) => closeTab(id))
ipcMain.on('switch-tab', (e, id) => switchTab(id))
ipcMain.on('add-bookmark', () => {
  const entry = views.find(v => v.id === activeId)
  if (!entry) return
  if (!store.bookmarks.some(b => b.url === entry.url)) {
    store.bookmarks.unshift({ url: entry.url, title: entry.title })
    saveStore()
  }
})
ipcMain.handle('get-bookmarks', () => store.bookmarks)
ipcMain.handle('get-history', () => store.history)
ipcMain.on('clear-history', () => { store.history = []; saveStore() })
ipcMain.on('set-engine', (e, engine) => { store.engine = engine; saveStore() })
ipcMain.on('set-homepage', (e, url) => { store.homepage = url; saveStore() })
