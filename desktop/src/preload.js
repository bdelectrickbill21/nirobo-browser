const { contextBridge, ipcRenderer } = require('electron')

contextBridge.exposeInMainWorld('nirobo', {
  nav: (url) => ipcRenderer.send('nav', url),
  back: () => ipcRenderer.send('back'),
  forward: () => ipcRenderer.send('forward'),
  reload: () => ipcRenderer.send('reload'),
  newTab: () => ipcRenderer.send('new-tab'),
  closeTab: (id) => ipcRenderer.send('close-tab', id),
  switchTab: (id) => ipcRenderer.send('switch-tab', id),
  addBookmark: () => ipcRenderer.send('add-bookmark'),
  getBookmarks: () => ipcRenderer.invoke('get-bookmarks'),
  getHistory: () => ipcRenderer.invoke('get-history'),
  clearHistory: () => ipcRenderer.send('clear-history'),
  setEngine: (engine) => ipcRenderer.send('set-engine', engine),
  setHomepage: (url) => ipcRenderer.send('set-homepage', url),
  onState: (cb) => ipcRenderer.on('state', (e, data) => cb(data))
})
