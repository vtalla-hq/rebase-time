import type { MigrationRow } from '../api/client'
import { candidateClock, customerClock, formatTime, formatOffset, HOUR, instant, onClock, shownDay, wallClock, type Clock } from '../time'

export const optionLetter = (i: number) => String.fromCharCode(65 + i)

interface Mark {
  title: string
  ms: number
  clock: Clock | null
  kind: 'before' | 'after' | 'option'
}

export function marksOf(row: MigrationRow): Mark[] {
  const clock = customerClock(row)
  const marks: Mark[] = [{ title: row.proposedDueAt ? 'Before' : 'Stored', ms: instant(row.oldDueAt), clock, kind: 'before' }]
  if (row.proposedDueAt) return [...marks, { title: 'After', ms: instant(row.proposedDueAt), clock, kind: 'after' }]
  row.candidates.forEach((c, i) => {
    if (c.correctedUtc) marks.push({ title: optionLetter(i), ms: instant(c.correctedUtc), clock: candidateClock(c), kind: 'option' })
  })
  return marks
}

const sameClock = (a: Clock | null, b: Clock | null) => a?.zoneId === b?.zoneId && a?.offsetMin === b?.offsetMin

/** One lane per moment on a shared scale: the customer's clock on top, UTC underneath. */
export function Timeline({ row }: { row: MigrationRow }) {
  const marks = marksOf(row)
  const times = marks.map((m) => m.ms)
  // Room for a label on either side, however far apart the times are.
  const pad = Math.max(HOUR, (Math.max(...times) - Math.min(...times)) / 4)
  const from = Math.floor((Math.min(...times) - pad) / HOUR) * HOUR
  const to = Math.ceil((Math.max(...times) + pad) / HOUR) * HOUR
  const step = Math.max(1, Math.ceil((to - from) / HOUR / 5)) * HOUR
  const ticks = Array.from({ length: Math.floor((to - from) / step) + 1 }, (_, i) => from + i * step)
  const left = (ms: number) => `${((ms - from) / (to - from)) * 100}%`
  const clocks = marks.map((m) => m.clock).filter((c) => c !== null)
  const shared = clocks.length && clocks.every((c) => sameClock(c, clocks[0]!)) ? clocks[0]! : null
  const [before, after] = marks
  // Of a pair, the earlier label sits left and the later right, clear of the line between them.
  const flip = (m: Mark) => (before && after?.kind === 'after' && before.ms !== after.ms ? m.ms < (before.ms + after.ms) / 2 : (m.ms - from) / (to - from) > 0.55)
  const gridlines = ticks.map((t) => <i key={t} className="grid" style={{ left: left(t) }} />)

  const axis = (label: string, format: (t: number) => string) => (
    <div className="lane axis" aria-hidden>
      <span className="lane-title">{label}</span>
      <div className="track">
        {ticks.map((t) => (
          <span key={t} className="tick" style={{ left: left(t) }}>
            {format(t)}
          </span>
        ))}
      </div>
    </div>
  )

  return (
    <figure className="timeline">
      <figcaption>
        {shared ? `Customer’s clock, ${shared.zoneId}, ${formatOffset(shared.offsetMin)}` : 'Each time on its own zone’s clock'}
      </figcaption>
      {shared && axis('Local', (t) => formatTime(onClock(t, shared)))}
      <ul>
        {marks.map((m) => (
          <li key={m.title} className={`lane ${m.kind}`}>
            <span className="lane-title">{m.title}</span>
            <div className="track">
              {gridlines}
              {m.kind === 'after' && before && after && before.ms !== after.ms && (
                <i
                  className="shift"
                  style={{ left: left(Math.min(before.ms, after.ms)), width: `${(Math.abs(before.ms - after.ms) / (to - from)) * 100}%` }}
                />
              )}
              <span className={`mark ${flip(m) ? 'flip' : ''}`} style={{ left: left(m.ms) }}>
                <i className={`dot ${m.kind}`} />
                <span className="mark-time">
                  {m.clock ? formatTime(onClock(m.ms, m.clock)) : `${formatTime(m.ms)} UTC`}
                  {!shared && m.clock && <small>{m.clock.zoneId.replace(/^.*\//, '').replaceAll('_', ' ')}</small>}
                </span>
              </span>
            </div>
          </li>
        ))}
      </ul>
      {axis('UTC', formatTime)}
    </figure>
  )
}

/** The same marks on a midnight-to-midnight day, small enough for a table. The columns say it in text.
 * A time on the day before or after sits at that edge. */
export function DayStrip({ row }: { row: MigrationRow }) {
  const clock = customerClock(row)
  const day = shownDay(row)
  const before = clock && onClock(instant(row.oldDueAt), clock)
  const after = clock && row.proposedDueAt ? onClock(instant(row.proposedDueAt), clock) : null
  const pct = (wall: number) => Math.min(1, Math.max(0, (wall - day) / (24 * HOUR))) * 100
  const at = (wall: number) => ({ left: `${pct(wall)}%` })
  const options = row.proposedDueAt ? [] : [...new Set(row.candidates.map((c) => c.local))]
  const showShift = before !== null && after !== null && before !== after && !options.length
  const shiftLeft = showShift ? Math.min(pct(before), pct(after)) : 0
  const shiftWidth = showShift ? Math.abs(pct(before) - pct(after)) : 0
  return (
    <div className="strip" aria-hidden>
      <i className="grid" style={{ left: '25%' }} />
      <i className="grid noon" style={{ left: '50%' }} />
      <i className="grid" style={{ left: '75%' }} />
      {showShift && shiftWidth > 0 && <i className="strip-shift" style={{ left: `${shiftLeft}%`, width: `${shiftWidth}%` }} />}
      {before !== null && before !== after && !options.length && <i className="dot before" style={at(before)} />}
      {after !== null && <i className="dot after" style={at(after)} />}
      {options.map((local) => (
        <i key={local} className="dot option" style={at(wallClock(local))} />
      ))}
    </div>
  )
}
