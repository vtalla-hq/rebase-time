import { useEffect, useRef, useState } from 'react'
import type { Migration, MigrationRow } from '../api/client'
import { isWorking, useRows, type RowFilter } from '../api/queries'
import { customerClock, dayNote, formatDate, formatOffset, formatTime, instant, onClock, shownDay, wallClock } from '../time'
import { Loading, Problem, shortId, StateLabel } from '../ui/common'
import { DayStrip } from '../ui/Timeline'
import { reasonTitle } from '../words'
import { RowDetail } from './RowDetail'

function Row({ row, selected, onSelect }: { row: MigrationRow; selected: boolean; onSelect: () => void }) {
  const clock = customerClock(row)
  const old = instant(row.oldDueAt)
  const due = row.proposedDueAt ? instant(row.proposedDueAt) : null
  const day = shownDay(row)
  const readings = [...new Set(row.candidates.map((c) => formatTime(wallClock(c.local)) + dayNote(wallClock(c.local), day)))]
  const show = (ms: number) => (clock ? formatTime(onClock(ms, clock)) + dayNote(onClock(ms, clock), day) : `${formatTime(ms)} UTC${dayNote(ms, day)}`)
  return (
    <tr role="row" className={selected ? 'selected' : ''}>
      <th role="rowheader" scope="row" className="c-id">
        <button id={`row-${row.paymentId}`} className="open mono" aria-expanded={selected} onClick={onSelect}>
          {shortId(row.paymentId)}
        </button>
      </th>
      <td role="cell" className="c-day">
        {formatDate(day)}
        <small>{clock ? `${clock.zoneId}, ${formatOffset(clock.offsetMin)}` : 'Zone not settled'}</small>
      </td>
      <td role="cell" className="c-before">
        {show(old)}
      </td>
      <td role="cell" className={`c-after ${due === null ? 'open-question' : due === old ? 'same' : ''}`}>
        {due === null ? (readings.length ? `${readings.join(' or ')}?` : 'Unknown') : due === old ? 'No change' : show(due)}
      </td>
      <td role="cell" className="c-strip">
        <DayStrip row={row} />
      </td>
      <td role="cell" className="c-why">
        {reasonTitle(row.reasonCode)}
      </td>
      <td role="cell" className="c-state">
        <StateLabel row={row} />
      </td>
    </tr>
  )
}

interface Props {
  migration: Migration
  filter: RowFilter
  selected: string | null
  onSelect: (paymentId: string | null) => void
  empty: string
}

/** A list with a detail panel beside it; on a phone the panel takes the list's place. */
export function RowBrowser({ migration, filter, selected, onSelect, empty }: Props) {
  const rows = useRows(migration.id, filter, isWorking(migration))
  const { refetch } = rows
  // The list polls only while work is going on, so the last changes need one more look when it stops.
  const progress = `${migration.status} ${JSON.stringify(migration.counts)}`
  const seen = useRef(progress)
  useEffect(() => {
    if (seen.current === progress) return
    seen.current = progress
    void refetch()
  }, [progress, refetch])
  const [message, setMessage] = useState('')
  const items = rows.data?.pages.flatMap((p) => p.items) ?? []
  const row = items.find((r) => r.paymentId === selected)

  const close = () => {
    const id = selected
    onSelect(null)
    // After the list is back on screen; on a phone it was hidden.
    requestAnimationFrame(() => document.getElementById(`row-${id}`)?.focus())
  }

  const decided = (done: string) => {
    if (filter.state !== 'NEEDS_REVIEW') {
      setMessage(done)
      return
    }
    // The row is about to leave this list, so step to its neighbour.
    const at = items.findIndex((r) => r.paymentId === selected)
    const next = items[at + 1] ?? items[at - 1]
    setMessage(next ? `${done} Next payment opened.` : `${done} That was the last one.`)
    onSelect(next?.paymentId ?? null)
  }

  if (rows.isPending) return <Loading>Loading payments…</Loading>
  if (rows.error && !rows.data) return <Problem error={rows.error} retry={() => void rows.refetch()} />

  return (
    <>
      <p role="status" className="announce">
        {message}
      </p>
      <div className={`split ${row ? 'has-detail' : ''}`}>
        <div className="list">
          {items.length === 0 ? (
            <p className="empty">{empty}</p>
          ) : (
            <table role="table" className="rows" aria-label="Payments">
              <thead role="rowgroup">
                <tr role="row">
                  <th role="columnheader">Payment</th>
                  <th role="columnheader">Customer’s day</th>
                  <th role="columnheader">Before</th>
                  <th role="columnheader">After</th>
                  <th role="columnheader" className="c-strip">
                    <span className="sr">Position in the day</span>
                    <span className="hours" aria-hidden>
                      <span>00</span>
                      <span>06</span>
                      <span>12</span>
                      <span>18</span>
                      <span>24</span>
                    </span>
                  </th>
                  <th role="columnheader" className="c-why">
                    Why
                  </th>
                  <th role="columnheader">State</th>
                </tr>
              </thead>
              <tbody role="rowgroup">
                {items.map((r) => (
                  <Row key={r.paymentId} row={r} selected={r.paymentId === selected} onSelect={() => onSelect(r.paymentId)} />
                ))}
              </tbody>
            </table>
          )}
          {rows.hasNextPage && (
            <button className="more" disabled={rows.isFetchingNextPage} onClick={() => void rows.fetchNextPage()}>
              {rows.isFetchingNextPage ? 'Loading…' : `Show more (${items.length} so far)`}
            </button>
          )}
        </div>
        {row && <RowDetail key={row.paymentId} row={row} migration={migration} onClose={close} onDecided={decided} />}
      </div>
    </>
  )
}
