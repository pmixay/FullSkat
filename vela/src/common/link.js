// The watch's only connection: messages to and from the FullSkat phone app (system.interconnect). The watch has no
// internet of its own for quick apps; the phone app holds this watch's account token, talks to the server and sends
// back short, plain texts. Every message is one small JSON object with a type `t` (see docs/XIAOMI.md).

import interconnect from '@system.interconnect'

let connection = null
let handler = null
const queue = []

// What the watch knows about the way to the phone, for the pages to show when it does not work: whether the
// system says the connection is open, the code of the last refused send (204 timeout, 1006 disconnected, ...),
// the last diagnosis (0 ok, 204 timeout, 1001 phone app "not installed", 1000 other) and how many sends got through.
const state = { open: null, failCode: null, diag: null, sent: 0, failed: 0 }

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
  const pending = queue.splice(0, queue.length)
  pending.forEach(attempt)
}

// Sends at once, whatever the reported state (the phone may take messages before it "opens" the channel);
// a refused message waits in a short queue for the next open.
function attempt(data) {
  conn().send({
    data: { m: data },
    success: () => {
      state.sent++
      const was = state.failCode
      state.failCode = null
      if (was !== null) changed()
    },
    fail: (error, code) => {
      state.failed++
      state.failCode = code || (error && error.code) || 1000
      if (queue.length >= 4) queue.shift()
      queue.push(data)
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
  attempt(JSON.stringify(message))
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
  if (state.failCode === null && state.diag !== 1001) return ''
  const parts = []
  if (state.failCode !== null) parts.push('send ' + state.failCode)
  if (state.diag !== null && state.diag !== 0) parts.push('diag ' + state.diag)
  if (state.open === false) parts.push('closed')
  return parts.join(' · ')
}
