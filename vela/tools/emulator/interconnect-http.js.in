// Stands in for @system.interconnect in a build for the emulator (run.sh --phone): the emulator has no Bluetooth
// link to a phone, so messages go over HTTP to the computer it runs on (10.0.2.2), where the phone app's
// LiteEmulatorTest answers. Never part of the app installed on a watch.
import fetch from '@system.fetch'

const PHONE = 'http://10.0.2.2:8766'

const connection = {
  send({ data, success, fail }) {
    fetch.fetch({
      url: PHONE + '/to-phone',
      method: 'POST',
      header: { 'Content-Type': 'text/plain' },
      data: data.m,
      responseType: 'text',
      success: () => success && success(),
      fail: (error, code) => fail && fail(error, code),
    })
  },
  diagnosis({ success }) {
    success({ status: 0 })
  },
}

// The phone holds each request until it has something to say (a JSON array of messages as strings).
function poll() {
  fetch.fetch({
    url: PHONE + '/to-watch',
    responseType: 'text',
    success: (r) => {
      let messages = []
      try {
        messages = typeof r.data === 'string' ? JSON.parse(r.data) : r.data
      } catch (e) {}
      messages.forEach((m) => connection.onmessage && connection.onmessage({ data: m }))
      poll()
    },
    fail: () => setTimeout(poll, 500),
  })
}

export default {
  instance() {
    poll()
    return connection
  },
}
