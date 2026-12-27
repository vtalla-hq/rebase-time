/* What the API's codes mean, in the words an operator would use. Unknown codes are shown as they are. */
import type { Migration, MigrationStatus, Payment, RowState } from './api/client'

export const STATE: Record<RowState, string> = {
  PLANNED: 'Ready to move',
  CLAIMED: 'Being moved',
  MOVED: 'Moved, not yet checked',
  VERIFIED: 'Moved and checked',
  NEEDS_REVIEW: 'Needs a person',
  REJECTED: 'Left alone',
  OVERTAKEN: 'Ran or changed first',
  REVERTED: 'Undone',
  UNAFFECTED: 'Not affected',
}

export const STATUS: Record<MigrationStatus, string> = {
  SCANNING: 'Scanning',
  READY: 'Dry run ready',
  RUNNING: 'Moving',
  PAUSED: 'Paused',
  COMPLETED: 'Finished',
  CANCELLED: 'Dropped',
  REVERTING: 'Undoing',
  REVERTED: 'Undone',
}

const REASON: Record<string, string> = {
  STORED_MATCHES_TARGET: 'Already right under the new rules',
  RULES_AGREE: 'Old and new rules give the same time',
  NOTHING_STORED: 'No fixed time is stored, so nothing is out of date',
  INFERRED_CURRENT: 'Most likely written with the new rules',
  LOCAL_TIME_KNOWN: 'Local time on record, stored time out of date',
  WRITTEN_BEFORE_CHANGE: 'Written before the rules changed',
  INFERRED_OUTDATED: 'Most likely written with the old rules',
  ALREADY_DUE: 'Already due when it was scanned',
  MISSING_DATA: 'A needed value is missing',
  ZONE_UNKNOWN: 'The time zone is missing or unknown',
  REGION_UNKNOWN: 'The region is missing or unknown',
  REGION_SPANS_ZONES: 'The region has several time zones',
  INSUFFICIENT_EVIDENCE: 'Two readings, not enough evidence',
  CONFLICTING_EVIDENCE: 'The evidence disagrees',
  STORED_MATCHES_NO_RELEASE: 'Stored time fits no known rules',
  LOCAL_TIME_SKIPPED: 'The clock skips this local time',
  LOCAL_TIME_REPEATED: 'This local time happens twice',
}
export const reasonTitle = (code: string) => REASON[code] ?? code

const EVIDENCE: Record<string, string> = {
  WRITE_TIME: 'When it was written',
  WRITER_VERSION: 'What wrote it',
  CUSTOMER_PATTERN: 'This customer’s other bookings',
  CUSTOMER_ZONE: 'Zones this customer uses',
  MATCHING_RELEASE: 'Which rules fit',
  SKIPPED_HOUR: 'Skipped hour',
}
export const evidenceTitle = (kind: string) => EVIDENCE[kind] ?? kind

const ACTION: Record<string, string> = {
  MIGRATION_CREATED: 'Started a dry run',
  MIGRATION_STARTED: 'Started moving',
  MIGRATION_PAUSED: 'Paused',
  MIGRATION_CANCELLED: 'Dropped the migration',
  MIGRATION_REVERTED: 'Undid the migration',
  ROW_MOVED: 'Moved a payment',
  ROW_REVERTED: 'Undid a move',
  ROW_APPROVED: 'Approved a time',
  ROW_REJECTED: 'Left a payment alone',
  VERIFY_FAILED: 'A check failed',
  LATE_POLICY_CHANGED: 'Changed the late policy',
  PAYMENT_CANCELLED: 'Cancelled a payment',
  HELD_RUN_NOW: 'Ran a held payment',
  HELD_SKIP: 'Skipped a held payment',
}
export const actionTitle = (action: string) => ACTION[action] ?? action

export const LATE: Record<string, string> = {
  RUN_NOW: 'Its right time had already passed, so it was set to run at once.',
  SKIP_NOTIFY: 'Its right time had already passed, so it was skipped and the customer is told.',
  ASK: 'Its right time had already passed, so it is held until a person decides.',
}

export const STORED_AS: Record<Payment['storageCase'], string> = {
  LOCAL_ZONE: 'Local time and zone',
  UTC_ZONE: 'UTC time and zone, no local time',
  UTC_ONLY: 'UTC time only; zone guessed from the province',
  RECURRING: 'Repeating rule in local time',
}

export const count = (n: number, one: string, many = `${one}s`) => `${n.toLocaleString('en-CA')} ${n === 1 ? one : many}`

export const states = (m: Migration, ...of: RowState[]) => of.reduce((sum, s) => sum + (m.counts[s] ?? 0), 0)

/** One sentence on where a migration stands and what has really changed. */
export function standing(m: Migration): string {
  const moved = states(m, 'MOVED', 'VERIFIED')
  const planned = states(m, 'PLANNED', 'CLAIMED')
  switch (m.status) {
    case 'SCANNING':
      return 'Reading every scheduled payment. Nothing is changed.'
    case 'READY':
      return `Dry run: ${count(planned, 'payment')} would move. Nothing has been changed yet.`
    case 'RUNNING':
      return `Moving up to ${m.rolloutPercent}% of rows. ${count(moved, 'payment')} moved so far.`
    case 'PAUSED':
      return `Stopped at ${m.rolloutPercent}%. ${count(moved, 'payment')} moved, ${planned.toLocaleString('en-CA')} still to go.`
    case 'COMPLETED':
      return `${count(moved, 'payment')} moved.`
    case 'CANCELLED':
      return 'Dropped before anything was moved.'
    case 'REVERTING':
      return `Putting payments back. ${moved.toLocaleString('en-CA')} left.`
    case 'REVERTED':
      return `${count(states(m, 'REVERTED'), 'payment')} put back to the old time.`
  }
}
