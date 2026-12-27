import { useSyncExternalStore } from 'react'

/** Hash routes, so any static file server can host the console without rewrite rules. */
export type Query = Record<string, string | undefined>

export function href(path: string, query: Query = {}) {
  const q = new URLSearchParams(Object.entries(query).filter((e): e is [string, string] => !!e[1]))
  return `#${path}${q.size ? `?${q}` : ''}`
}

export function go(path: string, query: Query = {}, options: { replace?: boolean } = {}) {
  const target = href(path, query)
  if (!options.replace) window.location.hash = target
  else {
    window.history.replaceState(null, '', target)
    window.dispatchEvent(new HashChangeEvent('hashchange'))
  }
}

const subscribe = (changed: () => void) => {
  window.addEventListener('hashchange', changed)
  return () => window.removeEventListener('hashchange', changed)
}

export function useRoute() {
  const hash = useSyncExternalStore(subscribe, () => window.location.hash)
  const [path = '/', query = ''] = hash.slice(1).split('?')
  return { path: path || '/', parts: path.split('/').filter(Boolean), query: new URLSearchParams(query) }
}
