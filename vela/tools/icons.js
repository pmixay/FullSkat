// Renders the watch app's own vector icons (app/src/main/res/drawable) to the PNGs FullSkat Lite uses, so both
// apps share one look. Run from the repository root: node vela/tools/icons.js (needs Playwright's Chromium).
// The PNGs are committed; CI does not run this.
const fs = require('fs')
const path = require('path')
const { chromium } = require('playwright')

const res = 'app/src/main/res/drawable'
const coreRes = 'core/src/main/res/drawable'
const out = 'vela/src/common'
// name, drawable, size in px, colour (the main app's Ember tokens)
const icons = [
  ['mic', 'ic_mic', 36, '#1A1200'],
  ['stop', 'ic_stop', 30, '#FFB35C'],
  ['new', 'ic_new_chat', 48, '#1A1200'],
  ['settings', 'ic_settings', 48, '#FFB35C'],
  ['phone', 'ic_phone', 96, '#FFB35C'],
  ['check', 'ic_check', 96, '#FFB35C'],
  ['check-dark', 'ic_check', 48, '#1A1200'],
  ['chevron', 'ic_chevron_down', 32, '#8A857C'],
  ['keyboard', 'ic_keyboard', 36, '#FFB35C'],
]

function svgOf(file, color) {
  const own = path.join(res, file + '.xml')
  const xml = fs.readFileSync(fs.existsSync(own) ? own : path.join(coreRes, file + '.xml'), 'utf8')
  const box = /viewportWidth="([\d.]+)"[^>]*viewportHeight="([\d.]+)"/.exec(xml)
  const paths = [...xml.matchAll(/<path[^>]*?(?:android:fillColor="([^"]*)")?[^>]*?android:pathData="([^"]+)"/gs)]
  const body = paths
    .map((p) => {
      const tag = p[0]
      const stroke = /android:strokeColor/.test(tag)
      const width = (/android:strokeWidth="([\d.]+)"/.exec(tag) || [])[1]
      return stroke
        ? `<path d="${p[2]}" fill="none" stroke="${color}" stroke-width="${width}" stroke-linecap="round" stroke-linejoin="round"/>`
        : `<path d="${p[2]}" fill="${color}"/>`
    })
    .join('')
  return `<svg xmlns="http://www.w3.org/2000/svg" viewBox="0 0 ${box[1]} ${box[2]}">${body}</svg>`
}

function logoSvg() {
  const xml = fs.readFileSync(path.join(res, 'ic_launcher_foreground.xml'), 'utf8')
  const d = [...xml.matchAll(/android:pathData="([^"]+)"/g)].map((m) => m[1])
  // The launcher foreground's amber disc and dark microphone, cropped to the disc.
  return `<svg xmlns="http://www.w3.org/2000/svg" viewBox="20 20 68 68"><path d="${d[0]}" fill="#FFB35C"/>` +
    `<g transform="translate(34.8 34.8) scale(1.6)"><path d="${d[1]}" fill="#1A1200"/></g></svg>`
}

;(async () => {
  const browser = await chromium.launch()
  const page = await browser.newPage()
  const shoot = async (svg, size, name) => {
    await page.setViewportSize({ width: size, height: size })
    await page.setContent(`<html><body style="margin:0;background:transparent">` +
      svg.replace('<svg ', `<svg width="${size}" height="${size}" `) + '</body></html>')
    await page.screenshot({ path: path.join(out, name + '.png'), omitBackground: true, clip: { x: 0, y: 0, width: size, height: size } })
  }
  for (const [name, file, size, color] of icons) await shoot(svgOf(file, color), size, name)
  await shoot(logoSvg(), 96, 'logo')
  await browser.close()
})()
