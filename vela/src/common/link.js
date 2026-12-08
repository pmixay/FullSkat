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
  while (queue.length) {
    const data = queue.shift()
    conn().send({
      data: { m: data },
      fail: () => {
        opened = false
      },
    })
  }
}

/** The page on screen takes the phone's messages (one page at a time keeps memory flat). */
export function listen(fn) {
  handler = fn
  conn()
}

/** Sends one message; queued (at most a few) while the phone is not connected. */
export function send(message) {
  const data = JSON.stringify(message)
  conn()
  if (!opened) {
    if (queue.length >= 4) queue.shift()
    queue.push(data)
    conn().getReadyState({
      success: (r) => {
        if (r.status === 1) {
          opened = true
          flush()
        }
      },
    })
    return
  }
  queue.push(data)
  flush()
}

/** Whether the phone app answers: 0 ok, 1001 not installed, 204 timeout (see Vela interconnect.diagnosis). */
export function diagnose(cb) {
  conn().diagnosis({ timeout: 8000, success: (r) => cb(r.status), fail: () => cb(1000) })
}
