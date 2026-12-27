import { useId, useRef, useState, type FormEvent } from 'react'
import { unwrap, type Migration, type MigrationRow } from '../api/client'
import { useWrite } from '../api/queries'
import { useSession } from '../api/session'
import { candidateClock, formatDate, formatOffset, formatTime, instant, parseOffset, toIso, wallClock } from '../time'
import { optionLetter } from '../ui/Timeline'

interface Props {
  row: MigrationRow
  migration: Migration
  onDecided: (message: string) => void
}

/** The reviewer picks a reading, or says to leave the payment alone. Nothing is picked for them. */
export function Decision({ row, migration, onDecided }: Props) {
  const { api } = useSession()
  const id = useId()
  const form = useRef<HTMLFormElement>(null)
  const [choice, setChoice] = useState<number | 'other' | null>(null)
  const [wall, setWall] = useState('')
  const [offset, setOffset] = useState('')
  const [error, setError] = useState('')
  const decide = useWrite((body: { decision: 'APPROVE' | 'REJECT'; dueAt?: string; reason: string }) =>
    unwrap(
      api.POST('/api/v1/migrations/{id}/rows/{paymentId}/decision', {
        params: { path: { id: row.migrationId, paymentId: row.paymentId } },
        body,
      }),
    ),
  )

  if (!['READY', 'RUNNING', 'PAUSED'].includes(migration.status)) {
    return <p className="note">This migration no longer takes decisions, so the payment runs at its stored time.</p>
  }

  const offsetMin = parseOffset(offset)
  const other = wall && offsetMin !== null ? wallClock(wall) - offsetMin * 60_000 : null
  const dueAt = choice === 'other' ? other && toIso(other) : choice === null ? null : row.candidates[choice]?.correctedUtc

  const send = async (decision: 'APPROVE' | 'REJECT') => {
    const reason = String(new FormData(form.current!).get('reason')).trim()
    if (decision === 'APPROVE' && !dueAt) {
      setError(choice === 'other' ? 'Give the date, the time and an offset like -07:00.' : 'Pick the time the customer meant.')
      return
    }
    if (!reason) {
      setError('Write a reason. It goes in the audit log.')
      return
    }
    setError('')
    try {
      await decide.mutateAsync({ decision, reason, ...(decision === 'APPROVE' && dueAt ? { dueAt } : {}) })
      onDecided(decision === 'APPROVE' ? 'Time approved.' : 'Left alone.')
    } catch (cause) {
      setError((cause as Error).message)
    }
  }

  // One tab stop for the group, arrows inside it. Browsers do this too, but Chromium sometimes
  // stepped to the second unpicked option instead of leaving the group.
  const usable = row.candidates.findIndex((c) => c.correctedUtc)
  const tabStop = choice ?? (usable === -1 ? 'other' : usable)

  const offsets = [...new Set(row.candidates.map(candidateClock).flatMap((c) => (c ? [formatOffset(c.offsetMin).slice(3)] : [])))]

  return (
    <form
      ref={form}
      className="decision"
      noValidate
      onSubmit={(e: FormEvent) => {
        e.preventDefault()
        void send('APPROVE')
      }}
    >
      <fieldset>
        <legend>What time did the customer mean?</legend>
        {row.candidates.map((c, i) => {
          const clock = candidateClock(c)
          const same = c.correctedUtc && instant(c.correctedUtc) === instant(row.oldDueAt)
          return (
            <label key={`${c.zoneId} ${c.local}`} className="choice">
<input type="radio" name="time" disabled={!c.correctedUtc} checked={choice === i} tabIndex={tabStop === i ? 0 : -1} onChange={() => setChoice(i)} />
              <span>
                <b>
                  {optionLetter(i)}. {formatTime(wallClock(c.local))}
                </b>{' '}
                {formatDate(wallClock(c.local))}
                <small>
                  {c.zoneId}
                  {clock && `, ${formatOffset(clock.offsetMin)}`}
                </small>
                <small>
                  {!c.correctedUtc
                    ? 'The new rules skip or repeat this time, so pick another.'
                    : same
                      ? `Keeps the stored time, ${formatTime(instant(c.correctedUtc))} UTC`
                      : `Moves it to ${formatTime(instant(c.correctedUtc))} UTC`}
                  {c.score > 0 && `. Evidence: ${c.score.toFixed(1)} points`}
                </small>
              </span>
            </label>
          )
        })}
        <label className="choice">
          <input type="radio" name="time" checked={choice === 'other'} tabIndex={tabStop === 'other' ? 0 : -1} onChange={() => setChoice('other')} />
          <b>Another time</b>
        </label>
        {choice === 'other' && (
          <div className="other">
            <label className="field">
              Local date and time
              <input type="datetime-local" value={wall} onChange={(e) => setWall(e.target.value)} />
            </label>
            <label className="field">
              Offset from UTC
              <input value={offset} onChange={(e) => setOffset(e.target.value)} placeholder="-07:00" list={`${id}-offsets`} size={8} />
            </label>
            <datalist id={`${id}-offsets`}>
              {offsets.map((o) => (
                <option key={o} value={o} />
              ))}
            </datalist>
            <output>{other === null ? '' : `= ${formatDate(other)} ${formatTime(other)} UTC`}</output>
          </div>
        )}
      </fieldset>
      <label className="field">
        Reason, for the audit log
        <textarea name="reason" rows={2} maxLength={500} aria-describedby={`${id}-error`} />
      </label>
      <p id={`${id}-error`} role="alert" className="error">
        {error}
      </p>
      <div className="buttons">
        <button type="submit" className="primary" disabled={decide.isPending}>
          Approve this time
        </button>
        <button type="button" disabled={decide.isPending} onClick={() => void send('REJECT')}>
          Leave it alone
        </button>
      </div>
      <p className="quiet">Left alone, it runs at the stored time. Approved times move with the next batch.</p>
    </form>
  )
}
