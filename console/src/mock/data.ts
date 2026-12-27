/*
 * Made-up rows for the demo and the tests. The offsets below are written out by hand from the rules
 * module's findings, because the demo must not depend on the browser's timezone data either.
 */
import type { Migration, MigrationRow, Payment } from '../api/client'
import { HOUR, toIso } from '../time'

export interface DemoRow {
  row: MigrationRow
  payment: Payment
  bucket: number
}

/** Winter offsets in hours: before the law change, after it, and the first release that knows. */
const ZONES = {
  'America/Vancouver': { old: -8, now: -7, since: '2026b', region: 'BC' },
  'America/Edmonton': { old: -7, now: -6, since: '2026c', region: 'AB' },
  'America/Inuvik': { old: -7, now: -6, since: '2026d', region: 'NT' },
  'America/Winnipeg': { old: -6, now: -5, since: '2026e', region: 'MB' },
} as const
type Zone = keyof typeof ZONES

const RELEASES = ['2025c', '2026a', '2026b', '2026c', '2026d', '2026e', '2026f']
/** A write time after which each release existed. */
const AFTER_RELEASE: Record<string, string> = {
  '2026b': '2026-05-19T18:22:07Z',
  '2026c': '2026-08-04T15:41:30Z',
  '2026d': '2026-09-17T20:05:12Z',
  '2026e': '2026-10-13T14:30:55Z',
}

export function random(seed: number) {
  return () => {
    seed = (seed + 0x6d2b79f5) | 0
    let t = Math.imul(seed ^ (seed >>> 15), 1 | seed)
    t = (t + Math.imul(t ^ (t >>> 7), 61 | t)) ^ t
    return ((t ^ (t >>> 14)) >>> 0) / 4294967296
  }
}

export function uuid(next: () => number) {
  const hex = Array.from({ length: 32 }, () => Math.floor(next() * 16).toString(16))
  hex[12] = '4'
  hex[16] = '89ab'[Math.floor(next() * 4)]!
  return hex.join('').replace(/^(.{8})(.{4})(.{4})(.{4})(.{12})$/, '$1-$2-$3-$4-$5')
}

const PAYEES: [Payment['paymentType'], string][] = [
  ['BILL', 'Example Hydro'],
  ['BILL', 'Sample Water Utility'],
  ['BILL', 'Placeholder Mobile'],
  ['RENT', 'Demo Property Rentals'],
  ['TRANSFER', 'Savings (synthetic)'],
  ['PAYROLL', 'Test Bakery payroll'],
]

const hhmm = (local: string) => local.slice(11, 16)

export function makeRows(migration: Pick<Migration, 'id' | 'toTzdb'>, size: number, seed: number): DemoRow[] {
  const next = random(seed)
  const pick = <T>(items: readonly T[]) => items[Math.floor(next() * items.length)]!
  const known = RELEASES.slice(0, RELEASES.indexOf(migration.toTzdb) + 1)
  const zones = (Object.keys(ZONES) as Zone[]).filter((z) => known.includes(ZONES[z].since))

  const rows = Array.from({ length: size }, (_, i): DemoRow => {
    // Vancouver first, so that the smallest demo set still has every kind of row.
    const zone = i % 3 ? zones[0]! : pick(zones)
    const z = ZONES[zone]
    const wall = Date.UTC(2027, 0, 4 + Math.floor(next() * 60), pick([7, 8, 9, 9, 9, 10, 12, 17, 23]), pick([0, 0, 0, 30]))
    const local = (ms: number) => toIso(ms).slice(0, 19)
    const at = (ms: number, offset: number) => toIso(ms - offset * HOUR)
    const [paymentType, payee] = pick(PAYEES)
    const id = uuid(next)
    const base: MigrationRow = {
      migrationId: migration.id,
      paymentId: id,
      classification: 'UNAFFECTED',
      state: 'UNAFFECTED',
      reasonCode: 'STORED_MATCHES_TARGET',
      reason: `The stored time already equals the saved local time under ${migration.toTzdb}.`,
      zoneId: zone,
      intendedLocal: local(wall),
      oldDueAt: at(wall, z.now),
      proposedDueAt: at(wall, z.now),
      candidates: [],
      evidence: [
        { kind: 'MATCHING_RELEASE', supports: local(wall), points: 0, detail: `stored value fits ${known.filter((r) => r >= z.since).join(' ')}` },
      ],
      lateAction: null,
      reversible: false,
    }
    const payment: Payment = {
      id,
      customerId: uuid(next),
      paymentType,
      payee,
      amountCents: 1000 + Math.floor(next() * 240_000),
      currency: 'CAD',
      storageCase: 'LOCAL_ZONE',
      dueAt: base.oldDueAt,
      localDateTime: base.intendedLocal,
      zoneId: zone,
      recurrence: null,
      occurrenceNo: 0,
      status: 'SCHEDULED',
      writtenAt: AFTER_RELEASE[z.since]!,
      writerAppVersion: '4.3',
      tzdbVersion: null,
      rowVersion: 1,
    }
    const old = known.filter((r) => r < z.since)
    const newer = known.filter((r) => r >= z.since && r <= '2026e')
    const stale = { oldDueAt: at(wall, z.old), classification: 'REPAIRABLE', state: 'PLANNED' } as const
    const early = { writtenAt: toIso(Date.UTC(2026, 0, 6 + Math.floor(next() * 50), 17, 12, 44)), writerAppVersion: '4.1' }
    const done = (row: Partial<MigrationRow>, pay: Partial<Payment>): DemoRow => {
      const merged = { ...base, ...row }
      return { row: merged, payment: { ...payment, ...pay, dueAt: merged.oldDueAt }, bucket: 0 }
    }
    const oldReading = { zoneId: zone, local: local(wall), correctedUtc: at(wall, z.now), tzVersions: old }
    // The same stored instant, read with the new rules, is an hour later on the customer's clock.
    const newReading = { zoneId: zone, local: local(wall + HOUR), correctedUtc: at(wall, z.old), tzVersions: newer }
    const utcOnly = { storageCase: 'UTC_ZONE', localDateTime: null } as const
    const undecided = {
      ...stale,
      classification: 'NEEDS_HUMAN',
      state: 'NEEDS_REVIEW',
      intendedLocal: null,
      proposedDueAt: null,
    } as const
    const publishedBy = (at: string, r: string[]) => `releases published by ${at}: ${r.join(' ')}`
    const kind = i % 40

    if (kind < 5) {
      const recurring = kind === 4
      return done(
        {
          ...stale,
          reasonCode: 'LOCAL_TIME_KNOWN',
          reason: `The customer asked for ${hhmm(base.intendedLocal!)} ${zone}. The stored time was worked out with rules older than ${z.since}.`,
          evidence: [{ kind: 'MATCHING_RELEASE', supports: local(wall), points: 0, detail: `stored value fits ${old.join(' ')}` }],
        },
        recurring
          ? {
              ...early,
              storageCase: 'RECURRING',
              localDateTime: null,
              recurrence: { frequency: 'MONTHLY', interval: 1, startDate: local(wall).slice(0, 10), endDate: null, localTime: local(wall).slice(11) },
            }
          : early,
      )
    }
    if (kind === 5 || kind === 6) {
      const releases = ['2025c', '2026a'].filter((r) => known.includes(r)).slice(0, early.writtenAt < '2026-03-02' ? 1 : 2)
      return done(
        {
          ...stale,
          reasonCode: 'WRITTEN_BEFORE_CHANGE',
          reason: `The row was written before ${z.since} was published, so it can only mean ${hhmm(base.intendedLocal!)} ${zone}.`,
          candidates: [{ ...oldReading, tzVersions: releases, score: 0 }],
          evidence: [{ kind: 'WRITE_TIME', supports: local(wall), points: 0, detail: publishedBy(early.writtenAt, releases) }],
        },
        { ...utcOnly, ...early },
      )
    }
    if (kind === 7) {
      return done(
        {
          ...stale,
          reasonCode: 'INFERRED_OUTDATED',
          reason: `Version 4.2 of the booking app still used 2026a, so the stored time means ${hhmm(base.intendedLocal!)} ${zone}.`,
          candidates: [{ ...oldReading, score: 6.6 }, { ...newReading, score: 0 }],
          evidence: [
            { kind: 'WRITE_TIME', supports: null, points: 0, detail: publishedBy(payment.writtenAt, [...old, z.since]) },
            { kind: 'WRITER_VERSION', supports: local(wall), points: 5, detail: 'writer 4.2 ran 2026a' },
            { kind: 'CUSTOMER_PATTERN', supports: local(wall), points: 1.6, detail: `1 other bookings at ${hhmm(local(wall))}` },
            { kind: 'CUSTOMER_PATTERN', supports: local(wall + HOUR), points: 0, detail: `0 other bookings at ${hhmm(local(wall + HOUR))}` },
          ],
        },
        { ...utcOnly, writerAppVersion: '4.2' },
      )
    }
    if (i < 160 && kind === 8) {
      return done(
        {
          ...undecided,
          reasonCode: 'INSUFFICIENT_EVIDENCE',
          reason: `The stored time could mean ${hhmm(local(wall))} or ${hhmm(local(wall + HOUR))}, and nothing on record settles it.`,
          candidates: [{ ...oldReading, score: 2.3 }, { ...newReading, score: 0 }],
          evidence: [
            { kind: 'WRITE_TIME', supports: null, points: 0, detail: publishedBy(payment.writtenAt, [...old, z.since]) },
            { kind: 'WRITER_VERSION', supports: null, points: 0, detail: 'tzdata of writer 4.3 is unknown' },
            { kind: 'CUSTOMER_PATTERN', supports: local(wall), points: 2.3, detail: `2 other bookings at ${hhmm(local(wall))}` },
            { kind: 'CUSTOMER_PATTERN', supports: local(wall + HOUR), points: 0, detail: `0 other bookings at ${hhmm(local(wall + HOUR))}` },
          ],
        },
        utcOnly,
      )
    }
    if (i < 160 && kind === 9) {
      return done(
        {
          ...undecided,
          reasonCode: 'CONFLICTING_EVIDENCE',
          reason: 'The app version points to one time and the customer’s other bookings point to the other.',
          candidates: [{ ...oldReading, score: 5 }, { ...newReading, score: 3.7 }],
          evidence: [
            { kind: 'WRITE_TIME', supports: null, points: 0, detail: publishedBy(payment.writtenAt, [...old, z.since]) },
            { kind: 'WRITER_VERSION', supports: local(wall), points: 5, detail: 'writer 4.2 ran 2026a' },
            { kind: 'CUSTOMER_PATTERN', supports: local(wall), points: 0, detail: `0 other bookings at ${hhmm(local(wall))}` },
            { kind: 'CUSTOMER_PATTERN', supports: local(wall + HOUR), points: 3.7, detail: `6 other bookings at ${hhmm(local(wall + HOUR))}` },
          ],
        },
        { ...utcOnly, writerAppVersion: '4.2' },
      )
    }
    if (i < 160 && kind === 10) {
      // British Columbia: most of it, the southeast on Alberta time, and Peace River, which never changed.
      const v = ZONES['America/Vancouver']
      const e = ZONES['America/Edmonton']
      const stored = at(wall, v.old)
      const edmonton = known.includes(e.since) ? e.now : e.old
      return done(
        {
          ...undecided,
          zoneId: null,
          oldDueAt: stored,
          reasonCode: 'REGION_SPANS_ZONES',
          reason: 'Only the province is on record. BC has several zones and they give different answers.',
          candidates: [
            { zoneId: 'America/Vancouver', local: local(wall), correctedUtc: at(wall, v.now), tzVersions: ['2025c'], score: 0 },
            { zoneId: 'America/Edmonton', local: local(wall + HOUR), correctedUtc: at(wall + HOUR, edmonton), tzVersions: ['2025c'], score: 0 },
            { zoneId: 'America/Dawson_Creek', local: local(wall + HOUR), correctedUtc: stored, tzVersions: ['2025c'], score: 0 },
          ],
          evidence: [{ kind: 'WRITE_TIME', supports: null, points: 0, detail: publishedBy(early.writtenAt, ['2025c']) }],
        },
        { ...early, storageCase: 'UTC_ONLY', localDateTime: null, zoneId: null },
      )
    }
    if (i < 160 && kind === 11) {
      return done(
        {
          ...undecided,
          oldDueAt: toIso(wall - z.now * HOUR + 17 * 60_000),
          reasonCode: 'STORED_MATCHES_NO_RELEASE',
          reason: 'The stored time does not fit the saved local time under any release that was loaded.',
          evidence: [{ kind: 'MATCHING_RELEASE', supports: base.intendedLocal, points: 0, detail: 'stored value fits none' }],
        },
        { ...early, localDateTime: local(wall) },
      )
    }
    return done({}, {})
  })
  return rows
    .sort((a, b) => (a.row.paymentId < b.row.paymentId ? -1 : 1))
    .map((r, i) => ({ ...r, bucket: i % 100 }))
}
