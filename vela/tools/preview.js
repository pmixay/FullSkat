// Renders FullSkat Lite's pages with their real styles (from the .ux files) in Chromium at the Redmi Watch 6's
// 432 x 514, filled with sample data, to compare them with the main watch app. Only a look: the markup below mirrors
// each page's template by hand and Vela's layout defaults are imitated (div = flex row, stack = layers).
// Run from the repository root: node vela/tools/preview.js <out dir>   (needs Playwright's Chromium)
const fs = require('fs')
const path = require('path')
const { chromium } = require('playwright')

const src = 'vela/src'
const out = process.argv[2] || 'vela/build/preview'
fs.mkdirSync(out, { recursive: true })
const css = (page) => {
  const ux = fs.readFileSync(path.join(src, 'pages', page, page + '.ux'), 'utf8')
  return /<style>([\s\S]*?)<\/style>/.exec(ux)[1].replace(/@import[^;]+;/, '')
}
const theme = fs.readFileSync(path.join(src, 'common/theme.css'), 'utf8')
const img = (name) => 'data:image/png;base64,' + fs.readFileSync(path.join(src, 'common', name + '.png')).toString('base64')
const base = `
  * { box-sizing: border-box; margin: 0; }
  body { width: 432px; height: 514px; overflow: hidden; background: #000; font-family: 'MiSans', 'Roboto', sans-serif; }
  .screen { width: 432px; height: 514px; border-radius: 96px; overflow: hidden; position: relative; }
  div, list-item { display: flex; flex-direction: row; }
  list { display: flex; flex-direction: column; overflow: hidden; }
  text { display: block; }
  stack { display: block; position: relative; }
  stack > * { position: absolute; left: 0; top: 0; }
  [lines="1"] { white-space: nowrap; overflow: hidden; text-overflow: ellipsis; }
  progress { display:block; border-radius: 50%; border: 6px solid #2a2a2a; border-top-color: #ffb35c; }
`
// `lines: N` in Vela CSS -> line clamp here
const clamp = (s) => s.replace(/lines:\s*(\d+);/g, 'display:-webkit-box;-webkit-line-clamp:$1;-webkit-box-orient:vertical;overflow:hidden;')

const pages = {
  '1_dialogs': ['index', `
    <stack class="page"><list class="list">
      <list-item class="head"><text class="app-name">FullSkat</text>
        <div class="actions"><div class="round accent act"><img class="action-icon" src="${img('new')}"></div>
        <div class="round high act"><img class="action-icon" src="${img('settings')}"></div></div></list-item>
      <list-item class="card"><text class="card-title">Как работает фотосинтез у растений в пустыне</text><text class="card-time">5 мин. назад</text></list-item>
      <list-item class="card"><text class="card-title">Погода в Казани на выходные</text><text class="card-time">2 ч. назад</text></list-item>
      <list-item class="card"><text class="card-title">Рецепт сырников</text><text class="card-time">вчера</text></list-item>
    </list></stack>`],
  '2_link': ['index', `
    <stack class="page"><div class="center"><img class="big-icon" src="${img('phone')}">
      <text class="title">Link with your phone</text>
      <text class="hint">On the phone: FullSkat → Settings → Link a watch → Xiaomi. This watch waits.</text></div></stack>`],
  '3_chat': ['chat', `
    <stack class="page"><list class="list">
      <list-item class="top"></list-item>
      <list-item class="row-user"><text class="bubble-user">What's the tallest mountain in Europe?</text></list-item>
      <list-item class="row-bot"><div class="think-head"><text class="think-title">Thinking</text><img class="chevron" src="${img('chevron')}"></div>
        <text class="bubble-bot">Mount Elbrus in the Caucasus, 5,642 m. If you count only the Alps, it is Mont Blanc at 4,806 m.</text></list-item>
      <list-item class="pad"></list-item>
    </list>
    <div class="bottom"><div class="half accent"><img class="mic" src="${img('mic')}"></div></div></stack>`],
  '4_listening': ['chat', `
    <stack class="page"><div class="overlay">
      <div class="halo" style="border-width: 19px; border-color: rgba(255,179,92,0.28);"></div><div class="rim"></div>
      <text class="partial">Какая завтра погода в Москве</text><text class="send-hint">tap to send</text></div></stack>`],
  '5_answering': ['chat', `
    <stack class="page"><list class="list">
      <list-item class="top"></list-item>
      <list-item class="row-user"><text class="bubble-user">Какая завтра погода в Москве?</text></list-item>
      <list-item class="row-bot"><text class="bubble-bot">Завтра в Москве облачно, −3…−1 °C, после обеда небольшой снег. Ветер северо-западный, 4–6 м/с.</text></list-item>
      <list-item class="pad"></list-item>
    </list>
    <div class="bottom"><div class="half high"><img class="stop" src="${img('stop')}"></div></div></stack>`],
  '6_limit': ['chat', `
    <stack class="page"><list class="list"><list-item class="top"></list-item>
      <list-item class="row-user"><text class="bubble-user">Explain quantum tunnelling</text><text class="not-sent">Not sent</text></list-item></list>
    <div class="bottom"><div class="half accent"><img class="mic" src="${img('mic')}"></div></div>
    <div class="bottom"><div class="chip card"><text class="chip-title">Daily limit reached</text><text class="chip-text">Try again in 3 h</text></div></div></stack>`],
  '7_settings': ['settings', `
    <stack class="page"><list class="list">
      <list-item class="head"><text class="header">Settings</text></list-item>
      <list-item class="row"><text class="label">Model</text><text class="value">Sonnet 5.5</text></list-item>
      <list-item class="row"><text class="label">Thinking effort</text><text class="value">High</text></list-item>
      <list-item class="row toggle-row"><text class="label grow">Vibration</text><div class="switch on"><div class="knob knob-on"></div></div></list-item>
      <list-item class="row danger-row"><text class="danger">Unlink this watch</text></list-item>
    </list></stack>`],
  '8_models': ['pick', `
    <div class="page"><list class="list">
      <list-item class="head"><text class="header">Model</text></list-item>
      <list-item class="group"><text class="group-text">Claude</text></list-item>
      <list-item class="option"><text class="option-text option-on">Sonnet 5.5</text><img class="tick" src="${img('check')}"></list-item>
      <list-item class="option"><text class="option-text">Opus 5.5</text></list-item>
      <list-item class="group"><text class="group-text">Kimi</text></list-item>
      <list-item class="option"><text class="option-text">kimi-k3.1-pro</text></list-item>
    </list></div>`],
}

;(async () => {
  const browser = await chromium.launch()
  const page = await browser.newPage({ viewport: { width: 432, height: 514 } })
  for (const [name, [ux, body]] of Object.entries(pages)) {
    const html = `<html><head><style>${base}${clamp(theme)}${clamp(css(ux))}</style></head><body><div class="screen">${body.replace(/<img /g, '<img style="display:block" ')}</div></body></html>`
    await page.setContent(html)
    await page.screenshot({ path: path.join(out, name + '.png') })
  }
  await browser.close()
})()
