/*
 * Stands in for the scheduler and the migrator, inside the page. It keeps the contract's roles,
 * state machine and error answers, so the console can't tell the difference. Work moves forward one
 * batch per poll instead of on a timer, which keeps tests repeatable.
 */
import type { AuditEntry, Fetch, Migration, MigrationRow } from '../api/client'
import type { Role } from '../api/session'
import { HOUR, instant, toIso } from '../time'
import { makeRows, random, uuid, type DemoRow } from './data'

/** Fixed, so the January 2027 payments are always in the future. */
const DEMO_NOW = Date.UTC(2026, 11, 26, 18, 0, 0)
const BATCH = 12

export const demoToken = (role: Role) => `demo-${role}`
export const demoSubject = (role: Role) => (role === 'operator' ? 'demo.operator' : 'demo.auditor')

class Refusal extends Error {
  readonly status: number
  constructor(status: number, detail: string) {
    super(detail)
    this.status = status
  }
}

interface Stored {
  m: Omit<Migration, 'counts'>
  rows: DemoRow[]
  polls: number
  /** A payment that something else rewrites after its move, so the check has something to find. */
  tampered?: string
}

export function createMockServer(options: { size?: number; delayMs?: number } = {}): Fetch {
  const { size = 960, delayMs = 0 } = options
  const started = Date.now()
  const now = () => toIso(DEMO_NOW + Math.floor((Date.now() - started) / 1000) * 1000)
  const next = random(7)
  const audit: AuditEntry[] = []
  const migrations: Stored[] = []

  const log = (e: Pick<AuditEntry, 'action' | 'actor' | 'reason'> & Partial<AuditEntry>) =>
    audit.unshift({ migrationId: null, paymentId: null, oldValue: null, newValue: null, approvedBy: null, at: now(), ...e, id: audit.length + 1 })

  const add = (m: Partial<Stored['m']> & Pick<Migration, 'name' | 'fromTzdb' | 'toTzdb' | 'status'>, seed: number, count: number) => {
    const full = { id: uuid(next), rolloutPercent: 0, batchSize: 100, createdBy: 'demo.operator', createdAt: now(), pauseReason: null, approvedBy: null, approvedAt: null, finishedAt: null, ...m }
    const stored: Stored = { m: full, rows: count ? makeRows(full, count, seed) : [], polls: 0 }
    migrations.unshift(stored)
    return stored
  }

  const move = (s: Stored, r: DemoRow, at: string) => {
    const old = { dueAt: r.row.oldDueAt, tzdbVersion: r.payment.tzdbVersion ?? null }
    r.payment = { ...r.payment, dueAt: r.row.proposedDueAt!, tzdbVersion: s.m.toTzdb, rowVersion: r.payment.rowVersion + 1 }
    r.row = { ...r.row, state: 'VERIFIED', movedAt: at, verifiedAt: at, reversible: true }
    log({ at, actor: 'system:migrator', action: 'ROW_MOVED', migrationId: s.m.id, paymentId: r.row.paymentId, oldValue: old, newValue: { dueAt: r.payment.dueAt, tzdbVersion: s.m.toTzdb }, reason: r.row.reason, approvedBy: r.row.decidedBy ?? s.m.approvedBy ?? null })
  }

  /** Moved rows that still fail the check, minus those someone accepted. */
  const failing = (s: Stored) =>
    s.rows.filter((r) => ['MOVED', 'VERIFIED'].includes(r.row.state) && !r.row.failureAcceptedBy && r.payment.dueAt !== r.row.proposedDueAt)

  const check = (s: Stored) => {
    const wrong = failing(s)
    for (const r of wrong) {
      const lastError = `It is stored as ${r.payment.dueAt} instead of ${r.row.proposedDueAt}`
      r.row = { ...r.row, state: 'MOVED', verifiedAt: null, lastError }
      log({ actor: 'system:migrator', action: 'VERIFY_FAILED', migrationId: s.m.id, paymentId: r.row.paymentId, oldValue: { dueAt: r.row.proposedDueAt }, newValue: { dueAt: r.payment.dueAt, status: 'SCHEDULED' }, reason: lastError })
    }
    if (wrong.length) {
      Object.assign(s.m, { status: 'PAUSED', pauseReason: `${wrong.length} moved payments did not pass verification. Correct, undo or accept each one, then resume` })
    }
    return wrong.length === 0
  }

  const undo = (s: Stored, r: DemoRow, actor: string, reason: string) => {
    log({ actor, action: 'ROW_REVERTED', migrationId: s.m.id, paymentId: r.row.paymentId, oldValue: { dueAt: r.payment.dueAt }, newValue: { dueAt: r.row.oldDueAt }, reason })
    r.payment = { ...r.payment, dueAt: r.row.oldDueAt, tzdbVersion: null, rowVersion: r.payment.rowVersion + 1 }
    r.row = { ...r.row, state: 'REVERTED', reversible: false, revertedAt: now() }
  }

  const waiting = (s: Stored) => s.rows.filter((r) => r.row.state === 'PLANNED' && r.bucket < s.m.rolloutPercent)

  /** One step of background work. */
  const advance = (s: Stored) => {
    if (s.m.status === 'SCANNING' && ++s.polls >= 2) {
      s.rows = makeRows(s.m, size, 11)
      s.m.status = 'READY'
    } else if (s.m.status === 'RUNNING') {
      for (const r of waiting(s).slice(0, BATCH)) {
        move(s, r, now())
        if (r.row.paymentId === s.tampered) r.payment = { ...r.payment, dueAt: toIso(instant(r.payment.dueAt) + HOUR) }
      }
      if (!check(s) || waiting(s).length) return
      if (s.m.rolloutPercent < 100) Object.assign(s.m, { status: 'PAUSED', pauseReason: `Rollout to ${s.m.rolloutPercent}% is done` })
      // At 100% it stays RUNNING while anyone still has to answer.
      else if (!s.rows.some((r) => r.row.state === 'NEEDS_REVIEW')) Object.assign(s.m, { status: 'COMPLETED', finishedAt: now() })
    } else if (s.m.status === 'REVERTING') {
      const left = s.rows.filter((r) => r.row.reversible)
      left.slice(0, BATCH).forEach((r) => undo(s, r, s.m.approvedBy ?? 'demo.operator', s.m.pauseReason ?? 'undo'))
      if (left.length <= BATCH) Object.assign(s.m, { status: 'REVERTED', finishedAt: now(), pauseReason: null })
    }
  }

  const view = (s: Stored): Migration => {
    const counts: Record<string, number> = {}
    for (const { row } of s.rows) counts[row.state] = (counts[row.state] ?? 0) + 1
    return { ...s.m, counts }
  }

  // History: one finished migration, one dropped, and the one that waits for the operator.
  const past = add({ name: 'BC permanent time', fromTzdb: '2025c', toTzdb: '2026b', status: 'COMPLETED', rolloutPercent: 100, createdAt: '2026-05-04T16:02:11Z', approvedBy: 'demo.operator', approvedAt: '2026-05-04T17:20:40Z', finishedAt: '2026-05-05T18:44:03Z' }, 3, Math.ceil(size / 4))
  log({ at: '2026-05-04T16:02:11Z', actor: 'demo.operator', action: 'MIGRATION_CREATED', migrationId: past.m.id, reason: 'BC permanent time' })
  log({ at: '2026-05-04T17:20:40Z', actor: 'demo.operator', action: 'MIGRATION_STARTED', migrationId: past.m.id, newValue: { percent: 100 }, reason: 'Trial rows checked' })
  past.rows.forEach((r, i) => {
    if (r.row.state === 'NEEDS_REVIEW') r.row = { ...r.row, state: 'REJECTED', decidedBy: 'demo.operator', decidedAt: '2026-05-04T17:05:00Z' }
    if (r.row.state !== 'PLANNED') return
    if (i % 9 === 0) r.row = { ...r.row, state: 'OVERTAKEN' }
    else move(past, r, '2026-05-05T18:43:58Z')
  })
  const dropped = add({ name: 'Alberta only (wrong start release)', fromTzdb: '2026b', toTzdb: '2026c', status: 'CANCELLED', createdAt: '2026-07-20T15:10:09Z', finishedAt: '2026-07-20T15:31:52Z' }, 4, 0)
  log({ at: '2026-07-20T15:31:52Z', actor: 'demo.operator', action: 'MIGRATION_CANCELLED', migrationId: dropped.m.id, reason: 'Some rows were written with 2025c. Scan again from there.' })
  const current = add({ name: 'Prairies, NWT and BC to 2026f', fromTzdb: '2025c', toTzdb: '2026f', status: 'READY', createdAt: '2026-12-26T17:41:20Z' }, 5, size)
  current.tampered = current.rows.findLast((r) => r.row.state === 'PLANNED')?.row.paymentId
  log({ at: '2026-12-26T17:41:20Z', actor: 'demo.operator', action: 'MIGRATION_CREATED', migrationId: current.m.id, reason: 'Prairies, NWT and BC to 2026f' })

  const text = (body: Record<string, unknown>, field: string, max: number) => {
    const value = body[field]
    if (typeof value !== 'string' || !value.trim() || value.length > max) throw new Refusal(400, `${field} must have 1 to ${max} characters`)
    return value
  }
  const requireStatus = (s: Stored, ...allowed: Migration['status'][]) => {
    if (!allowed.includes(s.m.status)) throw new Refusal(409, `The migration is ${s.m.status}. This needs ${allowed.join(' or ')}.`)
  }

  function page<T>(items: T[], query: URLSearchParams, key: (item: T) => string | number) {
    const cursor = query.get('cursor')
    const from = cursor ? items.findIndex((i) => String(key(i)) === cursor) + 1 : 0
    const slice = items.slice(from, from + Number(query.get('limit') ?? 50))
    const last = slice.at(-1)
    return { items: slice, nextCursor: last && from + slice.length < items.length ? key(last) : null }
  }

  function handle(method: string, path: string[], query: URLSearchParams, body: Record<string, unknown>, actor: string): [number, unknown] {
    const [root, id, verb, paymentId, rowVerb] = path
    if (root === 'audit') {
      const match = (field: 'migrationId' | 'paymentId') => (e: AuditEntry) => !query.get(field) || e[field] === query.get(field)
      const found = audit.filter(match('migrationId')).filter(match('paymentId')).toSorted((a, b) => (a.at === b.at ? b.id - a.id : a.at < b.at ? 1 : -1))
      return [200, page(found, query, (e) => e.id)]
    }
    if (root === 'payments' && method === 'GET' && id) {
      const found = migrations.flatMap((s) => s.rows).find((r) => r.payment.id === id)
      if (!found) throw new Refusal(404, `No payment ${id}`)
      return [200, found.payment]
    }
    if (root !== 'migrations') throw new Refusal(404, 'Not in the demo')

    if (!id) {
      if (method === 'GET') {
        migrations.forEach(advance)
        return [200, migrations.map(view)]
      }
      const name = text(body, 'name', 200)
      const [fromTzdb, toTzdb] = [text(body, 'fromTzdb', 10), text(body, 'toTzdb', 10)]
      if (!/^\d{4}[a-z]$/.test(fromTzdb) || !/^\d{4}[a-z]$/.test(toTzdb) || fromTzdb >= toTzdb || toTzdb > '2026f' || fromTzdb < '2025c') {
        throw new Refusal(422, 'The demo has releases 2025c to 2026f, and the second must be newer.')
      }
      if (migrations.some((s) => !['COMPLETED', 'CANCELLED', 'REVERTED'].includes(s.m.status))) throw new Refusal(409, 'Another migration is active')
      const s = add({ name, fromTzdb, toTzdb, status: 'SCANNING', createdBy: actor }, 11, 0)
      log({ actor, action: 'MIGRATION_CREATED', migrationId: s.m.id, reason: name })
      return [202, view(s)]
    }

    const s = migrations.find((x) => x.m.id === id)
    if (!s) throw new Refusal(404, `No migration ${id}`)
    if (!verb) {
      advance(s)
      return [200, view(s)]
    }
    if (verb === 'rows' && !paymentId) {
      const rows = s.rows
        .map((r) => r.row)
        .filter((r) => (['state', 'classification', 'reasonCode'] as const).every((f) => !query.get(f) || r[f] === query.get(f)))
      return [200, page(rows, query, (r: MigrationRow) => r.paymentId)]
    }
    if (verb === 'rows') {
      const r = s.rows.find((x) => x.row.paymentId === paymentId)
      if (!r) throw new Refusal(404, `No row for payment ${paymentId}`)
      const reason = text(body, 'reason', 500)
      if (rowVerb === 'revert') {
        if (!r.row.reversible) throw new Refusal(409, 'This row can no longer be undone')
        if (migrations.some((x) => x !== s && !['COMPLETED', 'CANCELLED', 'REVERTED'].includes(x.m.status))) throw new Refusal(409, 'Another migration is active. Finish or drop it, then undo this')
        undo(s, r, actor, reason)
        return [200, r.row]
      }
      if (body.decision === 'ACCEPT_FAILURE') {
        requireStatus(s, 'PAUSED')
        if (r.row.state !== 'MOVED' || !r.row.lastError || r.row.failureAcceptedBy) throw new Refusal(409, 'The row has no failed verification to accept')
        r.row = { ...r.row, failureAcceptedBy: actor }
        log({ actor, action: 'ROW_FAILURE_ACCEPTED', migrationId: id, paymentId: paymentId!, oldValue: { lastError: r.row.lastError }, reason, approvedBy: actor })
        return [200, r.row]
      }
      if (r.row.state !== 'NEEDS_REVIEW') throw new Refusal(409, `The row is ${r.row.state}`)
      requireStatus(s, 'READY', 'RUNNING', 'PAUSED')
      const decided = { decidedBy: actor, decidedAt: now() }
      if (body.decision === 'APPROVE') {
        const due = instant(String(body.dueAt))
        if (Number.isNaN(due)) throw new Refusal(400, 'dueAt is required to approve')
        if (due <= DEMO_NOW) throw new Refusal(422, 'dueAt must be in the future')
        r.row = { ...r.row, ...decided, state: 'PLANNED', proposedDueAt: toIso(due) }
      } else {
        r.row = { ...r.row, ...decided, state: 'REJECTED' }
      }
      log({ actor, action: body.decision === 'APPROVE' ? 'ROW_APPROVED' : 'ROW_REJECTED', migrationId: id, paymentId: paymentId!, oldValue: { dueAt: r.row.oldDueAt }, newValue: r.row.proposedDueAt ? { dueAt: r.row.proposedDueAt } : null, reason, approvedBy: body.decision === 'APPROVE' ? actor : null })
      return [200, r.row]
    }

    if (verb === 'start') {
      requireStatus(s, 'READY', 'PAUSED')
      const percent = Number(body.percent)
      if (!Number.isInteger(percent) || percent < 1 || percent > 100) throw new Refusal(400, 'percent must be 1 to 100')
      if (percent < s.m.rolloutPercent) throw new Refusal(422, 'percent cannot go down')
      log({ actor, action: 'MIGRATION_STARTED', migrationId: id, oldValue: { percent: s.m.rolloutPercent }, newValue: { percent }, reason: `Run up to ${percent}%`, approvedBy: actor })
      Object.assign(s.m, { status: 'RUNNING', rolloutPercent: percent, approvedBy: actor, approvedAt: now(), pauseReason: null })
      return [200, view(s)]
    }
    const reason = text(body, 'reason', 500)
    if (verb === 'pause') {
      requireStatus(s, 'RUNNING')
      Object.assign(s.m, { status: 'PAUSED', pauseReason: reason })
      log({ actor, action: 'MIGRATION_PAUSED', migrationId: id, reason })
      return [200, view(s)]
    }
    if (verb === 'cancel') {
      requireStatus(s, 'SCANNING', 'READY')
      Object.assign(s.m, { status: 'CANCELLED', finishedAt: now() })
      log({ actor, action: 'MIGRATION_CANCELLED', migrationId: id, reason })
      return [200, view(s)]
    }
    if (verb === 'revert') {
      requireStatus(s, 'PAUSED', 'COMPLETED')
      Object.assign(s.m, { status: 'REVERTING', pauseReason: reason, finishedAt: null })
      log({ actor, action: 'MIGRATION_REVERTED', migrationId: id, reason, approvedBy: actor })
      return [202, view(s)]
    }
    throw new Refusal(404, 'Not found')
  }

  return async (request) => {
    if (delayMs) await new Promise((done) => setTimeout(done, delayMs))
    try {
      const token = request.headers.get('Authorization')
      const role = (['operator', 'auditor'] as const).find((r) => token === `Bearer ${demoToken(r)}`)
      if (!role) throw new Refusal(401, 'No valid token')
      if (request.method !== 'GET' && role !== 'operator') throw new Refusal(403, 'An auditor may only read')
      const url = new URL(request.url)
      const body = request.method === 'GET' ? {} : ((await request.json()) as Record<string, unknown>)
      const [status, answer] = handle(request.method, url.pathname.replace('/api/v1/', '').split('/'), url.searchParams, body, demoSubject(role))
      return Response.json(structuredClone(answer), { status })
    } catch (e) {
      if (!(e instanceof Refusal)) throw e
      return new Response(JSON.stringify({ type: 'about:blank', status: e.status, detail: e.message }), {
        status: e.status,
        headers: { 'Content-Type': 'application/problem+json' },
      })
    }
  }
}
