import { useEffect, useRef, useState, type ReactNode } from 'react'
import { href } from '../route'
import { BrandMark } from '../ui/common'
import './FrontPage.css'

/**
 * Benchmark and chaos figures from docs/RESULTS.md (row-1000 run) and README.md.
 * Update this object when a new run finishes.
 */
const RESULTS = {
  totalPayments: 528_000,
  stalePayments: 128_477,
  repaired: {
    rebase: 97_367,
    sqlCutoff: 87_242,
    sqlOneLine: 124_744,
  },
  goodMadeWrong: {
    rebase: 67,
    sqlCutoff: 1_001,
    sqlOneLine: 174_685,
  },
  stillWrongIfNoAction: {
    rebase: 31_177,
    sqlCutoff: 42_236,
    sqlOneLine: 178_418,
  },
  sentToReview: {
    rebase: 58_134,
    sqlCutoff: 0,
    sqlOneLine: 0,
  },
  // README.md rounds 58,134 - 30,776 (= 27,358 in docs/RESULTS.md) to 27,000.
  reviewWereFineAlready: 27_000,
  kills: 1_000,
  doubleRuns: 0,
  missedRuns: 0,
  lostBookings: 0,
  latePolicy: 4_979,
} as const

const REPO_URL = 'https://github.com/vtalla-hq/rebase-time'
const RESULTS_URL = `${REPO_URL}/blob/main/docs/RESULTS.md`

const fmt = (n: number) => n.toLocaleString('en-CA')

// Eight-hour daytime window in January 2027 under permanent UTC-07:00 in Vancouver.
// 09:00 Vancouver (16:00 UTC) sits at 37.5%; 10:00 Vancouver (17:00 UTC) sits at 50%.
const START_LOCAL_HOUR = 6
const SPAN_HOURS = 8
const OFFSET_HOURS = 7
const STORED_LOCAL_HOUR = 10
const RIGHT_LOCAL_HOUR = 9

const HOURS = Array.from({ length: SPAN_HOURS + 1 }, (_, i) => START_LOCAL_HOUR + i)
const pad2 = (h: number) => `${String(h).padStart(2, '0')}:00`
const pct = (hour: number) => `${((hour - START_LOCAL_HOUR) / SPAN_HOURS) * 100}%`

// jsdom, which runs the unit tests, has no matchMedia.
const prefersReducedMotion = () => !!window.matchMedia?.('(prefers-reduced-motion: reduce)').matches

function DayTimeline() {
  const [moved, setMoved] = useState(() => prefersReducedMotion())
  const [instant, setInstant] = useState(false)
  const timerRef = useRef<number | null>(null)
  const rafRef = useRef<number | null>(null)

  const clearTimers = () => {
    if (timerRef.current !== null) window.clearTimeout(timerRef.current)
    if (rafRef.current !== null) window.cancelAnimationFrame(rafRef.current)
    timerRef.current = null
    rafRef.current = null
  }

  useEffect(() => {
    if (prefersReducedMotion()) return
    // Brief pause at the stored time so the eye registers 10:00 / 17:00 UTC before the move.
    timerRef.current = window.setTimeout(() => setMoved(true), 320)
    return clearTimers
  }, [])

  const replay = () => {
    clearTimers()
    setInstant(true)
    setMoved(false)
    rafRef.current = window.requestAnimationFrame(() => {
      rafRef.current = window.requestAnimationFrame(() => {
        setInstant(false)
        timerRef.current = window.setTimeout(() => setMoved(true), 160)
      })
    })
  }

  const rightPct = pct(RIGHT_LOCAL_HOUR)
  const storedPct = pct(STORED_LOCAL_HOUR)
  const spanPct = `${((STORED_LOCAL_HOUR - RIGHT_LOCAL_HOUR) / SPAN_HOURS) * 100}%`

  return (
    <figure className="front-panel front-timeline" aria-labelledby="timeline-caption">
      <div className="front-timeline-head">
        <figcaption id="timeline-caption">
          One payment in January 2027, America/Vancouver (UTC-07:00)
        </figcaption>
        <button type="button" className="front-replay" onClick={replay}>
          Replay move
        </button>
      </div>

      <div
        className={`front-ruler${moved ? ' is-moved' : ''}${instant ? ' is-instant' : ''}`}
        data-state={moved ? 'moved' : 'stored'}
        aria-hidden="true"
      >
        <div className="front-axis">
          <span className="front-axis-name">Vancouver</span>
          <div className="front-axis-ticks">
            {HOURS.map((h) => (
              <span key={h} className={`front-tick${h % 2 !== 0 ? ' is-odd' : ''}`} style={{ left: pct(h) }}>
                {pad2(h)}
              </span>
            ))}
          </div>
        </div>

        <div className="front-track-row">
          <span className="front-axis-name front-axis-spacer" />
          <div className="front-track">
            {HOURS.map((h) => (
              <i key={h} className={`grid${h === 12 ? ' noon' : ''}`} style={{ left: pct(h) }} />
            ))}

            <span className="front-span" style={{ left: rightPct, width: spanPct }}>
              <i className="front-shift" />
              <span className="front-mover">
                <i className="front-dot front-dot-new" data-testid="payment-mark" />
              </span>
            </span>

            <span className="front-anchor" style={{ left: storedPct }}>
              <i className="front-dot front-dot-old" />
              <span className="front-callout front-callout-old">
                <strong>10:00</strong>
                <small className="mono">17:00 UTC</small>
              </span>
            </span>

            <span className="front-anchor" style={{ left: rightPct }}>
              <span className="front-callout front-callout-new">
                <strong>09:00</strong>
                <small className="mono">16:00 UTC</small>
              </span>
            </span>
          </div>
        </div>

        <div className="front-axis">
          <span className="front-axis-name">UTC</span>
          <div className="front-axis-ticks">
            {HOURS.map((h) => (
              <span key={h} className={`front-tick mono${h % 2 !== 0 ? ' is-odd' : ''}`} style={{ left: pct(h) }}>
                {pad2(h + OFFSET_HOURS)}
              </span>
            ))}
          </div>
        </div>
      </div>

      <ul className="front-legend">
        <li>
          <i className="front-swatch front-swatch-old" aria-hidden="true" />
          <span>
            Saved as <span className="mono nowrap">17:00 UTC</span>: now <strong>10:00 in Vancouver</strong>
          </span>
        </li>
        <li>
          <i className="front-swatch front-swatch-new" aria-hidden="true" />
          <span>
            Repaired to <span className="mono nowrap">16:00 UTC</span>: <strong>09:00 in Vancouver</strong>
          </span>
        </li>
      </ul>
    </figure>
  )
}

interface BarRow {
  method: string
  count: number
  tone: 'rebase' | 'baseline' | 'review'
}

interface BarGroup {
  heading: string
  rows: BarRow[]
}

const MAX_BAR = Math.max(
  RESULTS.goodMadeWrong.rebase,
  RESULTS.goodMadeWrong.sqlCutoff,
  RESULTS.goodMadeWrong.sqlOneLine,
  RESULTS.stillWrongIfNoAction.rebase,
  RESULTS.stillWrongIfNoAction.sqlCutoff,
  RESULTS.stillWrongIfNoAction.sqlOneLine,
  RESULTS.sentToReview.rebase,
)

const EVIDENCE_GROUPS: BarGroup[] = [
  {
    heading: 'Repaired correctly',
    rows: [
      { method: 'Rebase', count: RESULTS.repaired.rebase, tone: 'rebase' },
      { method: 'SQL with a cutoff date', count: RESULTS.repaired.sqlCutoff, tone: 'baseline' },
      { method: 'One-line SQL shift', count: RESULTS.repaired.sqlOneLine, tone: 'baseline' },
    ],
  },
  {
    heading: 'Good payments made wrong',
    rows: [
      { method: 'Rebase', count: RESULTS.goodMadeWrong.rebase, tone: 'rebase' },
      { method: 'SQL with a cutoff date', count: RESULTS.goodMadeWrong.sqlCutoff, tone: 'baseline' },
      { method: 'One-line SQL shift', count: RESULTS.goodMadeWrong.sqlOneLine, tone: 'baseline' },
    ],
  },
  {
    heading: 'Still at the wrong time if nobody acts',
    rows: [
      { method: 'Rebase', count: RESULTS.stillWrongIfNoAction.rebase, tone: 'rebase' },
      { method: 'SQL with a cutoff date', count: RESULTS.stillWrongIfNoAction.sqlCutoff, tone: 'baseline' },
      { method: 'One-line SQL shift', count: RESULTS.stillWrongIfNoAction.sqlOneLine, tone: 'baseline' },
    ],
  },
  {
    heading: 'Sent to a person for review',
    rows: [
      { method: 'Rebase', count: RESULTS.sentToReview.rebase, tone: 'review' },
      { method: 'SQL with a cutoff date', count: RESULTS.sentToReview.sqlCutoff, tone: 'baseline' },
      { method: 'One-line SQL shift', count: RESULTS.sentToReview.sqlOneLine, tone: 'baseline' },
    ],
  },
]

const TITLE = document.title

export function FrontPage({ themePicker }: { themePicker: ReactNode }) {
  useEffect(() => {
    document.title = TITLE // the console's pages change it
  }, [])

  return (
    <>
      <button className="skip" onClick={() => document.getElementById('main')?.focus()}>
        Skip to content
      </button>
      <header className="chrome">
        <div className="top front-top">
          <a href={href('/')} className="brand" translate="no">
            <BrandMark />
            Rebase
          </a>
          <div className="who">{themePicker}</div>
        </div>
      </header>

      <main id="main" tabIndex={-1} className="front">
        <section className="front-hero" aria-labelledby="front-title">
          <h1 id="front-title">
            A 9:00 payment due in Vancouver in January 2027, saved before BC stopped changing its clocks, would run at 10:00.
          </h1>
          <p className="front-lead">
            In 2026, BC, Alberta, the Northwest Territories and Manitoba stopped changing their clocks. Updating the
            server fixes new bookings, not payments already saved in UTC. Rebase finds and repairs those saved payments
            while the system keeps running.
          </p>
          <div className="front-actions">
            <a href={href('/migrations')} className="front-cta">
              Open the console
            </a>
            <span className="front-links">
              <a href={REPO_URL}>Code on GitHub</a>
              <a href={RESULTS_URL}>Full results</a>
            </span>
          </div>
        </section>

        <DayTimeline />

        <section className="front-section" aria-labelledby="evidence-heading">
          <h2 id="evidence-heading">
            {fmt(RESULTS.totalPayments)} synthetic payments, {fmt(RESULTS.stalePayments)} stored at the wrong time
          </h2>
          <p className="front-copy">
            The same payments went through Rebase and two SQL fixes. The one-line shift repairs the most, and breaks
            the most. The mix of payments is invented, and another mix would give other numbers.
          </p>

          <div className="front-panel">
            <table className="front-table">
              <caption className="sr">
                Comparison of Rebase, SQL with a cutoff date, and a one-line SQL shift on {fmt(RESULTS.totalPayments)}{' '}
                synthetic payments
              </caption>
              <thead>
                <tr>
                  <th scope="col">Method</th>
                  <th scope="col" className="num">
                    Payments (linear scale to {fmt(MAX_BAR)})
                  </th>
                </tr>
              </thead>
              {EVIDENCE_GROUPS.map((group) => (
                <tbody key={group.heading}>
                  <tr className="front-group-row">
                    <th scope="colgroup" colSpan={2}>
                      {group.heading}
                    </th>
                  </tr>
                  {group.rows.map((row) => (
                    <tr key={row.method} className={row.tone !== 'baseline' ? `is-${row.tone}` : undefined}>
                      <th scope="row">{row.method}</th>
                      <td className="front-bar-cell">
                        <span className="front-bar-layout">
                          <span className="front-bar-track" aria-hidden="true">
                            {row.count > 0 && (
                              <i
                                className={`front-bar-fill is-${row.tone}`}
                                style={{ width: `${(row.count / MAX_BAR) * 100}%` }}
                              />
                            )}
                          </span>
                          <span className="front-bar-num">{fmt(row.count)}</span>
                        </span>
                      </td>
                    </tr>
                  ))}
                </tbody>
              ))}
            </table>
          </div>

          <p className="note front-tradeoff">
            Rebase asks a person when it isn’t sure. It sent {fmt(RESULTS.sentToReview.rebase)} payments to review, and about{' '}
            {fmt(RESULTS.reviewWereFineAlready)} of those were fine already.
          </p>
        </section>

        <section className="front-section" aria-labelledby="kill-heading">
          <h2 id="kill-heading">Killed at {fmt(RESULTS.kills)} random moments</h2>
          <p className="front-copy">
            The services were killed while a migration was active or payments were due, and new bookings kept arriving.
            Another {fmt(RESULTS.latePolicy)} payments were held or skipped on purpose, because their right time had
            already passed.
          </p>
          <table className="front-panel front-kill-table">
            <caption className="sr">Kill test results across {fmt(RESULTS.kills)} random service kills</caption>
            <tbody>
              <tr>
                <th scope="row">Double runs</th>
                <td className="num">{fmt(RESULTS.doubleRuns)}</td>
              </tr>
              <tr>
                <th scope="row">Missed runs</th>
                <td className="num">{fmt(RESULTS.missedRuns)}</td>
              </tr>
              <tr>
                <th scope="row">Lost bookings</th>
                <td className="num">{fmt(RESULTS.lostBookings)}</td>
              </tr>
            </tbody>
          </table>
        </section>

        <section className="front-section" aria-labelledby="run-heading">
          <h2 id="run-heading">Run the real services</h2>
          <p className="front-copy">
            The hosted console runs in your browser on made-up data with no server behind it. To build the Java,
            PostgreSQL and Kafka services and run a live repair on your own computer (needs Docker with Compose and
            Python 3):
          </p>
          <pre className="front-panel front-cmd">
            <code className="mono" translate="no">
              python3 demo.py
            </code>
          </pre>
        </section>

        <footer className="front-footer">
          <p>All payments and people in this demo are made up. Built with Claude Code.</p>
        </footer>
      </main>
    </>
  )
}
