import { PageHeading } from '../ui/common'

/**
 * Every benchmark and chaos verification figure below comes verbatim from docs/RESULTS.md.
 * Never invent or extrapolate a number here.
 */
const LOCK_PAIRS = [
  { pair: 1, coarseDelay: 537, rowDelay: 92, coarseRange: '509 → 1,046', rowRange: '508 → 600', coarseRate: 458, rowRate: 470 },
  { pair: 2, coarseDelay: 174, rowDelay: 28, coarseRange: '501 → 675', rowRange: '538 → 566', coarseRate: 412, rowRate: 358 },
  { pair: 3, coarseDelay: 258, rowDelay: 7, coarseRange: '513 → 771', rowRange: '513 → 520', coarseRate: 543, rowRate: 512 },
  { pair: 4, coarseDelay: 278, rowDelay: 34, coarseRange: '497 → 775', rowRange: '500 → 534', coarseRate: 511, rowRate: 578 },
  { pair: 5, coarseDelay: 322, rowDelay: 31, coarseRange: '482 → 804', rowRange: '500 → 531', coarseRate: 464, rowRate: 542 },
] as const

const REPAIR_COMPARISON = [
  { label: 'Stale rows', rebase: '128,477', oneLine: '128,477', cutoff: '128,477', recompute: '128,477', noFix: '128,477' },
  { label: 'Correct repairs', rebase: '97,367', oneLine: '124,744', cutoff: '87,242', recompute: '31,781', noFix: '0' },
  { label: 'Wrong repairs (right before)', rebase: '67', oneLine: '174,685', cutoff: '1,001', recompute: '730', noFix: '0', highlight: 'good-broken' as const },
  { label: 'Sent to human review', rebase: '58,134', oneLine: '0', cutoff: '0', recompute: '0', noFix: '0', highlight: 'review' as const },
  { label: 'Of those, stale', rebase: '30,776', oneLine: '0', cutoff: '0', recompute: '0', noFix: '0' },
  { label: 'Stale, left alone', rebase: '334', oneLine: '3,733', cutoff: '41,235', recompute: '96,696', noFix: '128,477' },
  { label: 'Wrong time if nobody acts', rebase: '31,177', oneLine: '178,418', cutoff: '42,236', recompute: '97,426', noFix: '128,477' },
]

const MAX_DELAY_MS = 537

export function SystemProofPage() {
  return (
    <div className="proof-grid">
      <div className="page-head">
        <div>
          <PageHeading>System proof</PageHeading>
          <p className="quiet">
            Verified chaos kills, PostgreSQL row-level locking benchmarks, and synthetic repair comparisons recorded verbatim in{' '}
            <code className="mono" translate="no">
              docs/RESULTS.md
            </code>
            .
          </p>
        </div>
      </div>

      <section className="proof-kpis" aria-label="Headline verification metrics">
        <div className="proof-kpi">
          <span className="proof-kpi-label">Forced random kills (row-1000)</span>
          <span className="proof-kpi-value is-cyan">1,000</span>
          <span className="proof-kpi-sub">578 migrator · 422 scheduler across 66 chunks</span>
        </div>
        <div className="proof-kpi">
          <span className="proof-kpi-label">Double / missed / lost bookings</span>
          <span className="proof-kpi-value is-cyan">0 / 0 / 0</span>
          <span className="proof-kpi-sub">528,000 seeded + 100,358 booked during run</span>
        </div>
        <div className="proof-kpi">
          <span className="proof-kpi-label">Median extra p95 start delay</span>
          <span className="proof-kpi-value is-cyan">31 ms</span>
          <span className="proof-kpi-sub">vs 278 ms with coarse whole-table lock</span>
        </div>
        <div className="proof-kpi">
          <span className="proof-kpi-label">Good payments made wrong</span>
          <span className="proof-kpi-value is-amber">67</span>
          <span className="proof-kpi-sub">vs 1,001 SQL cutoff · 174,685 one-line SQL</span>
        </div>
      </section>

      <div className="proof-two-col">
        <section className="proof-card" aria-labelledby="proof-locking-heading">
          <div className="proof-card-head">
            <h2 id="proof-locking-heading">RowLevelPaymentClaim vs whole-table lock</h2>
            <span className="proof-card-meta" translate="no">
              commit 05f2e5b · 5 alternating pairs
            </span>
          </div>
          <p className="quiet">
            Extra p95 delay before a due payment starts while a migration moves 3,651 rows (20,000 seeded, batch 100, load 50).{' '}
            <code className="mono" translate="no">
              RowLevelPaymentClaim
            </code>{' '}
            uses PostgreSQL{' '}
            <code className="mono" translate="no">
              FOR NO KEY UPDATE SKIP LOCKED
            </code>{' '}
            so non-batch payments keep running without blocking foreign-key{' '}
            <code className="mono" translate="no">KEY SHARE</code> locks.
          </p>

          <div className="proof-bars" aria-label="Median p95 start delay comparison">
            <div className="proof-bar-row">
              <div className="proof-bar-top">
                <span>Row-level claim (median)</span>
                <span className="proof-val-new">31 ms · 512 rows/s</span>
              </div>
              <div className="proof-bar-track">
                <i className="proof-bar-fill is-new" style={{ width: `${(31 / MAX_DELAY_MS) * 100}%` }} />
              </div>
            </div>
            <div className="proof-bar-row">
              <div className="proof-bar-top">
                <span>Whole-table coarse lock (median)</span>
                <span className="proof-val-old">278 ms · 464 rows/s</span>
              </div>
              <div className="proof-bar-track">
                <i className="proof-bar-fill is-old" style={{ width: `${(278 / MAX_DELAY_MS) * 100}%` }} />
              </div>
            </div>
          </div>

          <div className="proof-table-wrap" tabIndex={0} role="region" aria-label="Locking benchmark pairs table">
            <table className="proof-table">
              <caption className="sr">Five alternating benchmark pairs comparing whole-table lock and row-level claim</caption>
              <thead>
                <tr>
                  <th scope="col">Pair</th>
                  <th scope="col" className="num">Coarse +p95 (ms)</th>
                  <th scope="col" className="num">Row-level +p95 (ms)</th>
                  <th scope="col" className="num">Coarse rows/s</th>
                  <th scope="col" className="num">Row-level rows/s</th>
                </tr>
              </thead>
              <tbody>
                {LOCK_PAIRS.map((p) => (
                  <tr key={p.pair}>
                    <th scope="row" className="mono">#{p.pair}</th>
                    <td className="num proof-val-old">{p.coarseDelay}</td>
                    <td className="num proof-val-new">{p.rowDelay}</td>
                    <td className="num mono">{p.coarseRate}</td>
                    <td className="num mono">{p.rowRate}</td>
                  </tr>
                ))}
                <tr className="is-summary">
                  <th scope="row">Median</th>
                  <td className="num proof-val-old">278</td>
                  <td className="num proof-val-new">31</td>
                  <td className="num mono">464</td>
                  <td className="num mono">512</td>
                </tr>
              </tbody>
            </table>
          </div>

          <p className="quiet">
            Measured on AMD Ryzen 7 5800X (7.7 GB WSL2, shared host). Worker polls every 500 ms. Row-level added less delay in all 5 pairs; moving speed and booking p95 showed no clear gap.
          </p>
        </section>

        <section className="proof-card" aria-labelledby="proof-chaos-heading">
          <div className="proof-card-head">
            <h2 id="proof-chaos-heading">Chaos kill ledger &amp; negative controls</h2>
            <span className="proof-card-meta" translate="no">
              row-1000: 5489b94 · 2026-12-28
            </span>
          </div>
          <p className="quiet">
            Services were killed with <code className="mono" translate="no">SIGKILL</code> while a <code className="mono" translate="no">2025c → 2026f</code> migration was active or payments were due. Deliberately broken workers verify the harness catches both failure modes.
          </p>

          <div className="proof-table-wrap" tabIndex={0} role="region" aria-label="Chaos kill outcomes table">
            <table className="proof-table">
              <caption className="sr">Chaos kill outcomes for row-1000 and deliberately broken negative controls</caption>
              <thead>
                <tr>
                  <th scope="col">Run</th>
                  <th scope="col" className="num">Kills</th>
                  <th scope="col" className="num">Double</th>
                  <th scope="col" className="num">Missed</th>
                  <th scope="col" className="num">Lost</th>
                  <th scope="col">Verdict</th>
                </tr>
              </thead>
              <tbody>
                <tr>
                  <th scope="row">
                    row-1000 <small>Row-level claim, 528,000 seeded + 100,358 live</small>
                  </th>
                  <td className="num mono">1,000</td>
                  <td className="num proof-val-new">0</td>
                  <td className="num proof-val-new">0</td>
                  <td className="num proof-val-new">0</td>
                  <td className="proof-val-new">PASS</td>
                </tr>
                <tr>
                  <th scope="row">
                    coarse-1000 <small>Whole-table lock, 520,000 seeded + 90,044 live</small>
                  </th>
                  <td className="num mono">1,000</td>
                  <td className="num proof-val-new">0</td>
                  <td className="num proof-val-new">0</td>
                  <td className="num proof-val-new">0</td>
                  <td className="proof-val-new">PASS</td>
                </tr>
                <tr>
                  <th scope="row">
                    PAY_THEN_MARK <small>Broken worker negative control</small>
                  </th>
                  <td className="num mono">5</td>
                  <td className="num proof-val-bad">40</td>
                  <td className="num mono">0</td>
                  <td className="num mono">0</td>
                  <td className="proof-val-bad">CAUGHT</td>
                </tr>
                <tr>
                  <th scope="row">
                    MARK_THEN_PAY <small>Broken worker negative control</small>
                  </th>
                  <td className="num mono">5</td>
                  <td className="num mono">0</td>
                  <td className="num proof-val-bad">60</td>
                  <td className="num mono">0</td>
                  <td className="proof-val-bad">CAUGHT</td>
                </tr>
              </tbody>
            </table>
          </div>

          <dl className="facts">
            <dt>Right time</dt>
            <dd className="mono">592,204 payments (row-1000)</dd>
            <dt>Wrong time</dt>
            <dd className="mono">31,175 payments (unreviewed or stale)</dd>
            <dt>Late policy</dt>
            <dd className="mono">4,979 held or skipped</dd>
            <dt>Races observed</dt>
            <dd className="mono">202 overtaken before move · 470 ran before scan</dd>
          </dl>
        </section>
      </div>

      <section className="proof-card" aria-labelledby="proof-repair-heading">
        <div className="proof-card-head">
          <h2 id="proof-repair-heading">Repair choices on the same 528,000 synthetic payments</h2>
          <span className="proof-card-meta" translate="no">
            from=2025c target=2026f · seed=1000
          </span>
        </div>
        <div className="proof-table-wrap" tabIndex={0} role="region" aria-label="Repair accuracy comparison table">
          <table className="proof-table">
            <caption className="sr">Repair accuracy comparison between Rebase and SQL baselines on 128,477 stale rows</caption>
            <thead>
              <tr>
                <th scope="col">Metric</th>
                <th scope="col" className="num">Rebase</th>
                <th scope="col" className="num">One-line shift</th>
                <th scope="col" className="num">Shift with cutoff</th>
                <th scope="col" className="num">Recompute local</th>
                <th scope="col" className="num">No fix</th>
              </tr>
            </thead>
            <tbody>
              {REPAIR_COMPARISON.map((r) => (
                <tr key={r.label}>
                  <th scope="row">{r.label}</th>
                  <td className={`num ${r.highlight === 'review' ? 'proof-val-ask' : 'proof-val-new'}`}>{r.rebase}</td>
                  <td className={`num ${r.highlight === 'good-broken' ? 'proof-val-bad' : 'mono'}`}>{r.oneLine}</td>
                  <td className={`num ${r.highlight === 'good-broken' ? 'proof-val-old' : 'mono'}`}>{r.cutoff}</td>
                  <td className="num mono">{r.recompute}</td>
                  <td className="num mono">{r.noFix}</td>
                </tr>
              ))}
            </tbody>
          </table>
        </div>
        <p className="quiet">
          Baselines ran as real SQL on the seeded rows and were rolled back. All data is synthetic with an invented storage-case mix (<code className="mono" translate="no">seed/README.md</code>).
        </p>
      </section>

      <section className="proof-card" aria-labelledby="proof-arch-heading">
        <div className="proof-card-head">
          <h2 id="proof-arch-heading">Runtime &amp; contract architecture</h2>
          <span className="proof-card-meta" translate="no">
            Java 21 · PostgreSQL · Kafka · OpenAPI 3.1
          </span>
        </div>
        <div className="arch-flow">
          <div className="arch-node">
            <span className="arch-node-name">Scheduler service</span>
            <span className="arch-node-tech" translate="no">Java 21 · Spring Boot</span>
            <span className="arch-node-desc">Books scheduled payments, polls due rows, writes outbox events, and publishes to Kafka → idempotent Ledger.</span>
          </div>
          <div className="arch-node is-core">
            <span className="arch-node-name">PostgreSQL + Flyway</span>
            <span className="arch-node-tech" translate="no">FOR NO KEY UPDATE SKIP LOCKED</span>
            <span className="arch-node-desc">Single transactional store for payments, migration rows, append-only audit log, and outbox. Row-level leases prevent run/move races.</span>
          </div>
          <div className="arch-node">
            <span className="arch-node-name">Migrator &amp; tzdb engine</span>
            <span className="arch-node-tech" translate="no">Java 21 · IANA tzdata diff</span>
            <span className="arch-node-desc">Diffs arbitrary tzdb releases without hard-coding countries, scores evidence, runs 1%→100% rollouts, and verifies moved rows.</span>
          </div>
          <div className="arch-node">
            <span className="arch-node-name">Operator console</span>
            <span className="arch-node-tech" translate="no">React 19 · openapi-fetch</span>
            <span className="arch-node-desc">Type-checked against docs/openapi.yaml. Never relies on the browser’s local timezone rules; all offsets come from the API.</span>
          </div>
        </div>
      </section>
    </div>
  )
}
