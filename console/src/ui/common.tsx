import { useEffect, useRef, type ReactNode } from 'react'
import type { MigrationRow } from '../api/client'
import { rowLabel } from '../words'

/** Moves focus to the new page's heading, so a screen reader announces it. */
export function PageHeading({ children }: { children: string }) {
  const ref = useRef<HTMLHeadingElement>(null)
  useEffect(() => {
    document.title = `${children} · Rebase`
    // Not on first load: focus belongs at the top of the document then.
    if (document.activeElement !== document.body) ref.current?.focus()
  }, [children])
  return (
    <h1 ref={ref} tabIndex={-1}>
      {children}
    </h1>
  )
}

export const StateLabel = ({ row }: { row: MigrationRow }) => (
  <span className="state">
    <i className={`swatch ${row.state} ${row.lastError ? 'failed' : ''}`} />
    {rowLabel(row)}
  </span>
)

export function Problem({ error, retry }: { error: Error; retry?: () => void }) {
  return (
    <div role="alert" className="problem">
      <p>{error.message}</p>
      {retry && <button onClick={retry}>Try again</button>}
    </div>
  )
}

export const Loading = ({ children = 'Loading…' }: { children?: ReactNode }) => (
  <p role="status" className="quiet">
    {children}
  </p>
)

export const shortId = (id: string) => id.slice(0, 8)
