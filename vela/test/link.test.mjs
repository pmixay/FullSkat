// link.js with a fake interconnect, and the index/settings/pick pages. The "one-way" red line must not flash
// during the first seconds after start (sends are refused with 1006 until the connection is up).
import { test, beforeEach, afterEach } from 'node:test'
import assert from 'node:assert/strict'
import { makeClock, makeInterconnect, loadLink, loadPage } from './harness.mjs'

let clock
beforeEach(() => {
  clock = makeClock()
  clock.install()
})
afterEach(() => clock.uninstall())

function setup() {
  const ic = makeInterconnect()
  const link = loadLink(ic)
  const events = []
  link.listen((m) => events.push(m))
  return { ic, link, events }
}

test('link: first sends refused with 1006, phone message arrives, queue is resent, no problem line ever shown', () => {
  const { ic, link, events } = setup()
  ic.mode = 'fail'
  link.send({ t: 'hello' })
  link.send({ t: 'list' })
  assert.equal(link.problemLine(), '') // first refusal is not yet a problem
  clock.tick(3000)
  assert.equal(link.problemLine(), '')
  ic.mode = 'ok'
  ic.receive({ t: 'state', linked: true }) // phone → watch works; proves the connection
  assert.deepEqual(ic.sent.map((m) => m.t), ['hello', 'list'])
  assert.equal(link.problemLine(), '')
  assert.ok(events.some((e) => e.t === 'state'))
})

test('link: refused sends are retried on a timer even if nothing arrives and onopen never fires', () => {
  const { ic, link } = setup()
  ic.mode = 'fail'
  link.send({ t: 'hello' })
  clock.tick(4000)
  ic.mode = 'ok'
  clock.tick(2500)
  assert.deepEqual(ic.sent.map((m) => m.t), ['hello'])
  assert.equal(link.problemLine(), '')
  assert.equal(link.status().failed >= 1, true)
})

test('link: a link that stays one-way for 10 s is reported (send 1006) and the page is told', () => {
  const { ic, link, events } = setup()
  ic.mode = 'fail'
  link.send({ t: 'hello' })
  clock.tick(9000)
  assert.equal(link.problemLine(), '')
  events.length = 0
  clock.tick(2000)
  assert.match(link.problemLine(), /send 1006/)
  assert.ok(events.some((e) => e.t === 'link')) // so the page redraws without another event
  ic.mode = 'ok'
  clock.tick(2500) // the retry gets through
  assert.equal(link.problemLine(), '')
})

test('link: a genuinely one-way link (phone messages arrive, sends keep failing) keeps the diagnostic', () => {
  const { ic, link } = setup()
  ic.mode = 'fail'
  link.send({ t: 'hello' })
  for (let i = 0; i < 6; i++) {
    clock.tick(2500)
    ic.receive({ t: 'state', linked: true })
  }
  assert.match(link.problemLine(), /send 1006/)
})

test('link: not-installed diagnosis (1001) is reported at once', () => {
  const { ic, link } = setup()
  ic.diagStatus = 1001
  link.diagnose(() => {})
  assert.match(link.problemLine(), /diag 1001/)
})

test('link: at most 4 refused messages wait; stale ones are dropped; cancel replaces a waiting listen', () => {
  const { ic, link } = setup()
  ic.mode = 'fail'
  for (let i = 0; i < 6; i++) link.send({ t: 'open', d: 'd' + i })
  ic.mode = 'ok'
  ic.open()
  assert.deepEqual(ic.sent.map((m) => m.d), ['d2', 'd3', 'd4', 'd5'])
  ic.sent.length = 0
  ic.mode = 'fail'
  link.send({ t: 'listen', d: '', via: 'headset' })
  clock.tick(20_000) // way past the point where speaking makes sense
  ic.mode = 'ok'
  ic.open()
  assert.equal(ic.sent.filter((m) => m.t === 'listen').length, 0)
  ic.mode = 'fail'
  link.send({ t: 'listen', d: '', via: 'headset' })
  link.send({ t: 'cancel', d: '' })
  ic.mode = 'ok'
  ic.open()
  assert.equal(ic.sent.filter((m) => m.t === 'listen').length, 0)
})

test('link: the same message asked again while it waits is sent once', () => {
  const { ic, link } = setup()
  ic.mode = 'fail'
  link.send({ t: 'open', d: 'a' })
  clock.tick(1000)
  link.send({ t: 'open', d: 'a' })
  link.send({ t: 'open', d: 'b' })
  ic.mode = 'ok'
  ic.open()
  assert.deepEqual(ic.sent.map((m) => m.d), ['a', 'b'])
})

// --- index page with the real link -------------------------------------------------------------------------------

function indexWithLink() {
  const { ic, link } = setup()
  const p = loadPage('index')
  p.def.link = link
  link.listen((m) => p.receive(m))
  return { p, ic, link }
}

test('index: the red line does not show during startup refusals and is gone for good once sends work', () => {
  const { p, ic } = indexWithLink()
  ic.mode = 'fail'
  p.show() // hello refused
  ic.receive({ t: 'state', linked: true, name: 'x' }) // phone's own hello answer arrives
  assert.equal(p.vm.linkProblem, '')
  clock.tick(5000)
  ic.mode = 'ok'
  clock.tick(3000)
  ic.receive({ t: 'dialogs', items: [] })
  assert.equal(p.vm.linkProblem, '')
  assert.ok(ic.sent.some((m) => m.t === 'hello'))
})

test('index: hello loop until the phone answers, then stops; hidden stops it', () => {
  const p = loadPage('index')
  p.show()
  assert.deepEqual(p.sentTypes(), ['hello'])
  clock.tick(8000)
  clock.tick(8000)
  assert.equal(p.sentTypes().filter((t) => t === 'hello').length, 3)
  p.receive({ t: 'state', linked: true, name: 'a' })
  const n = p.calls.sent.length
  clock.tick(30_000)
  assert.equal(p.calls.sent.length, n)
  assert.equal(p.vm.linked, true)
  assert.deepEqual(p.sentTypes().slice(-1), ['list'])
  const q = loadPage('index')
  q.show()
  q.hide()
  clock.tick(30_000)
  assert.equal(q.sentTypes().length, 1)
})

test('index: state linked / unlinked / signedOut / closed / open', () => {
  const p = loadPage('index')
  p.show()
  p.receive({ t: 'state', linked: false, reason: 'signedOut' })
  assert.equal(p.vm.linked, false)
  assert.equal(p.vm.problem, 'link.signedOut')
  p.receive({ t: 'state', linked: true })
  assert.equal(p.vm.problem, '')
  assert.equal(p.def.cache.linked, true)
  p.receive({ t: 'state', linked: true }) // second state: no second list
  assert.equal(p.sentTypes().filter((t) => t === 'list').length, 1)
  p.receive({ t: 'closed', code: 1006 })
  assert.equal(p.vm.problem, 'link.noPhone')
  p.calls.sent.length = 0
  p.receive({ t: 'open' })
  assert.deepEqual(p.calls.sent, [{ t: 'hello' }])
  p.receive({ t: 'state', linked: false }) // unlinked from the phone
  assert.equal(p.vm.linked, false)
  assert.equal(p.def.cache.linked, false)
})

test('index: the "noPhone" diagnosis after 5 s only while not linked', () => {
  const p = loadPage('index')
  p.def.link.diagnose = (cb) => cb(204)
  p.show()
  clock.tick(5001)
  assert.equal(p.vm.problem, 'link.noPhone')
  const q = loadPage('index')
  q.def.link.diagnose = (cb) => cb(1001)
  q.show()
  clock.tick(5001)
  assert.equal(q.vm.problem, 'link.noApp')
  const r = loadPage('index')
  r.def.link.diagnose = (cb) => cb(204)
  r.show()
  r.receive({ t: 'state', linked: true })
  clock.tick(5001)
  assert.equal(r.vm.problem, '')
})

test('index: dialogs list, open, new, delete flow', () => {
  const p = loadPage('index')
  p.show()
  p.receive({ t: 'state', linked: true })
  p.receive({ t: 'dialogs', items: [{ id: 'a', title: 'A', at: Date.now() }, { id: 'b', title: 'B', at: 0 }] })
  assert.deepEqual(p.vm.dialogs.map((d) => [d.id, d.when]), [['a', 'time.now'], ['b', '']])
  assert.equal(p.def.cache.dialogs.length, 2)
  p.vm.open('a')
  p.vm.newDialog()
  assert.deepEqual(p.calls.routes, [['push', { uri: '/pages/chat', params: { id: 'a' } }], ['push', { uri: '/pages/chat', params: { id: '' } }]])
  p.vm.askDelete('a')
  p.vm.cancelDelete()
  assert.equal(p.vm.pendingDelete, '')
  p.vm.askDelete('a')
  p.calls.sent.length = 0
  p.vm.confirmDelete()
  assert.deepEqual(p.calls.sent, [{ t: 'del', d: 'a' }])
  assert.deepEqual(p.vm.dialogs.map((d) => d.id), ['b'])
  assert.deepEqual(p.def.cache.dialogs.map((d) => d.id), ['b'])
})

test('index: settings message fills the cache (haptics default true)', () => {
  const p = loadPage('index')
  p.show()
  p.receive({ t: 'settings', model: 'm', haptics: false })
  assert.equal(p.def.cache.haptics, false)
  p.receive({ t: 'settings', model: 'm' })
  assert.equal(p.def.cache.haptics, true)
})

// --- settings and pick --------------------------------------------------------------------------------------------

test('settings: applies settings, flip sends set, unlink; state unlinked returns to the list', () => {
  const p = loadPage('settings')
  p.show()
  assert.deepEqual(p.calls.sent, [{ t: 'settings' }])
  p.receive({ t: 'settings', model: 'm1', models: [{ id: 'm1', name: 'M1', group: 'G' }], effort: 'high', efforts: [{ id: 'high', name: 'High' }], haptics: true })
  assert.equal(p.vm.modelName, 'M1')
  assert.equal(p.vm.effortName, 'High')
  p.vm.flip('haptics')
  assert.deepEqual(p.calls.sent.at(-1), { t: 'set', k: 'haptics', v: false })
  assert.equal(p.def.cache.haptics, false)
  p.vm.askUnlink()
  p.vm.unlink()
  assert.deepEqual(p.calls.sent.at(-1), { t: 'unlink' })
  p.receive({ t: 'state', linked: false })
  assert.deepEqual(p.calls.routes.at(-1), ['replace', { uri: '/pages/index' }])
  assert.equal(p.def.cache.linked, false)
})

test('settings: before the phone answers it shows the default texts; unknown model id falls back to the id', () => {
  const p = loadPage('settings')
  p.show()
  p.receive({ t: 'settings', model: 'zzz', models: [], efforts: [] })
  assert.equal(p.vm.modelName, 'zzz')
  assert.equal(p.vm.effortName, 'settings.default')
})

test('pick: groups, marks the current one, choose sends set and goes back', () => {
  const p = loadPage('pick', { params: { what: 'model' } })
  p.def.cache.settings = { model: 'b', models: [{ id: 'a', name: 'A', group: 'G1' }, { id: 'b', name: 'B', group: 'G1' }, { id: 'c', name: 'C', group: 'G2' }] }
  p.show()
  assert.deepEqual(p.vm.options.map((o) => (o.group ? 'g:' + o.name : o.id + (o.on ? '*' : ''))), ['g:G1', 'a', 'b*', 'g:G2', 'c'])
  p.vm.choose(p.vm.options[0]) // a group header: nothing
  assert.equal(p.calls.sent.length, 0)
  p.vm.choose(p.vm.options[1])
  assert.deepEqual(p.calls.sent, [{ t: 'set', k: 'model', v: 'a' }])
  assert.deepEqual(p.calls.routes.at(-1), ['back'])
  const e = loadPage('pick', { params: { what: 'effort' } })
  e.show()
  e.receive({ t: 'settings', effort: 'low', efforts: [{ id: 'low', name: 'Low' }] })
  e.vm.choose(e.vm.options[0])
  assert.deepEqual(e.calls.sent.at(-1), { t: 'set', k: 'effort', v: 'low' })
})

test('link: every message says which version of the messages the watch speaks', () => {
  const { ic, link } = setup()
  link.send({ t: 'open', d: 'd1' })
  assert.deepEqual(ic.sent, [{ v: 2, t: 'open', d: 'd1' }])
})
