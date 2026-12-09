// Checks FullSkat Lite without a watch: translations complete, every text a page uses exists, the router's pages
// exist, and the small helpers behave. Run: npm test (in vela/).
import { test } from 'node:test'
import assert from 'node:assert/strict'
import fs from 'node:fs'
import path from 'node:path'
import { fileURLToPath } from 'node:url'

const root = path.join(path.dirname(fileURLToPath(import.meta.url)), '..', 'src')
const json = (p) => JSON.parse(fs.readFileSync(path.join(root, p), 'utf8'))
const keys = (o, prefix = '') =>
  Object.entries(o).flatMap(([k, v]) => (typeof v === 'object' ? keys(v, prefix + k + '.') : [prefix + k])).sort()

test('translations have the same keys', () => {
  const en = keys(json('i18n/en.json'))
  assert.deepEqual(keys(json('i18n/ru.json')), en)
  assert.deepEqual(keys(json('i18n/defaults.json')), en)
})

test('every $t key used by a page exists', () => {
  const en = new Set(keys(json('i18n/en.json')))
  const pages = fs.readdirSync(path.join(root, 'pages'))
  for (const page of pages) {
    const ux = fs.readFileSync(path.join(root, 'pages', page, page + '.ux'), 'utf8')
    for (const m of ux.matchAll(/\$t\('([a-zA-Z.]*[a-zA-Z])'/g)) assert.ok(en.has(m[1]), `${page}: ${m[1]}`)
    // keys built at run time: link.<reason>, limit.<kind>
    for (const m of ux.matchAll(/\$t\('([a-z]+)\.' \+/g)) assert.ok([...en].some((k) => k.startsWith(m[1] + '.')), `${page}: ${m[1]}.*`)
  }
})

test('the link hint names the phone screens as the phone app labels them', () => {
  const phone = (dir) => {
    const xml = fs.readFileSync(path.join(root, '..', '..', 'phone', 'src', 'main', 'res', dir, 'strings.xml'), 'utf8')
    const get = (name) => xml.match(new RegExp(`<string name="${name}">([^<]*)</string>`))[1]
    return ['settings', 'iw_title', 'iw_platform_xiaomi', 'xm_link'].map(get)
  }
  for (const [file, dir] of [['en', 'values'], ['defaults', 'values'], ['ru', 'values-ru']]) {
    const hint = json(`i18n/${file}.json`).link.hint
    assert.ok(hint.includes(phone(dir).join(' → ')), `${file}: ${hint}`)
  }
})

test('the router points at existing pages and images', () => {
  const manifest = json('manifest.json')
  for (const p of Object.keys(manifest.router.pages)) {
    const name = path.basename(p)
    assert.ok(fs.existsSync(path.join(root, p, name + '.ux')), p)
  }
  assert.ok(fs.existsSync(path.join(root, manifest.icon)))
  for (const page of fs.readdirSync(path.join(root, 'pages'))) {
    const ux = fs.readFileSync(path.join(root, 'pages', page, page + '.ux'), 'utf8')
    for (const m of ux.matchAll(/src="(\/common\/[^"]+)"/g)) assert.ok(fs.existsSync(path.join(root, m[1])), m[1])
  }
})

// util.js is a Vela module (ES exports, bundled by aiot): load it as a plain function here.
const util = new Function(
  fs.readFileSync(path.join(root, 'common/util.js'), 'utf8').replace(/^export /gm, '') + '\nreturn { relTime, waitText }',
)()

test('relative times read like the main app', () => {
  const page = { $t: (k, a) => k + (a ? ':' + a.n : '') }
  const now = Date.now()
  assert.equal(util.relTime(page, now - 10_000), 'time.now')
  assert.equal(util.relTime(page, now - 5 * 60_000), 'time.min:5')
  assert.equal(util.relTime(page, 0), '')
  assert.match(util.relTime(page, now - 10 * 86_400_000), /^\d\d\.\d\d$/)
})

test('waits read in seconds, minutes or hours', () => {
  assert.equal(util.waitText(45), '45 s')
  assert.equal(util.waitText(600), '10 min')
  assert.equal(util.waitText(3 * 3600), '3 h')
})
