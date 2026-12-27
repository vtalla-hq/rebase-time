/*
 * Every offset shown here comes from the API: a local time next to the UTC instant it stands for.
 * The browser's own timezone data is never used, because it may predate the law change the row is
 * about. So: no Intl, no toLocaleString, and only getUTC* on dates.
 */
import type { MigrationRow } from './api/client'

const MINUTE = 60_000
export const HOUR = 60 * MINUTE
const DAYS = ['Sun', 'Mon', 'Tue', 'Wed', 'Thu', 'Fri', 'Sat']
const MONTHS = ['Jan', 'Feb', 'Mar', 'Apr', 'May', 'Jun', 'Jul', 'Aug', 'Sep', 'Oct', 'Nov', 'Dec']

/** A customer's clock: which zone, and its offset from UTC in minutes. */
export interface Clock {
  zoneId: string
  offsetMin: number
}

export const instant = (iso: string) => Date.parse(iso)

/** Reads a time without an offset as if it were UTC, so it can be compared and formatted. */
export const wallClock = (local: string) => Date.parse(`${local}Z`)

export const toIso = (ms: number) => new Date(ms).toISOString().replace('.000Z', 'Z')

const pad = (n: number) => String(n).padStart(2, '0')

export function formatTime(wall: number): string {
  const d = new Date(wall)
  const s = d.getUTCSeconds()
  return `${pad(d.getUTCHours())}:${pad(d.getUTCMinutes())}${s ? `:${pad(s)}` : ''}`
}

export function formatDate(wall: number): string {
  const d = new Date(wall)
  return `${DAYS[d.getUTCDay()]} ${d.getUTCDate()} ${MONTHS[d.getUTCMonth()]} ${d.getUTCFullYear()}`
}

export function formatOffset(minutes: number): string {
  const abs = Math.abs(minutes)
  return `UTC${minutes < 0 ? '-' : '+'}${pad(Math.floor(abs / 60))}:${pad(abs % 60)}`
}

/** For log entries and other moments that belong to no customer. */
export const formatUtc = (iso: string) => {
  const ms = Math.floor(instant(iso) / 1000) * 1000
  return `${formatDate(ms)} ${formatTime(ms)} UTC`
}

/** Rewrites UTC instants inside a server's sentence the way the rest of the page shows them. */
export const withPlainTimes = (text: string) => text.replace(/\d{4}-\d\d-\d\dT[\d:.]+Z/g, formatUtc)

export const formatLocal = (ms: number, clock: Clock) =>
  `${formatDate(ms + clock.offsetMin * MINUTE)} ${formatTime(ms + clock.offsetMin * MINUTE)}`

export const onClock = (ms: number, clock: Clock) => ms + clock.offsetMin * MINUTE

/** The offset that makes `local` and `utc` the same moment, or null if no real clock has it. */
export function offsetBetween(local: string, utc: string): number | null {
  const minutes = (wallClock(local) - instant(utc)) / MINUTE
  return Number.isInteger(minutes) && Math.abs(minutes) <= 18 * 60 ? minutes : null
}

const clockOf = (zoneId: string | null | undefined, local?: string | null, utc?: string | null) => {
  if (!zoneId || !local || !utc) return null
  const offsetMin = offsetBetween(local, utc)
  return offsetMin === null ? null : { zoneId, offsetMin }
}

export const candidateClock = (c: MigrationRow['candidates'][number]): Clock | null =>
  clockOf(c.zoneId, c.local, c.correctedUtc)

/**
 * The customer's clock under the new rules, or null if the API has not settled on one. It is used
 * for the old time too. That is right unless a clock change falls between the two times.
 */
export function customerClock(row: MigrationRow): Clock | null {
  // The API leaves the zone out when every zone of the region gives the same answer.
  const decided = clockOf(row.zoneId ?? 'every zone in the region', row.intendedLocal, row.proposedDueAt)
  if (decided) return decided
  // Otherwise the readings must agree. After an approval, only those for the approved time count.
  const due = row.proposedDueAt
  const readings = row.candidates.filter((c) => !due || (c.correctedUtc && instant(c.correctedUtc) === instant(due)))
  const [first, ...rest] = readings.map(candidateClock)
  return first && rest.every((o) => o?.zoneId === first.zoneId && o.offsetMin === first.offsetMin) ? first : null
}

const DAY = 24 * HOUR
export const startOfDay = (wall: number) => Math.floor(wall / DAY) * DAY

/** " next day" when a time falls on another date than the one shown beside it. */
export function dayNote(wall: number, shownDay: number): string {
  const days = (startOfDay(wall) - startOfDay(shownDay)) / DAY
  if (!days) return ''
  if (days === 1) return ' next day'
  if (days === -1) return ' day before'
  return ` ${formatDate(wall)}`
}

/** The date a row is listed under: the new time's, else the first reading's, else the stored one's. */
export function shownDay(row: MigrationRow): number {
  const clock = customerClock(row)
  const offset = (clock?.offsetMin ?? 0) * MINUTE
  if (row.proposedDueAt) return startOfDay(instant(row.proposedDueAt) + offset)
  const readings = row.candidates.map((c) => wallClock(c.local))
  return startOfDay(readings.length ? Math.min(...readings) : instant(row.oldDueAt) + offset)
}

/** "1 h", "30 min", "1 h 30 min". */
export function formatSpan(ms: number): string {
  const total = Math.round(Math.abs(ms) / MINUTE)
  const h = Math.floor(total / 60)
  const m = total % 60
  return [h ? `${h} h` : '', m || !h ? `${m} min` : ''].filter(Boolean).join(' ')
}

/** Parses "-07:00" (or "UTC-07:00") into minutes. */
export function parseOffset(text: string): number | null {
  const m = /^(?:UTC)?([+-])(\d{2}):([0-5]\d)$/.exec(text.trim())
  if (!m) return null
  const minutes = Number(m[2]) * 60 + Number(m[3])
  return minutes > 18 * 60 ? null : m[1] === '-' ? -minutes : minutes
}
