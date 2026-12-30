import { useId, useState } from 'react'
import type { Migration } from '../api/client'
import { states } from '../words'

interface ZoneShift {
  zone: string
  short: string
  since: string
  oldOffset: string
  newOffset: string
  beforeHour: number
  afterHour: number
  align?: 'end'
}

const ZONE_SHIFTS: readonly ZoneShift[] = [
  { zone: 'America/Vancouver', short: 'Vancouver', since: '2026b', oldOffset: 'UTC-08:00', newOffset: 'UTC-07:00', beforeHour: 10, afterHour: 9 },
  { zone: 'America/Edmonton', short: 'Edmonton', since: '2026c', oldOffset: 'UTC-07:00', newOffset: 'UTC-06:00', beforeHour: 14, afterHour: 13 },
  { zone: 'America/Winnipeg', short: 'Winnipeg', since: '2026e', oldOffset: 'UTC-06:00', newOffset: 'UTC-05:00', beforeHour: 18, afterHour: 17 },
  { zone: 'America/Inuvik', short: 'Inuvik', since: '2026d', oldOffset: 'UTC-07:00', newOffset: 'UTC-06:00', beforeHour: 24, afterHour: 23, align: 'end' },
]

const MAJOR_HOURS = [0, 6, 12, 18, 24]
const MINOR_HOURS = Array.from({ length: 23 }, (_, i) => i + 1).filter((h) => h % 6 !== 0)

const pad2 = (n: number) => String(n).padStart(2, '0')

function formatInterpolated(beforeHour: number, afterHour: number, progress: number): string {
  const totalMin = Math.round((beforeHour + (afterHour - beforeHour) * progress) * 60)
  if (totalMin >= 24 * 60) return '00:00+1d'
  return `${pad2(Math.floor(totalMin / 60))}:${pad2(totalMin % 60)}`
}

/**
 * Interactive 24-hour chronometry scrubber comparing drifted UTC wall-clock times under fromTzdb
 * against rebased local times under toTzdb. Uses native radio + range inputs (no extra buttons).
 */
export function RebaseScrubber({ migration }: { migration: Migration }) {
  const id = useId()
  const [scrub, setScrub] = useState(100)
  const [dragging, setDragging] = useState(false)

  const progress = scrub / 100
  const isRebased = scrub >= 50
  const shiftMinutes = Math.round(-60 * progress)
  const activeShifts = ZONE_SHIFTS.filter((z) => z.since <= migration.toTzdb)
  const markers = activeShifts.length > 0 ? activeShifts : ZONE_SHIFTS.slice(0, 2)
  const uniqueZones = markers.filter((z, i, arr) => arr.findIndex((o) => o.zone === z.zone) === i)
  const repairTotal = states(migration, 'PLANNED', 'CLAIMED', 'MOVED', 'VERIFIED')

  return (
    <section className="scrubber" aria-labelledby={`${id}-title`}>
      <div className="scrubber-head">
        <div className="scrubber-title-group">
          <h2 id={`${id}-title`} className="scrubber-title">
            Temporal rebase preview
            <span className="rules-chip" translate="no">
              <span className="old-ver">{migration.fromTzdb}</span>
              <span aria-hidden="true">→</span>
              <span className="new-ver">{migration.toTzdb}</span>
            </span>
          </h2>
          <p className="scrubber-subtitle">
            Toggle or scrub across the 24-hour customer clock to inspect the −60 min wall-clock correction across{' '}
            {repairTotal.toLocaleString('en-CA')} repairable payments.
          </p>
        </div>

        <div className="scrubber-controls">
          <div className="seg-group" role="radiogroup" aria-label="Temporal rebase preview state">
            <label className="seg-option is-before">
              <input
                type="radio"
                name={`${id}-mode`}
                checked={scrub === 0}
                onChange={() => {
                  setDragging(false)
                  setScrub(0)
                }}
              />
              <i className="seg-dot before" aria-hidden="true" />
              <span>Before ({migration.fromTzdb} UTC)</span>
            </label>
            <label className="seg-option is-after">
              <input
                type="radio"
                name={`${id}-mode`}
                checked={scrub === 100}
                onChange={() => {
                  setDragging(false)
                  setScrub(100)
                }}
              />
              <i className="seg-dot after" aria-hidden="true" />
              <span>After ({migration.toTzdb} Rebased)</span>
            </label>
          </div>

          <label className="scrub-slider-wrap">
            <span className="sr">Scrub temporal rebase from {migration.fromTzdb} to {migration.toTzdb}</span>
            <input
              type="range"
              className="scrub-slider"
              min={0}
              max={100}
              step={1}
              value={scrub}
              aria-valuetext={`${scrub}% rebased (${shiftMinutes} minutes)`}
              onPointerDown={() => setDragging(true)}
              onPointerUp={() => setDragging(false)}
              onPointerCancel={() => setDragging(false)}
              onBlur={() => setDragging(false)}
              onChange={(e) => setScrub(Number(e.target.value))}
            />
            <span className={`scrub-readout ${isRebased ? 'is-new' : 'is-old'}`}>
              {shiftMinutes === 0 ? `0m · ${migration.fromTzdb}` : `${shiftMinutes}m · ${migration.toTzdb}`}
            </span>
          </label>
        </div>
      </div>

      <div className={`scrubber-ruler${dragging ? ' is-dragging' : ''}`} data-scrub={scrub} aria-hidden="true">
        <div className="scrubber-axis">
          {MAJOR_HOURS.map((h) => (
            <span key={h} className="scrubber-tick-label" style={{ left: `${(h / 24) * 100}%` }}>
              {pad2(h)}:00
            </span>
          ))}
        </div>

        <div className="scrubber-track">
          {MINOR_HOURS.map((h) => (
            <i key={h} className="scrubber-minor" style={{ left: `${(h / 24) * 100}%` }} />
          ))}
          {MAJOR_HOURS.map((h) => (
            <i key={h} className={`scrubber-major${h === 12 ? ' noon' : ''}`} style={{ left: `${(h / 24) * 100}%` }} />
          ))}

          {markers.map((m, idx) => {
            const leftPct = (m.afterHour / 24) * 100
            const spanPct = ((m.beforeHour - m.afterHour) / 24) * 100
            const ghostPct = (m.beforeHour / 24) * 100
            const labelPos = idx % 2 === 0 ? 'is-top' : 'is-bottom'
            const labelText = formatInterpolated(m.beforeHour, m.afterHour, progress)
            return (
              <div key={`${m.zone}-${m.afterHour}`}>
                <i className="scrubber-ghost" style={{ left: `${ghostPct}%` }} />
                <div className="scrubber-marker-slot" style={{ left: `${leftPct}%`, width: `${spanPct}%` }}>
                  <i
                    className="scrubber-bridge"
                    style={{ left: 0, right: 0, transform: `scaleX(${progress})`, opacity: progress > 0.02 ? 0.9 : 0 }}
                  />
                  <span className="scrubber-marker" style={{ inset: 0, transform: `translateX(${100 - scrub}%)` }}>
                    <i className={`scrubber-pin ${isRebased ? 'is-new' : 'is-old'}`} />
                    <span
                      className={`scrubber-pin-label ${labelPos} ${isRebased ? 'is-new' : 'is-old'}`}
                      style={m.align === 'end' ? { translate: '-85% 0' } : undefined}
                    >
                      {labelText}
                    </span>
                  </span>
                </div>
              </div>
            )
          })}
        </div>
      </div>

      <div className="scrubber-zones">
        <div className="scrubber-zone-list">
          {uniqueZones.map((z) => (
            <span key={z.zone} className="scrubber-zone-item mono" translate="no">
              <span>{z.short}</span>
              <span className="quiet">{isRebased ? z.newOffset : z.oldOffset}</span>
            </span>
          ))}
        </div>
        <span>Hollow amber marks drifted {migration.fromTzdb} UTC; solid cyan marks rebased {migration.toTzdb} wall clock.</span>
      </div>
    </section>
  )
}
