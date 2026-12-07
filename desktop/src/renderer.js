const tabsEl = document.getElementById('tabs')
const addr = document.getElementById('addr')
let currentActiveId = null

function render(state) {
  currentActiveId = state.activeId
  tabsEl.innerHTML = ''
  state.tabs.forEach(t => {
    const el = document.createElement('div')
    el.className = 'tab' + (t.active ? ' active' : '')
    el.innerHTML = '<span class="t"></span><span class="x">✕</span>'
    el.querySelector('.t').textContent = t.title || 'New tab'
    el.addEventListener('click', (e) => {
      if (e.target.classList.contains('x')) {
        window.nirobo.closeTab(t.id)
      } else {
        window.nirobo.switchTab(t.id)
      }
    })
    tabsEl.appendChild(el)
    if (t.active) addr.value = t.url || ''
  })
  const plus = document.createElement('div')
  plus.id = 'newtab'
  plus.textContent = '+'
  plus.addEventListener('click', () => window.nirobo.newTab())
  tabsEl.appendChild(plus)
}

window.nirobo.onState(render)

document.getElementById('back').addEventListener('click', () => window.nirobo.back())
document.getElementById('fwd').addEventListener('click', () => window.nirobo.forward())
document.getElementById('rl').addEventListener('click', () => window.nirobo.reload())
document.getElementById('star').addEventListener('click', () => window.nirobo.addBookmark())
addr.addEventListener('keydown', (e) => {
  if (e.key === 'Enter') window.nirobo.nav(addr.value)
})
