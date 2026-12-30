import { useState, type FormEvent } from 'react'
import { unwrap } from '../api/client'
import { isActive, useMigrations, useWrite } from '../api/queries'
import { useCanWrite, useSession } from '../api/session'
import { go, href } from '../route'
import { formatUtc } from '../time'
import { Loading, PageHeading, Problem } from '../ui/common'
import { states, statusLabel } from '../words'

function NewDryRun({ onClose }: { onClose: () => void }) {
  const { api } = useSession()
  const [error, setError] = useState('')
  const create = useWrite((body: { name: string; fromTzdb: string; toTzdb: string; batchSize: number }) => unwrap(api.POST('/api/v1/migrations', { body })))

  const submit = async (e: FormEvent<HTMLFormElement>) => {
    e.preventDefault()
    const form = new FormData(e.currentTarget)
    const value = (name: string) => String(form.get(name)).trim()
    const batchSize = Number(value('batchSize'))
    const release = /^\d{4}[a-z]+$/
    if (!value('name')) return setError('Give it a name.')
    if (!release.test(value('fromTzdb')) || !release.test(value('toTzdb'))) return setError('Releases look like 2025c.')
    if (!Number.isInteger(batchSize) || batchSize < 1 || batchSize > 10000) return setError('Batch size is 1 to 10000.')
    setError('')
    try {
      const m = await create.mutateAsync({ name: value('name'), fromTzdb: value('fromTzdb'), toTzdb: value('toTzdb'), batchSize })
      go(`/migrations/${m.id}`)
    } catch (cause) {
      setError((cause as Error).message)
    }
  }

  return (
    <form className="new-run" onSubmit={submit} noValidate aria-labelledby="new-run-title">
      <h2 id="new-run-title">New dry run</h2>
      <p>Scans every scheduled payment and says what it would move. It changes nothing.</p>
      <div className="fields">
        <label className="field wide">
          Name
          <input name="name" maxLength={200} autoFocus />
        </label>
        <label className="field">
          Oldest rules in use
          <input name="fromTzdb" placeholder="2025c" size={8} />
        </label>
        <label className="field">
          New rules
          <input name="toTzdb" placeholder="2026f" size={8} />
        </label>
        <label className="field">
          Batch size
          <input name="batchSize" type="number" min={1} max={10000} defaultValue={100} />
        </label>
      </div>
      <p role="alert" className="error">
        {error}
      </p>
      <div className="buttons">
        <button className="primary" disabled={create.isPending}>
          Start dry run
        </button>
        <button type="button" onClick={onClose}>
          Go back
        </button>
      </div>
    </form>
  )
}

export function MigrationsPage() {
  const { data, error, refetch } = useMigrations()
  const canWrite = useCanWrite()
  const [creating, setCreating] = useState(false)
  const active = data?.find(isActive)

  return (
    <>
      <div className="page-head">
        <PageHeading>Migrations</PageHeading>
        {canWrite && !creating && data && (
          <div className="buttons">
            {active && <p className="quiet" id="one-at-a-time">One at a time: finish or drop the active one first.</p>}
            <button disabled={!!active} aria-describedby={active ? 'one-at-a-time' : undefined} onClick={() => setCreating(true)}>
              New dry run
            </button>
          </div>
        )}
      </div>
      {creating && <NewDryRun onClose={() => setCreating(false)} />}
      {error && <Problem error={error} retry={() => void refetch()} />}
      {!data && !error && <Loading />}
      {data?.length === 0 && <p className="empty">No migrations yet. Start a dry run to see which payments a rule change affects.</p>}
      {!!data?.length && (
        <table role="table" className="migrations">
          <thead role="rowgroup">
            <tr role="row">
              <th role="columnheader">Migration</th>
              <th role="columnheader">Rules</th>
              <th role="columnheader">Status</th>
              <th role="columnheader" className="num">Rollout</th>
              <th role="columnheader" className="num">To move</th>
              <th role="columnheader" className="num">Moved</th>
              <th role="columnheader" className="num">Needs a person</th>
              <th role="columnheader">Started</th>
            </tr>
          </thead>
          <tbody role="rowgroup">
            {data.map((m) => (
              <tr key={m.id} role="row" className={isActive(m) ? 'active' : ''}>
                <th role="rowheader" scope="row">
                  <a className="open" href={href(`/migrations/${m.id}`)}>
                    {m.name}
                  </a>
                </th>
                <td role="cell" data-label="Rules">
                  <span className="rules-chip" translate="no">
                    <span className="old-ver">{m.fromTzdb}</span> to <span className="new-ver">{m.toTzdb}</span>
                  </span>
                </td>
                <td role="cell" data-label="Status">
                  <span className={`status-badge ${isActive(m) ? 'is-active' : m.status === 'COMPLETED' ? 'is-done' : 'is-muted'}`}>
                    {statusLabel(m)}
                  </span>
                </td>
                <td role="cell" data-label="Rollout" className="num mono">{m.rolloutPercent}%</td>
                <td role="cell" data-label="To move" className="num mono">{states(m, 'PLANNED', 'CLAIMED').toLocaleString('en-CA')}</td>
                <td role="cell" data-label="Moved" className="num mono">{states(m, 'MOVED', 'VERIFIED').toLocaleString('en-CA')}</td>
                <td role="cell" data-label="Needs a person" className="num mono">{states(m, 'NEEDS_REVIEW').toLocaleString('en-CA')}</td>
                <td role="cell" data-label="Started">
                  <span className="mono">{formatUtc(m.createdAt)}</span>
                  <small>{m.createdBy}</small>
                </td>
              </tr>
            ))}
          </tbody>
        </table>
      )}
    </>
  )
}
