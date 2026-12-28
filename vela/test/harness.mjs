// A tiny harness: loads a Vela page's <script> without a watch. `@system.*` modules are replaced by fakes, the
// page's `this` gets $t/$element/$app, and a fake clock replaces setTimeout/setInterval/Date.now.
import fs from 'node:fs'
import path from 'node:path'
import { fileURLToPath } from 'node:url'

const root = path.join(path.dirname(fileURLToPath(import.meta.url)), '..', 'src')
const read = (p) => fs.readFileSync(path.join(root, p), 'utf8')

/** Fake clock: install() puts it on globalThis; tick(ms) runs due timers in order. */
export function makeClock() {
  let now = 1_000_000
  let seq = 0
  const timers = new Map()
  const real = {}
  const add = (fn, ms, every) => {
    const id = ++seq
    timers.set(id, { fn, at: now + ms, every })
    return id
  }
  const clock = {
    now: () => now,
    install() {
      for (const k of ['setTimeout', 'clearTimeout', 'setInterval', 'clearInterval']) real[k] = globalThis[k]
      real.dateNow = Date.now
      globalThis.setTimeout = (fn, ms) => add(fn, ms || 0, 0)
      globalThis.setInterval = (fn, ms) => add(fn, ms || 0, ms || 1)
      globalThis.clearTimeout = globalThis.clearInterval = (id) => timers.delete(id)
      Date.now = () => now
    },
    uninstall() {
      for (const k of ['setTimeout', 'clearTimeout', 'setInterval', 'clearInterval']) globalThis[k] = real[k]
      Date.now = real.dateNow
    },
    tick(ms) {
      const end = now + ms
      for (;;) {
        let best = null
        for (const [id, t] of timers) if (t.at <= end && (!best || t.at < best[1].at)) best = [id, t]
        if (!best) break
        const [id, t] = best
        now = Math.max(now, t.at)
        if (t.every) t.at = now + t.every
        else timers.delete(id)
        t.fn()
      }
      now = end
    },
    pending: () => timers.size,
  }
  return clock
}

function scriptOf(ux) {
  return ux.match(/<script>([\s\S]*?)<\/script>/)[1]
}

function compile(code, scope) {
  const names = Object.keys(scope)
  const body = code
    .replace(/^\s*import\s+[^\n]*\n/gm, '')
    .replace(/^export default/m, 'return')
    .replace(/^export (function|const)/gm, '$1')
  return new Function(...names, body)(...names.map((n) => scope[n]))
}

/** The real util.js helpers. */
export const util = (() => {
  const code = read('common/util.js').replace(/^export /gm, '') + '\nreturn { relTime, waitText, blocks, lastLines }'
  return new Function(code)()
})()

/** Loads common/link.js with a fake interconnect. `ic` is the fake: see makeInterconnect. */
export function loadLink(ic) {
  const code = read('common/link.js')
    .replace(/^import .*\n/m, '')
    .replace(/^export function (\w+)/gm, 'function $1')
  return new Function('interconnect', code + '\nreturn { listen, send, diagnose, status, problemLine }')(ic)
}

/**
 * A fake @system.interconnect. `sent` are the messages (parsed) that got through; `mode` decides what a send does:
 * 'ok' | 'fail' (refused with `failCode`) | 'silent' (accepted, nobody answers: same as ok here).
 */
export function makeInterconnect() {
  const ic = {
    mode: 'ok',
    failCode: 1006,
    sent: [],
    attempts: [],
    conn: null,
    diagStatus: 0,
    instance() {
      if (!ic.conn) {
        ic.conn = {
          send({ data, success, fail }) {
            ic.attempts.push(JSON.parse(data.m))
            if (ic.mode === 'fail') fail && fail({ data: 'refused' }, ic.failCode)
            else {
              ic.sent.push(JSON.parse(data.m))
              success && success()
            }
          },
          diagnosis({ success }) {
            success({ status: ic.diagStatus })
          },
        }
      }
      return ic.conn
    },
    // phone → watch
    receive(obj) {
      ic.instance().onmessage({ data: JSON.stringify(obj) })
    },
    open() {
      ic.instance().onopen()
    },
  }
  return ic
}

/**
 * A page instance. `def` is what `this.$app.$def` is (link, voice, cache); the page's private/protected data become
 * properties; `sent` records what the page sent through the fake link and voice.
 */
export function loadPage(name, { params = {}, cache } = {}) {
  const calls = { sent: [], vibrate: 0, routes: [], scrolls: [] }
  const vibrator = { vibrate: () => calls.vibrate++ }
  const router = {
    push: (r) => calls.routes.push(['push', r]),
    replace: (r) => calls.routes.push(['replace', r]),
    back: () => calls.routes.push(['back']),
    clear: () => calls.routes.push(['clear']),
  }
  const app = { getInfo: () => ({ versionName: 'test' }) }
  const def = {
    cache: cache || { linked: false, dialogs: [], settings: null, haptics: true },
    handler: null,
    link: {
      listen: (fn) => (def.handler = fn),
      send: (m) => calls.sent.push(m),
      diagnose: (cb) => cb(0),
      status: () => ({ sent: 1 }),
      problemLine: () => '',
    },
    voice: {
      start: (d) => calls.sent.push({ t: 'listen', d, via: 'headset' }),
      stop: (d) => calls.sent.push({ t: 'stop', d }),
      cancel: (d) => calls.sent.push({ t: 'cancel', d }),
    },
  }
  const pageDef = compile(scriptOf(read(`pages/${name}/${name}.ux`)), { vibrator, router, app, ...util })
  const vm = {
    ...JSON.parse(JSON.stringify({ ...pageDef.protected, ...pageDef.private })),
    ...params,
    $app: { $def: def },
    $t: (k, a) => k + (a ? ':' + JSON.stringify(a) : ''),
    $element: () => ({ scrollBy: (o) => calls.scrolls.push(o) }),
  }
  for (const [k, v] of Object.entries(pageDef)) if (typeof v === 'function') vm[k] = v.bind(vm)
  return {
    vm,
    def,
    calls,
    /** a message from the phone */
    receive: (m) => def.handler && def.handler(m),
    sentTypes: () => calls.sent.map((m) => m.t),
    show: () => vm.onShow && vm.onShow(),
    hide: () => vm.onHide && vm.onHide(),
  }
}
