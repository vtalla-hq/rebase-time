import { useEffect, useRef, useState } from 'react'
import type { Migration, MigrationRow } from '../api/client'
import { unwrap } from '../api/client'
import { usePayment, useWrite } from '../api/queries'
import { useCanWrite, useSession } from '../api/session'
import { href } from '../route'
import { customerClock, formatDate, formatLocal, formatOffset, formatSpan, formatTime, formatUtc, instant, onClock, wallClock, type Clock } from '../time'
import { ActionDialog } from '../ui/ActionDialog'
import { shortId, StateLabel } from '../ui/common'
import { Timeline } from '../ui/Timeline'
import { evidenceTitle, LATE, reasonTitle, STORED_AS } from '../words'
import { Decision } from './Decision'

const time = (ms: number, clock: Clock | null) => (clock ? formatTime(onClock(ms, clock)) : `${formatTime(ms)} UTC`)

/** The one line to read if you read nothing else. */
function verdict(row: MigrationRow, clock: Clock | null): string {
  const old = instant(row.oldDueAt)
  const before = time(old, clock)
  if (row.state === 'NEEDS_REVIEW') return `Stored to run at ${before}. What did the customer mean?`
  if (row.state === 'REJECTED') return `Left alone. It keeps its stored time, ${before}.`
  if (row.state === 'OVERTAKEN') return 'Not moved. It ran, was cancelled or was edited first.'
  if (!row.proposedDueAt) return `Runs at ${before}.`
  const due = instant(row.proposedDueAt)
  const after = time(due, clock)
  if (old === due) return `Runs at ${after}. That is right.`
  const off = `${formatSpan(old - due)} ${old > due ? 'late' : 'early'}`
  if (row.state === 'REVERTED') return `Put back to ${before}, which is ${off}.`
  if (row.state === 'MOVED' || row.state === 'VERIFIED') return `Moved from ${before} to ${after}. It would have run ${off}.`
  return `Would run at ${before}, ${off}. Move it to ${after}.`
}

function TimeRow({ title, ms, clock }: { title: string; ms: number; clock: Clock | null }) {
  return (
    <tr>
      <th scope="row">{title}</th>
      <td>
        {clock ? (
          <>
            {formatLocal(ms, clock)}
            <small>
              {clock.zoneId}, <span className="nowrap">{formatOffset(clock.offsetMin)}</span>
            </small>
          </>
        ) : (
          'Not settled'
        )}
      </td>
      <td>
        {formatDate(ms)} {formatTime(ms)}
        <small>UTC+00:00</small>
      </td>
    </tr>
  )
}

interface Props {
  row: MigrationRow
  migration: Migration
  onClose: () => void
  onDecided: (message: string) => void
}

export function RowDetail({ row, migration, onClose, onDecided }: Props) {
  const { api } = useSession()
  const canWrite = useCanWrite()
  const heading = useRef<HTMLHeadingElement>(null)
  const [undoing, setUndoing] = useState(false)
  const payment = usePayment(row.paymentId)
  const clock = customerClock(row)
  const undo = useWrite((reason: string) =>
    unwrap(
      api.POST('/api/v1/migrations/{id}/rows/{paymentId}/revert', {
        params: { path: { id: row.migrationId, paymentId: row.paymentId } },
        body: { reason },
      }),
    ),
  )

  useEffect(() => {
    heading.current?.focus({ preventScroll: true })
    heading.current?.scrollIntoView?.({ block: 'nearest' })
  }, [])

  const p = payment.data
  const history: [string, string | null | undefined][] = [
    [`Decided by ${row.decidedBy}`, row.decidedAt],
    ['Moved', row.movedAt],
    ['Checked', row.verifiedAt],
    ['Undone', row.revertedAt],
  ]

  return (
    <section
      className="detail"
      aria-labelledby="detail-title"
      onKeyDown={(e) => {
        if (e.key === 'Escape' && !undoing) onClose()
      }}
    >
      <header>
        <h2 id="detail-title" ref={heading} tabIndex={-1}>
          Payment <span className="mono">{shortId(row.paymentId)}</span>
        </h2>
        <button onClick={onClose}>Close</button>
      </header>
      <StateLabel state={row.state} />
      {p && (
        <p className="quiet">
          {p.payee}, ${(p.amountCents / 100).toFixed(2)} {p.currency}
        </p>
      )}
      <p className="verdict">{verdict(row, clock)}</p>
      <Timeline row={row} />
      {row.lateAction && <p>{LATE[row.lateAction] ?? row.lateAction}</p>}
      {row.lastError && <p className="error">Last error: {row.lastError}</p>}

      {row.state === 'NEEDS_REVIEW' &&
        (canWrite ? (
          <Decision row={row} migration={migration} onDecided={onDecided} />
        ) : (
          <p className="note">An operator has to decide. If nobody does, it runs at its stored time.</p>
        ))}

      <h3>Exact times</h3>
      <table className="times">
        <thead>
          <tr>
            <td />
            <th scope="col">Customer’s local time</th>
            <th scope="col">UTC</th>
          </tr>
        </thead>
        <tbody>
          <TimeRow title={row.proposedDueAt ? 'Before' : 'Stored'} ms={instant(row.oldDueAt)} clock={clock} />
          {row.proposedDueAt && <TimeRow title="After" ms={instant(row.proposedDueAt)} clock={clock} />}
        </tbody>
      </table>

      <h3>Why: {reasonTitle(row.reasonCode)}</h3>
      <p>{row.reason}</p>
      {row.evidence.length > 0 && (
        <>
          <ul className="evidence">
            {row.evidence.map((e, i) => (
              <li key={i}>
                <strong>{evidenceTitle(e.kind)}</strong>
                <span>{e.detail}</span>
                {(e.supports || e.points > 0) && (
                  <span className="supports">
                    {e.supports ? `Points to ${formatTime(wallClock(e.supports))}` : 'Points to no time'}
                    {e.points > 0 && `, ${e.points.toFixed(1)} points`}
                  </span>
                )}
              </li>
            ))}
          </ul>
          {row.evidence.some((e) => e.points > 0) && <p className="quiet">Each point doubles the odds of that time being the one meant.</p>}
        </>
      )}

      <h3>How it was stored</h3>
      {payment.error && <p className="quiet">Payment details did not load. {payment.error.message}</p>}
      <dl className="facts">
        {p && (
          <>
            <dt>Stored as</dt>
            <dd>{STORED_AS[p.storageCase]}</dd>
            <dt>Written</dt>
            <dd>{formatUtc(p.writtenAt)}</dd>
            <dt>Written by</dt>
            <dd>App version {p.writerAppVersion}</dd>
            <dt>Clock rules</dt>
            <dd>{p.tzdbVersion ?? 'Not recorded'}</dd>
          </>
        )}
        {history.map(
          ([label, at]) =>
            at && (
              <div key={label} className="pair">
                <dt>{label}</dt>
                <dd>{formatUtc(at)}</dd>
              </div>
            ),
        )}
        <dt>Payment ID</dt>
        <dd className="mono id">{row.paymentId}</dd>
      </dl>
      <p>
        <a href={href('/audit', { paymentId: row.paymentId })}>Audit log for this payment</a>
      </p>

      {canWrite && row.reversible && (
        <button className="danger" onClick={() => setUndoing(true)}>
          Undo this move
        </button>
      )}
      {undoing && (
        <ActionDialog title="Undo this move?" confirm="Undo this move" danger onClose={() => setUndoing(false)} onConfirm={(reason) => undo.mutateAsync(reason)}>
          <p>The payment goes back to {time(instant(row.oldDueAt), clock)}, the time it had before. This can’t be moved again in this migration.</p>
        </ActionDialog>
      )}
    </section>
  )
}
