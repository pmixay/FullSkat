// The watch's only connection: messages to and from the FullSkat phone app (system.interconnect). The watch has no
// internet of its own for quick apps; the phone app holds this watch's account token, talks to the server and sends
// back short, plain texts. Every message is one small JSON object with a type `t` (see docs/XIAOMI.md).

import interconnect from '@system.interconnect'

let connection = null
let handler = null
let opened = false
const queue = []

function conn() {
  if (connection) return connection
  connection = interconnect.instance()
  connection.onmessage = (event) => {
    let message = null
    try {
      message = JSON.parse(event.data)
    } catch (e) {
      return
    }
    if (handler && message && message.t) handler(message)
  }
  connection.onopen = () => {
    opened = true
    flush()
    if (handler) handler({ t: 'open' })
  }
  connection.onclose = () => {
    opened = false
    if (handler) handler({ t: 'closed' })
  }
  connection.onerror = (event) => {
    if (handler) handler({ t: 'closed', code: event && event.code })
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
      opened = true
    },
    fail: () => {
      opened = false
      if (queue.length >= 4) queue.shift()
      queue.push(data)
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
  conn().diagnosis({ timeout: 8000, success: (r) => cb(r.status), fail: () => cb(1000) })
}
