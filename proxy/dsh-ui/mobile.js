(() => {
  'use strict'
  if (document.getElementById('phone-bar')) return
  document.documentElement.classList.add('phone-web')
  document.documentElement.classList.toggle('phone-android', Boolean(window.Iunx))
  const viewport = document.querySelector('meta[name="viewport"]')
  if (viewport && !viewport.content.includes('viewport-fit')) viewport.content += ', viewport-fit=cover, interactive-widget=resizes-content'

  const bar = document.createElement('nav')
  bar.id = 'phone-bar'
  bar.setAttribute('aria-label', '手机导航')
  const menu = document.createElement('button')
  menu.type = 'button'
  menu.setAttribute('aria-label', '会话列表')
  menu.innerHTML = '<svg width="21" height="21" viewBox="0 0 24 24" fill="none" aria-hidden="true"><path d="M4 6h16M4 12h16M4 18h16" stroke="currentColor" stroke-width="2" stroke-linecap="round"/></svg>'
  const home = document.createElement('button')
  home.type = 'button'
  home.className = 'phone-home'
  home.title = '回到电脑列表'
  home.setAttribute('aria-label', '回到电脑列表')
  home.innerHTML = '<svg width="21" height="21" viewBox="0 0 24 24" fill="none" aria-hidden="true"><path d="M4 10.8 12 4l8 6.8V19a1 1 0 0 1-1 1H5a1 1 0 0 1-1-1v-8.2Z" stroke="currentColor" stroke-width="2.2" stroke-linejoin="round"/></svg>'
  // Only the Android shell has a home screen to return to.
  home.hidden = typeof window.Iunx?.goHome !== 'function'
  home.addEventListener('click', () => window.Iunx?.goHome?.())
  const title = document.createElement('strong')
  title.textContent = 'DeepSeek Harness'
  bar.append(menu, title, home)
  document.body.append(bar)

  function toggle() {
    return document.querySelector('[class*="_leadingSeat"] button') ||
      document.querySelector('button[aria-label="打开侧边栏"],button[title="打开侧边栏"],button[aria-label="Open sidebar"],button[title="Open sidebar"]')
  }
  menu.addEventListener('click', () => toggle()?.click())

  const camera = '<svg viewBox="0 0 24 24" fill="currentColor" aria-hidden="true"><path d="M9 3.5 7.6 5.5H5.5A2.5 2.5 0 0 0 3 8v9.5A2.5 2.5 0 0 0 5.5 20h13a2.5 2.5 0 0 0 2.5-2.5V8a2.5 2.5 0 0 0-2.5-2.5h-2.1L15 3.5H9Zm3 4.75a4.75 4.75 0 1 1 0 9.5 4.75 4.75 0 0 1 0-9.5Zm0 1.9a2.85 2.85 0 1 0 0 5.7 2.85 2.85 0 0 0 0-5.7Z"/></svg>'
  function attachCamera() {
    const add = document.querySelector('button[aria-label="添加文件或调用指令"],button[aria-label="Add files or run commands"]')
    const file = document.querySelector('input[type=file]')
    if (!add || !file) return
    if (add.previousElementSibling?.classList.contains('phone-attachment')) {
      add.previousElementSibling.disabled = add.disabled
      return
    }
    const button = add.cloneNode(false)
    button.removeAttribute('id')
    button.classList.add('phone-attachment')
    button.type = 'button'
    button.setAttribute('aria-label', '拍照或选图')
    button.title = '拍照或选图'
    button.innerHTML = camera
    button.onclick = () => {
      const input = document.querySelector('input[type=file]')
      if (!input) { add.click(); return }
      input.accept = 'image/*'; input.removeAttribute('capture'); input.click()
    }
    add.before(button)
    add.hidden = true
  }
  function sync() {
    // Keep the original light mobile appearance for "system". A chosen DSH theme wins.
    const root = document.documentElement
    if (root.dataset.dsThemeSource === 'system') {
      document.body.removeAttribute('data-ds-dark-theme')
      root.style.colorScheme = 'light'
    }
    const native = toggle()
    menu.disabled = !native
    const sidebar = document.querySelector('[class*="_sidebarCol"]')
    const rect = sidebar?.getBoundingClientRect()
    const drawer = document.querySelector('[data-sidebar-drawer]')
    bar.hidden = drawer ? !drawer.hasAttribute('data-sidebar-collapsed') :
      Boolean(rect && rect.width > 80 && rect.left >= -2 && rect.left < innerWidth / 2 && sidebar.getClientRects().length)
    const crumbs = document.querySelector('[class*="_crumbs"]')
    const name = crumbs?.innerText?.trim() || document.title.replace(/\s*[—-]\s*DeepSeek Harness\s*$/i, '').trim() || 'DeepSeek Harness'
    if (title.textContent !== name) title.textContent = name
    const style = getComputedStyle(document.body)
    if (style.backgroundColor !== 'rgba(0, 0, 0, 0)') bar.style.setProperty('--phone-surface', style.backgroundColor)
    bar.style.setProperty('--phone-ink', style.color)
    attachCamera()
  }
  let scheduled = false
  function schedule() {
    if (scheduled) return
    scheduled = true
    requestAnimationFrame(() => { scheduled = false; sync() })
  }
  new MutationObserver(schedule).observe(document.body, { subtree: true, childList: true, characterData: true })
  new MutationObserver(schedule).observe(document.documentElement, { subtree: true, attributes: true,
    attributeFilter: ['data-sidebar-collapsed', 'data-sidebar-drawer', 'data-ds-theme-source', 'data-ds-dark-theme'] })
  window.addEventListener('resize', schedule)
  window.addEventListener('hashchange', schedule)
  document.addEventListener('transitionend', schedule, true)
  // Edge-to-edge Android shells sometimes leave both viewport APIs at full height
  // under the IME. Reflow the genuine DSH page so its own composer stays reachable.
  let restingHeight = innerHeight, imeTimer
  function fitEditor() {
    const root = document.documentElement
    if (!window.Iunx || !document.activeElement?.closest('[data-composer-input="true"]')) {
      root.classList.remove('phone-editing')
      restingHeight = innerHeight
      return
    }
    const visible = window.visualViewport?.height || innerHeight
    const keyboard = navigator.virtualKeyboard?.boundingRect?.height || 0
    const height = keyboard > 0 ? Math.min(visible, innerHeight - keyboard) :
      visible < restingHeight - 80 ? visible : Math.round(innerHeight * .56)
    root.style.setProperty('--phone-edit-height', Math.max(140, height) + 'px')
    root.classList.add('phone-editing')
  }
  const afterKeyboard = () => { clearTimeout(imeTimer); imeTimer = setTimeout(fitEditor, 180) }
  document.addEventListener('focusin', afterKeyboard)
  document.addEventListener('focusout', afterKeyboard)
  window.visualViewport?.addEventListener('resize', afterKeyboard)
  navigator.virtualKeyboard?.addEventListener('geometrychange', afterKeyboard)
  window.addEventListener('orientationchange', afterKeyboard)
  sync()
})()
