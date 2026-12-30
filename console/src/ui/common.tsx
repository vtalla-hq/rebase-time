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

/** Chronometry mark echoing Rebase's core encoding: hollow amber (old) shifted to solid cyan (rebased). */
export function BrandMark() {
  return (
    <svg className="brand-mark" viewBox="0 0 24 24" fill="none" aria-hidden="true">
      <rect x="1" y="1" width="22" height="22" rx="4" stroke="var(--rule)" strokeWidth="1.5" fill="var(--surface-inset)" />
      <line x1="8" y1="12" x2="15.5" y2="12" stroke="var(--new)" strokeWidth="2" />
      <circle cx="16.5" cy="12" r="3.2" stroke="var(--old)" strokeWidth="1.8" fill="var(--surface-inset)" />
      <circle cx="7.5" cy="12" r="3.2" fill="var(--new)" />
    </svg>
  )
}
