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
