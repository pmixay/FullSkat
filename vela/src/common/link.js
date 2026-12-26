// The watch's only connection: messages to and from the FullSkat phone app (system.interconnect). The watch has no
// internet of its own for quick apps; the phone app holds this watch's account token, talks to the server and sends
// back short, plain texts. Every message is one small JSON object with a type `t` (see docs/XIAOMI.md).

import interconnect from '@system.interconnect'

let connection = null
let handler = null
const queue = [] // refused messages: { data, at }

// Every message says it. 2: long texts arrive in pieces (`at`, `n`, `more`); without it the phone cuts them short.
const VERSION = 2

// A refusal in the first seconds is normal (the connection to the phone is still coming up; 1006 = not connected),
// so the screen only reports a one-way link when sends have kept failing this long without one getting through.
const PROBLEM_AFTER_MS = 10000
// Refused messages are tried again this often, and dropped after this long: a `listen` sent minutes late would
// start the microphone for nobody.
const RETRY_MS = 2000
const STALE_MS = 15000
let retryTimer = 0
let problemTimer = 0

// What the watch knows about the way to the phone, for the pages to show when it does not work: whether the
// system says the connection is open, the code of the last refused send (204 timeout, 1006 disconnected, ...),
// the last diagnosis (0 ok, 204 timeout, 1001 phone app "not installed", 1000 other) and how many sends got through.
const state = { open: null, failCode: null, failSince: 0, diag: null, sent: 0, failed: 0 }

function changed() {
  if (handler) handler({ t: 'link' })
}

// The message arrives as event.data, a string (Vela docs); an object or a bare string is accepted too.
function parse(event) {
  const raw = event && typeof event === 'object' && 'data' in event ? event.data : event
  if (raw && typeof raw === 'object') return raw
  try {
    return JSON.parse(raw)
  } catch (e) {
    return null
  }
}

function conn() {
  if (connection) return connection
  connection = interconnect.instance()
  connection.onmessage = (event) => {
    const message = parse(event)
    // A message from the phone proves the connection is up: send what was refused before.
    if (queue.length) flush()
    if (handler && message && message.t) handler(message)
  }
  connection.onopen = () => {
    state.open = true
    flush()
    if (handler) handler({ t: 'open' })
    changed()
  }
  connection.onclose = (event) => {
    state.open = false
    if (handler) handler({ t: 'closed', code: event && event.code })
    changed()
  }
  connection.onerror = (event) => {
    state.open = false
    if (event && event.code) state.failCode = event.code
    if (handler) handler({ t: 'closed', code: event && event.code })
    changed()
  }
  return connection
}

function flush() {
  const now = Date.now()
  const pending = queue.splice(0, queue.length)
  pending.forEach((q) => {
    if (now - q.at <= STALE_MS) attempt(q.data, q.at)
  })
}

function scheduleRetry() {
  if (retryTimer || !queue.length) return
  retryTimer = setTimeout(() => {
    retryTimer = 0
    flush()
    scheduleRetry()
  }, RETRY_MS)
}

// Sends at once, whatever the reported state (the phone may take messages before it "opens" the channel);
// a refused message waits in a short queue for the next open.
function attempt(data, at) {
  conn().send({
    data: { m: data },
    success: () => {
      state.sent++
      const was = state.failCode
      state.failCode = null
      state.failSince = 0
      if (was !== null) changed()
    },
    fail: (error, code) => {
      state.failed++
      state.failCode = code || (error && error.code) || 1000
      if (!state.failSince) {
        state.failSince = Date.now()
        // say so on the screen if it is still failing then
        clearTimeout(problemTimer)
        problemTimer = setTimeout(changed, PROBLEM_AFTER_MS + 1)
      }
      if (queue.length >= 4) queue.shift()
      queue.push({ data, at: at || Date.now() })
      scheduleRetry()
      changed()
    },
  })
}

/** The page on screen takes the phone's messages (one page at a time keeps memory flat). */
export function listen(fn) {
  handler = fn
  conn()
}

/** Sends one message; refused ones (at most a few) are sent again when the phone connects. */
export function send(message) {
  // `cancel` replaces a `listen`/`stop` still waiting to be sent.
  if (message && message.t === 'cancel') {
    for (let i = queue.length - 1; i >= 0; i--) if (/"t":"(listen|stop)"/.test(queue[i].data)) queue.splice(i, 1)
  }
  const data = JSON.stringify(Object.assign({ v: VERSION }, message))
  // The same message still waiting (a page asked again): only the new one stays.
  for (let i = queue.length - 1; i >= 0; i--) if (queue[i].data === data) queue.splice(i, 1)
  attempt(data)
}

/** Whether the phone app answers: 0 ok, 1001 not installed, 204 timeout (see Vela interconnect.diagnosis). */
export function diagnose(cb) {
  conn().diagnosis({
    timeout: 8000,
    success: (r) => {
      state.diag = r && r.status !== undefined ? r.status : r
      changed()
      cb(state.diag)
    },
    fail: () => {
      state.diag = 1000
      changed()
      cb(1000)
    },
  })
}

/** A copy of what the watch knows about the way to the phone (see `state`). */
export function status() {
  return { open: state.open, failCode: state.failCode, diag: state.diag, sent: state.sent, failed: state.failed }
}

/**
 * One short line for the screen when messages from the watch do not reach the phone, else ''. The phone's own
 * messages can still arrive, so the dialog list shows, but nothing the watch asks for happens.
 */
export function problemLine() {
  const failing = state.failCode !== null && state.failSince > 0 && Date.now() - state.failSince >= PROBLEM_AFTER_MS
  if (!failing && state.diag !== 1001) return ''
  const parts = []
  if (failing) parts.push('send ' + state.failCode)
  if (state.diag !== null && state.diag !== 0) parts.push('diag ' + state.diag)
  if (state.open === false) parts.push('closed')
  return parts.join(', ')
}
