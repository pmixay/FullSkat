// Small helpers shared by the pages (bundled into each page; no state here).

/** "now", "5 min. ago", "2 hr. ago", "yesterday", or the day as 08.12: like the main watch app's dialog list. */
export function relTime(page, at) {
  if (!at) return ''
  const diff = Date.now() - at
  if (diff < 60000) return page.$t('time.now')
  if (diff < 3600000) return page.$t('time.min', { n: Math.floor(diff / 60000) })
  const then = new Date(at)
  const now = new Date()
  if (diff < 86400000 && then.getDate() === now.getDate()) return page.$t('time.hour', { n: Math.floor(diff / 3600000) })
  const y = new Date(now.getFullYear(), now.getMonth(), now.getDate() - 1)
  if (then.getFullYear() === y.getFullYear() && then.getMonth() === y.getMonth() && then.getDate() === y.getDate()) {
    return page.$t('time.yesterday')
  }
  const dd = then.getDate() < 10 ? '0' + then.getDate() : '' + then.getDate()
  const mm = then.getMonth() < 9 ? '0' + (then.getMonth() + 1) : '' + (then.getMonth() + 1)
  return dd + '.' + mm
}

/** "45 s", "12 min", "3 h": the wait shown on a usage-limit card. */
export function waitText(sec) {
  if (sec < 90) return sec + ' s'
  if (sec < 5400) return Math.round(sec / 60) + ' min'
  return Math.round(sec / 3600) + ' h'
}

/**
 * The last [count] lines of [text], each of at most [width] characters: words still being recognised, where the newest
 * must stay in sight. Lines are filled from the start of the text, so they only move up as it grows.
 */
export function lastLines(text, width, count) {
  const lines = []
  let line = ''
  text.split(/\s+/).forEach((word) => {
    if (line && line.length + 1 + word.length > width) {
      lines.push(line)
      line = word
    } else line = line ? line + ' ' + word : word
  })
  lines.push(line)
  return lines.slice(-count).join('\n')
}

/**
 * A long text as several short ones, one under the other: while an answer grows only the last one is laid out again.
 * Each ends at a line break of the text, or (a very long line) between two words.
 */
export function blocks(text, max = 600) {
  const out = []
  let rest = text
  while (rest.length > max) {
    let end = rest.lastIndexOf('\n', max)
    while (end > 0 && rest[end - 1] === '\n') end-- // an empty line shows at the start of a block, not at its end
    if (end < max / 3) end = rest.lastIndexOf(' ', max)
    if (end < max / 3) {
      const code = rest.charCodeAt(max - 1)
      end = code >= 0xd800 && code < 0xdc00 ? max - 1 : max // not through an emoji
      out.push(rest.slice(0, end))
      rest = rest.slice(end)
    } else {
      out.push(rest.slice(0, end))
      rest = rest.slice(end + 1)
    }
  }
  out.push(rest)
  return out
}
