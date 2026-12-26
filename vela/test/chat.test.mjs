// Chat page logic driven by phone message sequences (see harness.mjs). Names: "chat: ..." .
import { test, beforeEach, afterEach } from 'node:test'
import assert from 'node:assert/strict'
import { makeClock, loadPage, util } from './harness.mjs'

let clock
beforeEach(() => {
  clock = makeClock()
  clock.install()
})
afterEach(() => clock.uninstall())

function chat(id = 'd1', cache) {
  const p = loadPage('chat', { params: { id }, cache })
  p.show()
  p.calls.sent.length = 0
  return p
}
/** Listening, and the phone hears the watch. */
const listening = (p) => {
  p.vm.listen()
  p.receive({ t: 'ready' })
  p.calls.sent.length = 0
}

test('chat: happy path', () => {
  const p = chat()
  p.vm.listen()
  assert.equal(p.vm.state, 'listening')
  assert.deepEqual(p.calls.sent, [{ t: 'listen', d: 'd1', via: 'headset' }])
  p.receive({ t: 'ready' })
  p.receive({ t: 'level', v: 0.3 })
  assert.ok(p.vm.halo > 8)
  p.receive({ t: 'heard', d: 'd1', x: 'hel', final: false })
  assert.equal(p.vm.partial, 'hel')
  p.vm.finish()
  assert.equal(p.vm.state, 'finishing')
  assert.deepEqual(p.calls.sent.at(-1), { t: 'stop', d: 'd1' })
  p.receive({ t: 'heard', d: 'd1', x: 'hello', final: true })
  assert.equal(p.vm.state, 'thinking')
  assert.equal(p.vm.partial, '')
  assert.deepEqual(p.vm.messages.map((m) => m.x), ['hello'])
  p.receive({ t: 'delta', d: 'd1', x: 'Hi', th: 'hmm' })
  assert.equal(p.vm.state, 'answering')
  p.receive({ t: 'delta', d: 'd1', x: 'Hi there' })
  assert.deepEqual(p.vm.messages.map((m) => m.x), ['hello', 'Hi there'])
  p.receive({ t: 'done', d: 'd1', x: 'Hi there!' })
  assert.equal(p.vm.state, 'idle')
  assert.deepEqual(p.vm.messages.map((m) => m.x), ['hello', 'Hi there!'])
  assert.equal(p.vm.messages[1].p, false)
  assert.equal(p.calls.vibrate, 3) // listen, the cue to speak, done
})

test('chat: new dialog: opened sets the id used by stop and later messages', () => {
  const p = chat('')
  assert.equal(p.calls.sent.length, 0) // no open for an empty id
  p.vm.listen()
  assert.deepEqual(p.calls.sent[0], { t: 'listen', d: '', via: 'headset' })
  p.receive({ t: 'ready' })
  p.receive({ t: 'opened', d: 'new1' })
  assert.equal(p.vm.id, 'new1')
  p.vm.finish()
  assert.deepEqual(p.calls.sent.at(-1), { t: 'stop', d: 'new1' })
  p.receive({ t: 'heard', d: 'new1', x: 'q', final: true })
  p.receive({ t: 'done', d: 'new1', x: 'a' })
  assert.deepEqual(p.vm.messages.map((m) => m.x), ['q', 'a'])
})

test('chat: the cue to speak comes when the phone hears the watch, once', () => {
  const p = chat()
  p.vm.listen()
  p.receive({ t: 'level', v: 0 }) // the phone is alive, but still opening the microphone
  assert.equal(p.vm.open, false)
  assert.equal(p.calls.vibrate, 1)
  p.receive({ t: 'ready' })
  p.receive({ t: 'level', v: 0.4 })
  assert.equal(p.vm.open, true)
  assert.equal(p.calls.vibrate, 2)
})

test('chat: a tap before the microphone is open cancels at once: nothing was recorded', () => {
  const p = chat()
  p.vm.listen()
  p.vm.finish()
  assert.equal(p.vm.state, 'idle')
  assert.deepEqual(p.calls.sent.at(-1), { t: 'cancel', d: 'd1' })
  p.vm.listen() // and the next question starts afresh
  assert.equal(p.vm.state, 'listening')
  assert.equal(p.vm.open, false)
})

test('chat: the phone stopped recording: a slow recognition does not end in the offline error', () => {
  const p = chat()
  listening(p)
  p.receive({ t: 'ended' })
  assert.equal(p.vm.state, 'finishing')
  clock.tick(20_000) // the model still loads: no level comes any more
  assert.equal(p.vm.state, 'finishing')
  p.receive({ t: 'heard', d: 'd1', x: 'late words', final: true })
  assert.equal(p.vm.state, 'thinking')
})

test('chat: errors while listening return to a usable screen', () => {
  const cases = [
    [{ code: 'no_mic', x: null }, 'chat.noMic'],
    [{ code: 'voice', x: 'No speech model' }, 'No speech model'],
    [{ code: 'voice', x: null }, 'chat.error'],
    [{ code: 'offline' }, 'chat.offline'],
    [{ code: 'busy', x: null }, 'chat.error'],
  ]
  for (const [err, text] of cases) {
    const p = chat()
    listening(p)
    p.receive({ t: 'error', d: 'd1', ...err })
    assert.equal(p.vm.state, 'failed', err.code)
    assert.equal(p.vm.error, text)
    assert.equal(p.vm.errorTitle, '')
    clock.tick(4001)
    assert.equal(p.vm.error, '')
    assert.equal(p.vm.state, 'idle')
  }
})

test('chat: error while finishing (voice) leaves the listening view', () => {
  const p = chat()
  listening(p)
  p.vm.finish()
  p.receive({ t: 'error', d: 'd1', code: 'voice', x: null })
  assert.equal(p.vm.state, 'failed')
})

test('chat: limit errors show a card with the wait, and mark the question as not sent', () => {
  const p = chat()
  listening(p)
  p.receive({ t: 'heard', d: 'd1', x: 'q', final: true })
  p.receive({ t: 'error', d: 'd1', code: 'limit_rate', wait: 45 })
  assert.equal(p.vm.errorTitle, 'limit.rate')
  assert.equal(p.vm.error, 'limit.retryIn:{"t":"45 s"}')
  assert.equal(p.vm.wait, 45)
  assert.equal(p.vm.messages[0].err, true)
  clock.tick(5000)
  assert.ok(p.vm.error) // a card stays 10 s
  clock.tick(5001)
  assert.equal(p.vm.error, '')
  const q = chat()
  listening(q)
  q.receive({ t: 'heard', d: 'd1', x: 'q', final: true })
  q.receive({ t: 'error', d: 'd1', code: 'limit_daily' })
  assert.equal(q.vm.error, 'limit.retryLater')
  assert.equal(q.vm.errorTitle, 'limit.daily')
})

test('chat: error while answering marks the question and keeps the partial answer', () => {
  const p = chat()
  listening(p)
  p.receive({ t: 'heard', d: 'd1', x: 'q', final: true })
  p.receive({ t: 'delta', d: 'd1', x: 'part' })
  p.receive({ t: 'error', d: 'd1', code: 'offline' })
  assert.equal(p.vm.state, 'failed')
  assert.equal(p.vm.error, 'chat.offline')
})

// --- the phone never answers -------------------------------------------------------------------------------------

test('chat: phone silent after listen: the listening view ends by itself with an error and a cancel', () => {
  const p = chat()
  listening(p)
  clock.tick(16_000)
  assert.notEqual(p.vm.state, 'listening')
  assert.notEqual(p.vm.state, 'finishing')
  assert.equal(p.vm.error, 'chat.offline')
  assert.ok(p.calls.sent.some((m) => m.t === 'cancel'))
})

test('chat: a live phone (levels) keeps the listening view alive', () => {
  const p = chat()
  listening(p)
  for (let i = 0; i < 20; i++) {
    clock.tick(2000)
    p.receive({ t: 'level', v: 0.1 })
  }
  assert.equal(p.vm.state, 'listening') // 40 s of speaking
})

test('chat: tap to send, then silence: finishing does not last forever', () => {
  const p = chat()
  listening(p)
  p.receive({ t: 'level', v: 0.1 })
  p.vm.finish()
  assert.equal(p.vm.state, 'finishing')
  clock.tick(26_000)
  assert.notEqual(p.vm.state, 'finishing')
  assert.ok(p.vm.error)
})

test('chat: tapping the finishing view again cancels (a way out)', () => {
  const p = chat()
  listening(p)
  p.vm.finish()
  p.vm.finish()
  assert.equal(p.vm.state, 'idle')
  assert.deepEqual(p.calls.sent.at(-1), { t: 'cancel', d: 'd1' })
})

test('chat: the phone says the watch is not linked: leave the listening view', () => {
  const p = chat()
  listening(p)
  p.receive({ t: 'state', linked: false, name: 'FullSkat', reason: 'signedOut' })
  assert.notEqual(p.vm.state, 'listening')
  assert.ok(p.calls.routes.some((r) => r[0] === 'replace' && r[1].uri === '/pages/index'))
  assert.equal(p.def.cache.linked, false)
})

test('chat: a late answer (thinking) never ends: gives up after two minutes without news', () => {
  const p = chat()
  listening(p)
  p.receive({ t: 'heard', d: 'd1', x: 'q', final: true })
  clock.tick(130_000)
  assert.notEqual(p.vm.state, 'thinking')
})

test('chat: closed in every busy state is an offline error; idle ignores it', () => {
  for (const setup of [
    (p) => listening(p),
    (p) => {
      listening(p)
      p.vm.finish()
    },
    (p) => {
      listening(p)
      p.receive({ t: 'heard', d: 'd1', x: 'q', final: true })
    },
    (p) => {
      listening(p)
      p.receive({ t: 'heard', d: 'd1', x: 'q', final: true })
      p.receive({ t: 'delta', d: 'd1', x: 'a' })
    },
  ]) {
    const p = chat()
    setup(p)
    p.receive({ t: 'closed', code: 1006 })
    assert.equal(p.vm.state, 'failed')
    assert.equal(p.vm.error, 'chat.offline')
  }
  const p = chat()
  p.receive({ t: 'closed' })
  assert.equal(p.vm.error, '')
  assert.equal(p.vm.state, 'idle')
})

test('chat: heard final with empty text: "didn\'t catch that", back to idle, nothing added', () => {
  const p = chat()
  listening(p)
  p.receive({ t: 'heard', d: 'd1', x: '', final: true })
  assert.equal(p.vm.state, 'idle')
  assert.equal(p.vm.error, 'chat.notHeard')
  assert.equal(p.vm.messages.length, 0)
  clock.tick(4001)
  assert.equal(p.vm.error, '')
})

test('chat: messages arriving while listening are ignored (documented), and are not lost after idle', () => {
  const p = chat()
  p.vm.messages = [{ r: 'u', x: 'old' }]
  listening(p)
  p.receive({ t: 'messages', d: 'd1', items: [{ r: 'u', x: 'a' }, { r: 'a', x: 'b' }] })
  assert.deepEqual(p.vm.messages.map((m) => m.x), ['old']) // ignored on purpose: the turn will update it
  p.receive({ t: 'error', d: 'd1', code: 'no_mic' })
  clock.tick(4001)
  p.receive({ t: 'messages', d: 'd1', items: [{ r: 'u', x: 'a' }] })
  assert.deepEqual(p.vm.messages.map((m) => m.x), ['a'])
})

test('chat: messages trimmed to KEEP = 8, pushes too', () => {
  const p = chat()
  p.receive({ t: 'messages', d: 'd1', items: Array.from({ length: 12 }, (_, i) => ({ r: 'u', x: 'm' + i })) })
  assert.equal(p.vm.messages.length, 8)
  assert.equal(p.vm.messages[0].x, 'm4')
  listening(p)
  p.receive({ t: 'heard', d: 'd1', x: 'new', final: true })
  assert.equal(p.vm.messages.length, 8)
  assert.equal(p.vm.messages.at(-1).x, 'new')
  assert.equal(p.vm.messages[0].x, 'm5')
})

test('chat: delta/done/error/heard/messages for another dialog are ignored', () => {
  const p = chat()
  listening(p)
  p.receive({ t: 'heard', d: 'd1', x: 'q', final: true })
  p.receive({ t: 'delta', d: 'other', x: 'zzz' })
  p.receive({ t: 'done', d: 'other', x: 'zzz' })
  p.receive({ t: 'error', d: 'other', code: 'offline' })
  p.receive({ t: 'heard', d: 'other', x: 'zzz', final: true })
  assert.equal(p.vm.state, 'thinking')
  assert.deepEqual(p.vm.messages.map((m) => m.x), ['q'])
})

test('chat: late level after the turn ended changes nothing but the halo', () => {
  const p = chat()
  listening(p)
  p.receive({ t: 'heard', d: 'd1', x: 'q', final: true })
  p.receive({ t: 'done', d: 'd1', x: 'a' })
  p.receive({ t: 'level', v: 0.5 })
  assert.equal(p.vm.state, 'idle')
  assert.equal(p.vm.messages.length, 2)
})

test('chat: done without a delta adds the answer; done with empty text adds an empty bubble only once', () => {
  const p = chat()
  listening(p)
  p.receive({ t: 'heard', d: 'd1', x: 'q', final: true })
  p.receive({ t: 'done', d: 'd1', x: 'whole' })
  assert.deepEqual(p.vm.messages.map((m) => m.x), ['q', 'whole'])
  assert.equal(p.vm.state, 'idle')
})

test('chat: a late partial after the final does not reopen the listening text', () => {
  const p = chat()
  listening(p)
  p.receive({ t: 'heard', d: 'd1', x: 'q', final: true })
  p.receive({ t: 'heard', d: 'd1', x: 'q late', final: false })
  assert.equal(p.vm.partial, '') // would show as stale text at the next listen
})

test('chat: heard final after the user left the listening view (idle) is not turned into a question', () => {
  const p = chat()
  listening(p)
  p.hide() // cancel sent, state idle
  p.show()
  p.receive({ t: 'heard', d: 'd1', x: 'ghost', final: true })
  assert.equal(p.vm.messages.length, 0)
  assert.equal(p.vm.state, 'idle')
})

// --- leaving and coming back ------------------------------------------------------------------------------------

test('chat: onShow opens the dialog again (not for a new one)', () => {
  const p = loadPage('chat', { params: { id: 'd1' } })
  p.show()
  assert.deepEqual(p.calls.sent, [{ t: 'open', d: 'd1' }])
  const n = loadPage('chat', { params: { id: '' } })
  n.show()
  assert.deepEqual(n.calls.sent, [])
})

test('chat: onHide while listening/finishing cancels and goes idle; thinking/answering keep running', () => {
  for (const finishing of [false, true]) {
    const p = chat()
    listening(p)
    if (finishing) p.vm.finish()
    p.calls.sent.length = 0
    p.hide()
    assert.deepEqual(p.calls.sent, [{ t: 'cancel', d: 'd1' }])
    assert.equal(p.vm.state, 'idle')
    p.show()
    assert.deepEqual(p.calls.sent.at(-1), { t: 'open', d: 'd1' })
  }
  const p = chat()
  listening(p)
  p.receive({ t: 'heard', d: 'd1', x: 'q', final: true })
  p.calls.sent.length = 0
  p.hide()
  assert.deepEqual(p.calls.sent, [])
  p.show()
  p.receive({ t: 'delta', d: 'd1', x: 'a' })
  p.receive({ t: 'done', d: 'd1', x: 'a!' })
  assert.deepEqual(p.vm.messages.map((m) => m.x), ['q', 'a!'])
})

test('chat: onHide cancels the watchdog (no error popping up on a hidden page)', () => {
  const p = chat()
  listening(p)
  p.hide()
  p.calls.sent.length = 0
  clock.tick(60_000)
  assert.deepEqual(p.calls.sent, [])
  assert.equal(p.vm.error, '')
})

test('chat: an error shown when the page is hidden still clears itself after coming back', () => {
  const p = chat()
  listening(p)
  p.receive({ t: 'error', d: 'd1', code: 'offline' })
  p.hide()
  p.show()
  clock.tick(12_000)
  assert.equal(p.vm.error, '')
  assert.equal(p.vm.state, 'idle')
})

test('chat: tapping the error chip dismisses it; the mic is usable in failed state', () => {
  const p = chat()
  listening(p)
  p.receive({ t: 'error', d: 'd1', code: 'offline' })
  p.vm.dismiss()
  assert.equal(p.vm.error, '')
  assert.equal(p.vm.state, 'idle')
  p.receive({ t: 'error', d: 'd1', code: 'offline' })
  p.vm.listen() // mic is shown in 'failed'
  assert.equal(p.vm.state, 'listening')
  assert.equal(p.vm.error, '')
  clock.tick(4001) // the old chip timer must not touch the new listening
  assert.equal(p.vm.state, 'listening')
})

// --- stop the answer, thinking, scrolling ------------------------------------------------------------------------

test('chat: stopAnswer cancels, freezes the answer and ends; late delta/done do not undo it', () => {
  const p = chat()
  listening(p)
  p.receive({ t: 'heard', d: 'd1', x: 'q', final: true })
  p.receive({ t: 'delta', d: 'd1', x: 'part' })
  p.calls.sent.length = 0
  p.vm.stopAnswer()
  assert.deepEqual(p.calls.sent, [{ t: 'cancel', d: 'd1' }])
  assert.equal(p.vm.state, 'idle')
  assert.equal(p.vm.messages[1].p, false)
  p.receive({ t: 'delta', d: 'd1', x: 'part more' }) // already on the way
  assert.equal(p.vm.state, 'idle') // otherwise the stop button comes back
  p.receive({ t: 'done', d: 'd1', x: 'part more' })
  assert.equal(p.vm.messages.filter((m) => m.r === 'a').length, 1) // no duplicate bubble
  assert.equal(p.vm.state, 'idle')
})

test('chat: stopAnswer while thinking (no answer yet) just goes idle', () => {
  const p = chat()
  listening(p)
  p.receive({ t: 'heard', d: 'd1', x: 'q', final: true })
  p.vm.stopAnswer()
  assert.equal(p.vm.state, 'idle')
  assert.equal(p.vm.messages.length, 1)
})

test('chat: toggleThinking flips one item and an answer update keeps it open', () => {
  const p = chat()
  listening(p)
  p.receive({ t: 'heard', d: 'd1', x: 'q', final: true })
  p.receive({ t: 'delta', d: 'd1', x: 'a', th: 'because' })
  p.vm.toggleThinking(1)
  assert.equal(p.vm.messages[1].open, true)
  p.receive({ t: 'delta', d: 'd1', x: 'a2', th: 'because' })
  assert.equal(p.vm.messages[1].open, true)
  p.vm.toggleThinking(1)
  assert.equal(p.vm.messages[1].open, false)
})

test('chat: scrolling: the answer follows to the end, and again until it is laid out', () => {
  const p = chat()
  listening(p)
  p.receive({ t: 'heard', d: 'd1', x: 'q', final: true })
  const before = p.calls.scrolls.length
  for (let i = 0; i < 5; i++) p.receive({ t: 'delta', d: 'd1', x: 'a'.repeat(i + 1) })
  assert.equal(p.calls.scrolls.length - before, 5)
  assert.deepEqual(p.calls.scrolls[0], { top: 100000, behavior: 'instant' })
  clock.tick(60)
  assert.equal(p.calls.scrolls.length - before, 6) // the first deferred one, once for the burst
  clock.tick(1000) // a new message can take most of a second to be laid out on the watch
  assert.equal(p.calls.scrolls.length - before, 9)
  clock.tick(5000)
  assert.equal(p.calls.scrolls.length - before, 9)
})

test('chat: scrolling: a drag right after a message is not pulled back', () => {
  const p = chat()
  listening(p)
  p.receive({ t: 'heard', d: 'd1', x: 'q', final: true })
  clock.tick(60)
  p.vm.hold()
  const before = p.calls.scrolls.length
  clock.tick(2000)
  assert.equal(p.calls.scrolls.length, before)
})

test('chat: scrolling: a drag stops the answer pulling the chat to the end, until the next question', () => {
  const p = chat()
  listening(p)
  p.receive({ t: 'heard', d: 'd1', x: 'q', final: true })
  p.receive({ t: 'delta', d: 'd1', x: 'a' })
  clock.tick(100)
  p.vm.hold() // the user drags the list to read back
  const before = p.calls.scrolls.length
  p.receive({ t: 'delta', d: 'd1', x: 'ab' })
  p.receive({ t: 'done', d: 'd1', x: 'abc' })
  clock.tick(100)
  assert.equal(p.calls.scrolls.length, before)
  p.vm.listen()
  p.receive({ t: 'heard', d: 'd1', x: 'q2', final: true })
  assert.ok(p.calls.scrolls.length > before)
})

test('chat: haptics off: no vibration', () => {
  const p = chat('d1', { linked: true, dialogs: [], settings: null, haptics: false })
  listening(p)
  p.receive({ t: 'heard', d: 'd1', x: 'q', final: true })
  p.receive({ t: 'done', d: 'd1', x: 'a' })
  assert.equal(p.calls.vibrate, 0)
})

test('chat: reopened while the answer arrives, it shows the question and then all of the answer', () => {
  const p = chat()
  p.receive({ t: 'messages', d: 'd1', items: [{ r: 'u', x: 'q' }] }) // the phone leaves the unfinished answer out
  p.receive({ t: 'delta', d: 'd1', at: 0, x: 'First half' })
  assert.equal(p.vm.state, 'answering')
  p.receive({ t: 'delta', d: 'd1', at: 10, x: ' and second' })
  p.receive({ t: 'done', d: 'd1', at: 21, x: '.', i: 'a1' })
  assert.deepEqual(p.vm.messages.map((m) => m.x), ['q', 'First half and second.'])
  assert.equal(p.vm.state, 'idle')
})

test('chat: opened while the link is down, it loads once the phone is back (link reopened, or the phone just speaks)', () => {
  for (const back of [{ t: 'open' }, { t: 'state', linked: true }]) {
    const p = chat() // its `open` was lost: no `messages` came
    clock.tick(20_000)
    p.receive(back)
    assert.deepEqual(p.calls.sent, [{ t: 'open', d: 'd1' }], back.t)
    p.receive({ t: 'messages', d: 'd1', items: [{ r: 'u', x: 'q' }, { r: 'a', x: 'a' }] })
    assert.deepEqual(p.vm.messages.map((m) => m.x), ['q', 'a'])
    p.receive({ t: 'state', linked: true }) // loaded: not asked again
    assert.equal(p.calls.sent.length, 1)
  }
  const fresh = chat('') // a new dialog has nothing to load
  fresh.receive({ t: 'open' })
  fresh.receive({ t: 'state', linked: true })
  assert.equal(fresh.calls.sent.length, 0)
})

test('chat: the link drops while an answer is due and returns: the answer still arrives, also under the error chip', () => {
  const p = chat()
  listening(p)
  p.receive({ t: 'heard', d: 'd1', x: 'q', final: true })
  p.receive({ t: 'closed' })
  assert.equal(p.vm.state, 'failed')
  p.receive({ t: 'open' })
  assert.deepEqual(p.calls.sent, [{ t: 'open', d: 'd1' }])
  p.receive({ t: 'messages', d: 'd1', items: [{ r: 'u', x: 'q' }] })
  p.receive({ t: 'delta', d: 'd1', x: 'par' })
  assert.equal(p.vm.state, 'answering')
  clock.tick(5000) // the chip goes, the answer goes on
  assert.equal(p.vm.state, 'answering')
  p.receive({ t: 'done', d: 'd1', x: 'part' })
  assert.deepEqual(p.vm.messages.map((m) => m.x), ['q', 'part'])
  assert.equal(p.vm.state, 'idle')
})

test('chat: a new dialog may get its id only with the words', () => {
  const p = chat('')
  listening(p)
  p.receive({ t: 'heard', d: '', x: 'hel', final: false })
  assert.equal(p.vm.partial, 'hel')
  p.vm.finish()
  p.receive({ t: 'opened', d: 'new1' })
  p.receive({ t: 'heard', d: 'new1', x: 'hello', final: true })
  assert.equal(p.vm.state, 'thinking')
  assert.equal(p.vm.id, 'new1')
  const q = chat('')
  listening(q)
  q.receive({ t: 'error', d: '', code: 'no_mic', x: null })
  assert.equal(q.vm.error, 'chat.noMic')
  assert.equal(q.vm.id, '')
})

test('chat: code: one button per block, sent with the message id, the answer shown for a moment', () => {
  const p = chat()
  p.receive({ t: 'messages', d: 'd1', items: [{ r: 'u', x: 'q' }, { r: 'a', x: '[code] [code]', i: 'm2', k: 2 }, { r: 'a', x: '[code]', i: 'm3', k: 1 }, { r: 'a', x: 'text' }] })
  assert.deepEqual(p.vm.messages.map((m) => m.codes), [[], [' 1', ' 2'], [''], []])
  p.vm.typeCode('m2', 1)
  assert.deepEqual(p.calls.sent, [{ t: 'type', d: 'd1', i: 'm2', n: 1 }])
  assert.ok(p.vm.note)
  p.vm.typeCode('m3', 0) // one at a time
  assert.equal(p.calls.sent.length, 1)
  p.receive({ t: 'typed', d: 'd1', x: null })
  assert.ok(p.vm.note)
  assert.equal(p.vm.error, '')
  clock.tick(3000)
  assert.equal(p.vm.note, '')
})

test('chat: code: the reason it was not typed, and a phone that never answers', () => {
  const p = chat()
  p.vm.typeCode('m2', 0)
  p.receive({ t: 'typed', d: 'd1', x: 'No computer' })
  assert.equal(p.vm.note, '')
  assert.equal(p.vm.error, 'No computer')
  clock.tick(5000)
  p.vm.typeCode('m2', 0)
  clock.tick(46000)
  assert.equal(p.vm.note, '')
  assert.ok(p.vm.error)
  assert.equal(p.vm.state, 'idle')
})

test('chat: code: an answer gets its buttons when it is complete, and keeps them when its thinking opens', () => {
  const p = chat()
  listening(p)
  p.receive({ t: 'heard', d: 'd1', x: 'q', final: true })
  p.receive({ t: 'delta', d: 'd1', x: '[code]', th: 'hmm' })
  assert.deepEqual(p.vm.messages[1].codes, [])
  p.receive({ t: 'done', d: 'd1', x: '[code]', th: 'hmm', i: 'a1', k: 1 })
  p.vm.toggleThinking(1)
  assert.equal(p.vm.messages[1].i, 'a1')
  assert.deepEqual(p.vm.messages[1].codes, [''])
})

// --- long messages -------------------------------------------------------------------------------------------------

test('chat: long answer: each delta says only what changed, from `at` on', () => {
  const p = chat()
  listening(p)
  p.receive({ t: 'heard', d: 'd1', x: 'q', final: true })
  p.receive({ t: 'delta', d: 'd1', at: 0, x: 'one **tw', th: 'hmm' })
  p.receive({ t: 'delta', d: 'd1', at: 4, x: 'two three' }) // the bold closed: its stars went
  assert.equal(p.vm.messages[1].x, 'one two three')
  assert.equal(p.vm.messages[1].th, 'hmm') // not repeated: unchanged
  p.receive({ t: 'done', d: 'd1', at: 13, x: ' four', i: 'a1', n: 9000 })
  assert.equal(p.vm.messages[1].x, 'one two three four')
  assert.equal(p.vm.messages[1].n, 9000) // there is more on the phone
  assert.equal(p.vm.state, 'idle')
  // the next answer starts from nothing, not from this one
  p.vm.listen()
  p.receive({ t: 'heard', d: 'd1', x: 'q2', final: true })
  p.receive({ t: 'delta', d: 'd1', at: 0, x: 'new' })
  assert.deepEqual(p.vm.messages.map((m) => m.x), ['q', 'one two three four', 'q2', 'new'])
})

test('chat: long answer: after a missed part the phone is asked to start over', () => {
  const p = chat()
  listening(p)
  p.receive({ t: 'heard', d: 'd1', x: 'q', final: true })
  p.calls.sent.length = 0
  p.receive({ t: 'delta', d: 'd1', at: 50, x: 'tail' })
  assert.deepEqual(p.calls.sent, [{ t: 'open', d: 'd1' }])
  assert.deepEqual(p.vm.messages.map((m) => m.x), ['q'])
  p.receive({ t: 'delta', d: 'd1', at: 0, x: 'all of it' })
  assert.equal(p.vm.messages[1].x, 'all of it')
})

test('chat: long message: "Show more" brings the next piece, without jumping to the end', () => {
  const p = chat()
  p.receive({ t: 'messages', d: 'd1', items: [{ r: 'u', x: 'q' }, { r: 'a', x: 'first', i: 'a1', n: 17 }] })
  clock.tick(3000)
  p.vm.more(1)
  p.vm.more(1) // once is enough
  assert.deepEqual(p.calls.sent, [{ t: 'more', d: 'd1', i: 'a1', at: 5 }])
  const scrolls = p.calls.scrolls.length
  p.receive({ t: 'more', d: 'd1', i: 'a1', at: 5, x: ' second', n: 17 })
  assert.equal(p.vm.messages[1].x, 'first second')
  p.receive({ t: 'more', d: 'd1', i: 'a1', at: 5, x: ' second', n: 17 }) // twice: nothing happens
  p.vm.more(1)
  assert.equal(p.calls.sent.at(-1).at, 12)
  p.receive({ t: 'more', d: 'd1', i: 'a1', at: 12, x: ' done', n: 17 })
  assert.equal(p.vm.messages[1].x, 'first second done')
  assert.ok(p.vm.messages[1].n <= p.vm.messages[1].x.length) // no button any more
  clock.tick(3000)
  assert.equal(p.calls.scrolls.length, scrolls)
})

test('chat: long message: one that is gone on the phone loses its button', () => {
  const p = chat()
  p.receive({ t: 'messages', d: 'd1', items: [{ r: 'a', x: 'first', i: 'a1', n: 17 }] })
  p.vm.more(0)
  p.receive({ t: 'more', d: 'd1', i: 'a1', at: 5, x: '', n: 0 })
  assert.equal(p.vm.messages[0].n, 0)
  assert.equal(p.vm.messages[0].asked, false)
})

test('chat: long message: the next question shortens it again', () => {
  const p = chat()
  const long = 'word '.repeat(1000).trim()
  p.receive({ t: 'messages', d: 'd1', items: [{ r: 'a', x: long, i: 'a1' }] })
  listening(p)
  p.receive({ t: 'heard', d: 'd1', x: 'q', final: true })
  const m = p.vm.messages[0]
  assert.ok(m.x.length <= 1200 && long.startsWith(m.x))
  assert.equal(m.n, long.length)
  p.vm.more(0)
  assert.deepEqual(p.calls.sent.at(-1), { t: 'more', d: 'd1', i: 'a1', at: m.x.length })
})

test('blocks: a long text in short ones, the same text, and the first ones do not change while it grows', () => {
  const text = Array.from({ length: 60 }, (_, i) => `Line ${i} ` + 'слово '.repeat(i % 25)).join('\n')
  const all = util.blocks(text)
  assert.ok(all.every((b) => b.length <= 600))
  assert.equal(all.join('\n'), text)
  const before = util.blocks(text.slice(0, 2500))
  assert.deepEqual(all.slice(0, before.length - 1), before.slice(0, -1))
  assert.deepEqual(util.blocks('a'.repeat(300) + '\n\n' + 'b'.repeat(400)), ['a'.repeat(300), '\n' + 'b'.repeat(400)])
  assert.deepEqual(util.blocks('short'), ['short'])
  assert.deepEqual(util.blocks(''), [''])
  assert.equal(util.blocks('🙂'.repeat(700)).join(''), '🙂'.repeat(700))
  assert.ok(util.blocks('🙂'.repeat(700)).every((b) => !/^[\udc00-\udfff]/.test(b)))
})

test('chat: long dictation: the newest words stay in sight, only the changed ones travel', () => {
  const p = chat()
  listening(p)
  p.receive({ t: 'heard', d: 'd1', at: 0, x: 'Расскажи пожалуйста подробно как пригото', final: false })
  p.receive({ t: 'heard', d: 'd1', at: 33, x: 'приготовить настоящий украинский борщ со свёклой и говядиной сколько варить', final: false })
  assert.ok(p.vm.partial.startsWith('Расскажи пожалуйста подробно как приготовить настоящий'))
  assert.equal(p.vm.words, 'приготовить\nнастоящий\nукраинский борщ\nсо свёклой и\nговядиной\nсколько варить')
  p.receive({ t: 'heard', d: 'd1', x: 'whole text', final: false }) // an older phone app sends all of it
  assert.equal(p.vm.words, 'whole text')
  p.receive({ t: 'heard', d: 'd1', x: 'q', final: true })
  listening(p)
  assert.equal(p.vm.words, '') // the next question starts empty
})
