import { describe, expect, it, vi } from 'vitest'
import type { MigrationRow } from './api/client'
import { customerClock, formatLocal, formatOffset, formatSpan, formatUtc, instant, offsetBetween, parseOffset } from './time'

const row = (over: Partial<MigrationRow>): MigrationRow => ({
  migrationId: 'm',
  paymentId: 'p',
  classification: 'REPAIRABLE',
  state: 'PLANNED',
  reasonCode: 'LOCAL_TIME_KNOWN',
  reason: '',
  zoneId: 'America/Vancouver',
  intendedLocal: '2027-01-04T09:00:00',
  oldDueAt: '2027-01-04T17:00:00Z',
  proposedDueAt: '2027-01-04T16:00:00Z',
  candidates: [],
  evidence: [],
  reversible: false,
  ...over,
})
const reading = (zoneId: string, local: string, correctedUtc: string | null) => ({ zoneId, local, correctedUtc, tzVersions: ['2025c'], score: 0 })

describe('offsets come from the API', () => {
  it('works out UTC-07:00 for Vancouver in January 2027, where old browser data says UTC-08:00', () => {
    const clock = customerClock(row({}))!
    expect(clock).toEqual({ zoneId: 'America/Vancouver', offsetMin: -420 })
    expect(formatLocal(instant('2027-01-04T17:00:00Z'), clock)).toBe('Mon 4 Jan 2027 10:00')
  })

  it('never asks the browser about a zone', () => {
    const intl = vi.spyOn(Intl, 'DateTimeFormat')
    const local = vi.spyOn(Date.prototype, 'getHours')
    const zone = vi.spyOn(Date.prototype, 'getTimezoneOffset')
    formatLocal(0, customerClock(row({}))!)
    formatUtc('2027-01-04T17:00:00Z')
    for (const spy of [intl, local, zone]) expect(spy).not.toHaveBeenCalled()
  })

  it('handles half-hour offsets and dates either side of midnight', () => {
    expect(offsetBetween('2027-01-05T00:15:00', '2027-01-04T18:45:00Z')).toBe(330)
    expect(formatLocal(instant('2027-01-05T03:30:00Z'), { zoneId: 'America/St_Johns', offsetMin: -210 })).toBe('Tue 5 Jan 2027 00:00')
    expect(formatOffset(-210)).toBe('UTC-03:30')
    expect(formatOffset(0)).toBe('UTC+00:00')
  })
})

describe('which clock a row is on', () => {
  const vancouver = reading('America/Vancouver', '2027-01-04T09:00:00', '2027-01-04T16:00:00Z')
  const edmonton = reading('America/Edmonton', '2027-01-04T10:00:00', '2027-01-04T16:00:00Z')
  const dawson = reading('America/Dawson_Creek', '2027-01-04T10:00:00', '2027-01-04T17:00:00Z')
  const open = { zoneId: null, intendedLocal: null, proposedDueAt: null }

  it('is unknown while the readings are in different zones', () => {
    expect(customerClock(row({ ...open, candidates: [vancouver, dawson] }))).toBeNull()
  })
  it('is known when both readings share it', () => {
    const later = reading('America/Vancouver', '2027-01-04T10:00:00', '2027-01-04T17:00:00Z')
    expect(customerClock(row({ ...open, candidates: [vancouver, later] }))?.offsetMin).toBe(-420)
  })
  it('follows the approved reading', () => {
    expect(customerClock(row({ ...open, proposedDueAt: dawson.correctedUtc, candidates: [vancouver, dawson] }))?.zoneId).toBe('America/Dawson_Creek')
  })
  it('stays unknown if two zones fit the approved time', () => {
    expect(customerClock(row({ ...open, proposedDueAt: '2027-01-04T16:00:00Z', candidates: [vancouver, edmonton] }))).toBeNull()
  })
  it('is unknown when the reading has no single UTC time', () => {
    expect(customerClock(row({ ...open, candidates: [{ ...vancouver, correctedUtc: null }] }))).toBeNull()
  })
})

it.each([
  ['-07:00', -420],
  ['UTC+05:30', 330],
  ['7', null],
  ['-19:00', null],
  ['-07:75', null],
])('reads the offset %s as %s', (text, minutes) => expect(parseOffset(text)).toBe(minutes))

it.each([
  [3_600_000, '1 h'],
  [-5_400_000, '1 h 30 min'],
  [1_020_000, '17 min'],
])('says %i ms as %s', (ms, text) => expect(formatSpan(ms)).toBe(text))
