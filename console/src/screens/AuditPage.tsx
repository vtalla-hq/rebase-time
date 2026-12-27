import { useState, type FormEvent } from 'react'
import type { AuditEntry } from '../api/client'
import { useAudit, useMigrations } from '../api/queries'
import { go, href } from '../route'
import { formatUtc, withPlainTimes } from '../time'
import { Loading, PageHeading, Problem, shortId } from '../ui/common'
import { actionTitle } from '../words'

const FIELD: Record<string, string> = { dueAt: 'Due', tzdbVersion: 'Clock rules', percent: 'Rollout %', lastError: 'Check found', status: 'Status', occurrenceNo: 'Occurrence', rowVersion: 'Row version' }

const say = (v: unknown) => {
  if (v === null || v === undefined) return 'none'
  if (typeof v === 'string') return withPlainTimes(v)
  return typeof v === 'object' ? JSON.stringify(v) : String(v)
}

function Change({ entry }: { entry: AuditEntry }) {
  const [before, after] = [entry.oldValue ?? {}, entry.newValue ?? {}] as Record<string, unknown>[]
  const fields = [...new Set([...Object.keys(before!), ...Object.keys(after!)])].filter((f) => say(before![f]) !== say(after![f]))
  if (!fields.length) return <span className="quiet">None</span>
  return (
    <dl className="change">
      {fields.map((f) => (
        <div key={f}>
          <dt>{FIELD[f] ?? f}</dt>
          <dd>
            {/* Struck through only if something took its place. */}
            {entry.oldValue && (entry.newValue ? <del>{say(before![f])}</del> : say(before![f]))} {entry.newValue && <ins>{say(after![f])}</ins>}
          </dd>
        </div>
      ))}
    </dl>
  )
}

const UUID = /^[0-9a-f]{8}(-[0-9a-f]{4}){3}-[0-9a-f]{12}$/i

export function AuditPage({ query }: { query: URLSearchParams }) {
  const migrationId = query.get('migrationId') ?? undefined
  const paymentId = query.get('paymentId') ?? undefined
  const migrations = useMigrations()
  const log = useAudit({ migrationId, paymentId })
  const [error, setError] = useState('')
  const entries = log.data?.pages.flatMap((p) => p.items) ?? []

  const search = (e: FormEvent<HTMLFormElement>) => {
    e.preventDefault()
    const form = new FormData(e.currentTarget)
    const payment = String(form.get('paymentId')).trim()
    if (payment && !UUID.test(payment)) return setError('Paste the whole payment ID. The short form is not enough.')
    setError('')
    go('/audit', { migrationId: String(form.get('migrationId')), paymentId: payment })
  }

  return (
    <>
      <div className="page-head">
        <div>
          <PageHeading>Audit log</PageHeading>
          <p>Every change, who made it and why, newest first. Entries can be added but not edited.</p>
        </div>
      </div>
      <form className="fields filter" onSubmit={search} key={`${migrationId} ${paymentId} ${migrations.isSuccess}`} noValidate>
        <label className="field">
          Migration
          <select name="migrationId" defaultValue={migrationId ?? ''}>
            <option value="">All</option>
            {migrations.data?.map((m) => (
              <option key={m.id} value={m.id}>
                {m.name}
              </option>
            ))}
          </select>
        </label>
        <label className="field wide">
          Payment ID
          <input name="paymentId" className="mono" defaultValue={paymentId ?? ''} aria-describedby="audit-error" />
        </label>
        <button>Show</button>
        {(migrationId || paymentId) && <a href={href('/audit')}>Show everything</a>}
        <p id="audit-error" role="alert" className="error">
          {error}
        </p>
      </form>
      {log.error && <Problem error={log.error} retry={() => void log.refetch()} />}
      {log.isPending && <Loading />}
      {log.data && !entries.length && <p className="empty">No entries match.</p>}
      {entries.length > 0 && (
        <table role="table" className="audit">
          <thead role="rowgroup">
            <tr role="row">
              <th role="columnheader">When</th>
              <th role="columnheader">Who</th>
              <th role="columnheader">What</th>
              <th role="columnheader">Change</th>
              <th role="columnheader">Reason</th>
              <th role="columnheader">Approved by</th>
            </tr>
          </thead>
          <tbody role="rowgroup">
            {entries.map((e) => (
              <tr key={e.id} role="row">
                <td role="cell" className="when">{formatUtc(e.at)}</td>
                <td role="cell" data-label="Who">{e.actor}</td>
                <td role="cell" className="what">
                  <b>{actionTitle(e.action)}</b>
                  {e.paymentId && (
                    <a className="mono" href={href('/audit', { paymentId: e.paymentId })} aria-label={`Payment ${shortId(e.paymentId)}, all entries`}>
                      {shortId(e.paymentId)}
                    </a>
                  )}
                </td>
                <td role="cell" data-label="Change"><Change entry={e} /></td>
                <td role="cell" data-label="Reason">{e.reason}</td>
                <td role="cell" data-label="Approved by">{e.approvedBy ?? <span className="quiet">None</span>}</td>
              </tr>
            ))}
          </tbody>
        </table>
      )}
      {log.hasNextPage && (
        <button className="more" disabled={log.isFetchingNextPage} onClick={() => void log.fetchNextPage()}>
          {log.isFetchingNextPage ? 'Loading…' : 'Show older'}
        </button>
      )}
    </>
  )
}
