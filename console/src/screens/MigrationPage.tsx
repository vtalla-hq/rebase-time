import { useState } from 'react'
import { unwrap, type Migration, type RowState } from '../api/client'
import { useMigration, useWrite, type RowFilter } from '../api/queries'
import { useCanWrite, useSession } from '../api/session'
import { go, href } from '../route'
import { formatUtc } from '../time'
import { ActionDialog } from '../ui/ActionDialog'
import { Loading, PageHeading, Problem } from '../ui/common'
import { RebaseScrubber } from '../ui/RebaseScrubber'
import { count, standing, STATE, states, statusLabel } from '../words'
import { RowBrowser } from './RowBrowser'

type Action = 'trial' | 'continue' | 'pause' | 'cancel' | 'revert'

function Controls({ m }: { m: Migration }) {
  const { api } = useSession()
  const canWrite = useCanWrite()
  const [open, setOpen] = useState<Action | null>(null)
  const path = { params: { path: { id: m.id } } }
  const start = useWrite((percent: number) => unwrap(api.POST('/api/v1/migrations/{id}/start', { ...path, body: { percent } })))
  const pause = useWrite((reason: string) => unwrap(api.POST('/api/v1/migrations/{id}/pause', { ...path, body: { reason } })))
  const cancel = useWrite((reason: string) => unwrap(api.POST('/api/v1/migrations/{id}/cancel', { ...path, body: { reason } })))
  const revert = useWrite((reason: string) => unwrap(api.POST('/api/v1/migrations/{id}/revert', { ...path, body: { reason } })))

  if (!canWrite) return <p className="note">You have the auditor role: you can see everything and change nothing.</p>

  const close = () => setOpen(null)
  const review = states(m, 'NEEDS_REVIEW')
  const moved = states(m, 'MOVED', 'VERIFIED')
  const button = (action: Action, label: string, style = '') => (
    <button className={style} onClick={() => setOpen(action)}>
      {label}
    </button>
  )

  return (
    <div className="buttons">
      {m.status === 'READY' && button('trial', 'Run 1% trial', 'primary')}
      {m.status === 'PAUSED' && button('continue', 'Resume', 'primary')}
      {m.status === 'RUNNING' && button('pause', 'Pause', 'primary')}
      {(m.status === 'PAUSED' || m.status === 'COMPLETED') && moved > 0 && button('revert', 'Undo everything', 'danger')}
      {(m.status === 'SCANNING' || m.status === 'READY') && button('cancel', 'Drop')}

      {open === 'trial' && (
        <ActionDialog title="Run the 1% trial?" confirm="Run 1% trial" askReason={false} onClose={close} onConfirm={() => start.mutateAsync(1)}>
          <p>About 1 in 100 rows moves for real, then the migration stops so you can check them. You can undo it.</p>
        </ActionDialog>
      )}
      {open === 'continue' && (
        <ActionDialog
          title="Resume moving?"
          confirm="Resume"
          askReason={false}
          onClose={close}
          onConfirm={(_, form) => {
            const percent = Number(form.get('percent'))
            if (!Number.isInteger(percent) || percent < Math.max(1, m.rolloutPercent) || percent > 100) {
              return Promise.reject(new Error(`Give a whole number from ${Math.max(1, m.rolloutPercent)} to 100.`))
            }
            return start.mutateAsync(percent)
          }}
        >
          <label className="field">
            Move up to this share of all rows, in percent
            <input name="percent" type="number" inputMode="numeric" min={Math.max(1, m.rolloutPercent)} max={100} defaultValue={100} />
          </label>
          <p>It is at {m.rolloutPercent}% now. The share can’t go down.</p>
          {states(m, 'MOVED') > 0 && <p className="note">Payments that failed the check are checked again, unless they were accepted. If one is still wrong, moving stops again.</p>}
          {review > 0 && (
            <p className="note">
              {count(review, 'payment')} still {review === 1 ? 'needs' : 'need'} a person. At 100% the rest moves, then the migration stays open until every one is decided. Until then, each runs at its stored time.
            </p>
          )}
        </ActionDialog>
      )}
      {open === 'pause' && (
        <ActionDialog title="Pause moving?" confirm="Pause" onClose={close} onConfirm={(reason) => pause.mutateAsync(reason)}>
          <p>The current batch finishes first. Payments already moved stay moved.</p>
        </ActionDialog>
      )}
      {open === 'cancel' && (
        <ActionDialog title="Drop this migration?" confirm="Drop it" danger onClose={close} onConfirm={(reason) => cancel.mutateAsync(reason)}>
          <p>Nothing has been moved, so no payment changes. To try again you run a new scan.</p>
        </ActionDialog>
      )}
      {open === 'revert' && (
        <ActionDialog title="Undo the whole migration?" confirm="Undo everything" danger onClose={close} onConfirm={(reason) => revert.mutateAsync(reason)}>
          <p>
            Up to {count(moved, 'payment')} {moved === 1 ? 'goes' : 'go'} back to the old time. Payments that have run, been cancelled or been edited since stay as they are.
          </p>
        </ActionDialog>
      )}
    </div>
  )
}

const STEPS = ['Scan', 'Dry run', '1% trial', 'Everyone', 'Done']

function stepOf(m: Migration) {
  switch (m.status) {
    case 'SCANNING':
      return 0
    case 'READY':
      return 1
    case 'RUNNING':
    case 'PAUSED':
      return m.rolloutPercent <= 1 ? 2 : 3
    case 'COMPLETED':
      return 4
    default:
      return null
  }
}

const LEDGER: RowState[] = ['VERIFIED', 'MOVED', 'CLAIMED', 'PLANNED', 'NEEDS_REVIEW', 'REJECTED', 'OVERTAKEN', 'REVERTED', 'UNAFFECTED']

const isState = (value: string | null): value is RowState => !!value && LEDGER.includes(value as RowState)

export function MigrationPage({ id, query }: { id: string; query: URLSearchParams }) {
  const { data: m, error, refetch } = useMigration(id)
  const show = query.get('show')
  if (error && !m) return <Problem error={error} retry={() => void refetch()} />
  if (!m) return <Loading />

  const filter: RowFilter = isState(show) ? { state: show } : show === 'all' ? {} : { classification: 'REPAIRABLE' }
  const path = `/migrations/${id}`
  const step = stepOf(m)
  const present = LEDGER.filter((s) => m.counts[s])
  const affected = present.filter((s) => s !== 'UNAFFECTED')
  const current = isState(show) || show === 'all' ? show : 'repairs'
  const pick = (key: string, label: string, n?: number, state?: RowState) => (
    <li key={key}>
      <a href={href(path, { show: key === 'repairs' ? undefined : key })} aria-current={current === key ? 'true' : undefined}>
        {state && <i className={`swatch ${state}`} />}
        {label}
        {n !== undefined && <b>{n.toLocaleString('en-CA')}</b>}
      </a>
    </li>
  )

  return (
    <>
      <div className="page-head">
        <div>
          <PageHeading>{m.name}</PageHeading>
          <p className="meta-line">
            <span>
              Clock rules{' '}
              <span className="rules-chip" translate="no">
                <span className="old-ver">{m.fromTzdb}</span> to <span className="new-ver">{m.toTzdb}</span>
              </span>
            </span>
            <span>
              Scanned by {m.createdBy}, <span className="mono">{formatUtc(m.createdAt)}</span>.
            </span>
            <a href={href('/audit', { migrationId: id })}>Audit log</a>
          </p>
        </div>
        <Controls m={m} />
      </div>
      {error && <Problem error={error} retry={() => void refetch()} />}

      <div className="standing">
        {step === null ? (
          <p className="steps">
            <b>{statusLabel(m)}</b>
          </p>
        ) : (
          <ol className="steps" aria-label="Progress">
            {STEPS.map((s, i) => (
              <li key={s} aria-current={i === step ? 'step' : undefined} className={i < step ? 'past' : ''}>
                <i className="step-node" aria-hidden="true" />
                {s}
              </li>
            ))}
          </ol>
        )}
        <p role="status" className="standing-text">
          {standing(m)}
        </p>
        {m.status === 'PAUSED' && m.pauseReason && <p className="quiet">Stopped because: {m.pauseReason}</p>}
        <div className="meter" aria-hidden>
          {affected.map((s) => (
            <i key={s} className={s} style={{ flexGrow: m.counts[s] }} />
          ))}
        </div>
      </div>

      {m.status !== 'SCANNING' && (
        <>
          <RebaseScrubber migration={m} />
          <nav aria-label="Filter payments">
            <ul className="ledger">
              {pick('repairs', 'All repairs')}
              {present.map((s) => pick(s, STATE[s], m.counts[s], s))}
              {pick('all', 'Every row', states(m, ...present))}
            </ul>
          </nav>
          <RowBrowser
            key={current}
            migration={m}
            filter={filter}
            selected={query.get('row')}
            onSelect={(row) => go(path, { show: show ?? undefined, row: row ?? undefined }, { replace: true })}
            empty="No payments here."
          />
        </>
      )}
    </>
  )
}
