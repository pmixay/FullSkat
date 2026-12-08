// Speaking a question, the headset way: Redmi Watch 6 has no recorder API for quick apps (@system.record is
// documented for Xiaomi Watch S5 only), but the watch is the phone's Bluetooth hands-free headset for calls. So the
// watch only says start and stop; the phone opens the watch's call audio, records the watch microphone itself,
// recognises the words and sends them back (`level` while listening, `heard` with the words).

/** Starts listening for [dialogId] ("" = a new dialog; the phone answers `opened` with its id). */
export function start(link, dialogId) {
  link.send({ t: 'listen', d: dialogId, via: 'headset' })
}

/** Done speaking: what was heard becomes the question. */
export function stop(link, dialogId) {
  link.send({ t: 'stop', d: dialogId })
}

/** Nothing is asked (also stops an answer that is arriving). */
export function cancel(link, dialogId) {
  link.send({ t: 'cancel', d: dialogId })
}
