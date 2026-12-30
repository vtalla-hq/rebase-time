import { render, screen, waitFor, within } from '@testing-library/react'
import userEvent from '@testing-library/user-event'
import { beforeEach, expect, it, vi } from 'vitest'
import { App, type Demo } from './App'
import { createApi, type Fetch, unwrap } from './api/client'
import { readToken } from './api/session'
import { createMockServer, demoSubject, demoToken } from './mock/server'
import { FrontPage } from './screens/FrontPage'

let requests: Request[]
let server: Fetch
let demo: Demo

beforeEach(() => {
  requests = []
  server = createMockServer({ size: 160 })
  demo = {
    fetch: (r) => {
      requests.push(r.clone())
      return server(r)
    },
    token: demoToken,
    subject: demoSubject,
  }
})

const writes = () => requests.filter((r) => r.method !== 'GET')
const operator = () => createApi({ fetch: server, token: demoToken('operator') })
const active = async () => (await unwrap(operator().GET('/api/v1/migrations')))[0]!

async function openReview(why: RegExp) {
  window.location.hash = '#/review'
  render(<App demo={demo} />)
  const row = (await screen.findAllByRole('row', { name: why }))[0]!
  await userEvent.click(within(row).getByRole('button'))
  return screen.findByRole('region', { name: /^Payment/ })
}

it('labels the demo and lists every migration with its state', async () => {
  render(<App demo={demo} />)
  expect(screen.getByText('Demo data.')).toBeVisible()
  const row = await screen.findByRole('row', { name: /Prairies, NWT and BC/ })
  expect(row).toHaveTextContent('2025c to 2026f')
  expect(row).toHaveTextContent('Dry run ready')
  expect(screen.getByRole('button', { name: 'New dry run' })).toBeDisabled()
})

it('reads the list once more when the work stops, so it never shows old states', async () => {
  const user = userEvent.setup()
  const m = await active()
  let stoppedAt = Infinity
  const fetch: Fetch = async (r) => {
    const answer = await demo.fetch(r)
    if (r.method === 'GET' && r.url.endsWith(`/migrations/${m.id}`) && (await answer.clone().json()).status === 'PAUSED')
      stoppedAt = Math.min(stoppedAt, requests.length)
    return answer
  }
  window.location.hash = `#/migrations/${m.id}`
  render(<App demo={{ ...demo, fetch }} />)
  await user.click(await screen.findByRole('button', { name: 'Run 1% trial' }))
  await user.click(within(screen.getByRole('dialog')).getByRole('button', { name: 'Run 1% trial' }))
  await screen.findByRole('button', { name: 'Resume' }, { timeout: 4000 })
  await waitFor(() => expect(requests.slice(stoppedAt).some((r) => r.url.includes('/rows'))).toBe(true))
})

it('runs the trial, resumes and undoes, asking before each step', async () => {
  const user = userEvent.setup()
  const m = await active()
  window.location.hash = `#/migrations/${m.id}`
  render(<App demo={demo} />)

  await user.click(await screen.findByRole('button', { name: 'Run 1% trial' }))
  expect(writes()).toHaveLength(0)
  await user.click(within(screen.getByRole('dialog')).getByRole('button', { name: 'Run 1% trial' }))
  await waitFor(() => expect(writes()).toHaveLength(1))
  expect(await writes()[0]!.json()).toEqual({ percent: 1 })

  await user.click(await screen.findByRole('button', { name: 'Resume' }, { timeout: 4000 }))
  const dialog = screen.getByRole('dialog')
  expect(dialog).toHaveTextContent(/still need a person/)
  await user.clear(within(dialog).getByRole('spinbutton'))
  await user.type(within(dialog).getByRole('spinbutton'), '0')
  await user.click(within(dialog).getByRole('button', { name: 'Resume' }))
  expect(await within(dialog).findByRole('alert')).toHaveTextContent('from 1 to 100')
  expect(writes()).toHaveLength(1)
  await user.click(within(dialog).getByRole('button', { name: 'Go back' }))

  await user.click(screen.getByRole('button', { name: 'Undo everything' }))
  await user.click(within(screen.getByRole('dialog')).getByRole('button', { name: 'Undo everything' }))
  expect(within(screen.getByRole('dialog')).getByRole('alert')).toHaveTextContent('Write a reason')
  await user.type(within(screen.getByRole('dialog')).getByRole('textbox'), 'Wrong release')
  await user.click(within(screen.getByRole('dialog')).getByRole('button', { name: 'Undo everything' }))
  expect(await screen.findByText(/put back to the old time/, {}, { timeout: 4000 })).toBeVisible()
}, 15_000)

it('explains a repair with times before and after, zone and offset', async () => {
  const m = await active()
  window.location.hash = `#/migrations/${m.id}`
  render(<App demo={demo} />)
  const row = (await screen.findAllByRole('row', { name: /Local time on record/ }))[0]!
  await userEvent.click(within(row).getByRole('button'))
  const detail = await screen.findByRole('region', { name: /^Payment/ })
  expect(detail).toHaveTextContent(/Would run at \d\d:\d\d, 1 h late\. Move it to \d\d:\d\d\./)
  const after = within(detail).getByRole('row', { name: /^After/ })
  expect(after).toHaveTextContent(/America\/\w+, UTC-0[567]:00/)
  expect(after).toHaveTextContent('UTC+00:00')
  expect(within(detail).getByRole('heading', { name: /^Why/ })).toBeVisible()
  expect(detail).toHaveTextContent('Which rules fit')
})

it('says so when a move crosses midnight', async () => {
  const m = await active()
  window.location.hash = `#/migrations/${m.id}`
  render(<App demo={demo} />)
  const row = (await screen.findAllByRole('row', { name: /23:00/ }))[0]!
  expect(row).toHaveTextContent(/00:00 next day/)
})

it('makes the reviewer choose a time and give a reason, then opens the next payment', async () => {
  const detail = await openReview(/not enough evidence/)
  const title = within(detail).getByRole('heading', { level: 2 }).textContent
  const approve = within(detail).getByRole('button', { name: 'Approve this time' })
  await userEvent.click(approve)
  expect(within(detail).getByRole('alert')).toHaveTextContent('Pick the time')
  await userEvent.click(within(detail).getByRole('radio', { name: /^A\. / }))
  await userEvent.click(approve)
  expect(within(detail).getByRole('alert')).toHaveTextContent('Write a reason')
  expect(writes()).toHaveLength(0)

  await userEvent.type(within(detail).getByRole('textbox', { name: /Reason/ }), 'Customer confirmed by phone')
  await userEvent.click(approve)
  expect(await screen.findByText('Time approved. Next payment opened.')).toBeInTheDocument()
  const body = await writes()[0]!.json()
  expect(body).toMatchObject({ decision: 'APPROVE', reason: 'Customer confirmed by phone' })
  expect(body.dueAt).toMatch(/^2027-.*Z$/)
  expect(screen.getByRole('heading', { level: 2 }).textContent).not.toBe(title)
})

it('rejects without needing a time', async () => {
  const detail = await openReview(/several time zones/)
  await userEvent.type(within(detail).getByRole('textbox', { name: /Reason/ }), 'Customer will rebook')
  await userEvent.click(within(detail).getByRole('button', { name: 'Leave it alone' }))
  await waitFor(() => expect(writes()).toHaveLength(1))
  expect(await writes()[0]!.json()).toEqual({ decision: 'REJECT', reason: 'Customer will rebook' })
})

it('turns another time and its offset into UTC without the browser’s zone', async () => {
  const user = userEvent.setup()
  const detail = await openReview(/fits no known rules/)
  await user.click(within(detail).getByRole('radio', { name: 'Another time' }))
  const when = within(detail).getByLabelText('Local date and time')
  await user.type(when, '2027-01-04T21:30')
  await user.type(within(detail).getByLabelText('Offset from UTC'), '-07:00')
  expect(within(detail).getByText('= Tue 5 Jan 2027 04:30 UTC')).toBeVisible()
  await user.type(within(detail).getByRole('textbox', { name: /Reason/ }), 'By email')
  await user.click(within(detail).getByRole('button', { name: 'Approve this time' }))
  await waitFor(() => expect(writes()).toHaveLength(1))
  expect((await writes()[0]!.json()).dueAt).toBe('2027-01-05T04:30:00Z')
})

it('shows an auditor everything and offers no way to change it', async () => {
  const m = await active()
  const api = operator()
  await unwrap(api.POST('/api/v1/migrations/{id}/start', { params: { path: { id: m.id } }, body: { percent: 100 } }))
  await active() // one poll moves one batch
  await unwrap(api.POST('/api/v1/migrations/{id}/pause', { params: { path: { id: m.id } }, body: { reason: 'Lunch' } }))

  window.location.hash = `#/migrations/${m.id}`
  render(<App demo={demo} />)
  // Moved rows, a paused migration: an operator has every control here.
  expect(await screen.findByRole('button', { name: 'Undo everything' })).toBeVisible()
  await userEvent.selectOptions(screen.getByRole('combobox', { name: 'Role' }), 'auditor')
  expect(await screen.findByText(/You have the auditor role/)).toBeVisible()

  const allowed = /^(Skip to content|Close|Show more.*|[0-9a-f]{8})$/
  const onlyReads = () => screen.getAllByRole('button').every((b) => allowed.test(b.textContent ?? ''))
  await userEvent.click(screen.getByRole('link', { name: /Moved and checked/ }))
  await userEvent.click((await screen.findAllByRole('button', { name: /^[0-9a-f]{8}$/ }))[0]!)
  expect(await screen.findByRole('region', { name: /^Payment/ })).toHaveTextContent('Moved from')
  expect(onlyReads()).toBe(true)

  await userEvent.click(screen.getByRole('link', { name: /^Review/ }))
  await userEvent.click((await screen.findAllByRole('button', { name: /^[0-9a-f]{8}$/ }))[0]!)
  expect(await screen.findByText(/An operator has to decide/)).toBeVisible()
  expect(onlyReads()).toBe(true)
  expect(screen.queryByRole('radio')).toBeNull()
  expect(writes()).toHaveLength(0)
})

/** Runs the migration at 100% until the server stops moving by itself. */
async function runToEnd(id: string) {
  await unwrap(operator().POST('/api/v1/migrations/{id}/start', { params: { path: { id } }, body: { percent: 100 } }))
  let m = await active()
  for (let i = 0; i < 20 && m.status === 'RUNNING' && m.counts.PLANNED; i++) m = await active()
  return m
}

const rowsIn = async (id: string, state: 'MOVED' | 'NEEDS_REVIEW') =>
  (await unwrap(operator().GET('/api/v1/migrations/{id}/rows', { params: { path: { id }, query: { state } } }))).items

it('accepts a failed check with a reason, and never calls the row checked', async () => {
  const { id } = await active()
  expect((await runToEnd(id)).status).toBe('PAUSED')
  const [failed] = await rowsIn(id, 'MOVED')
  window.location.hash = `#/migrations/${id}?show=MOVED&row=${failed!.paymentId}`
  render(<App demo={demo} />)
  const detail = await screen.findByRole('region', { name: /^Payment/ })
  expect(detail).toHaveTextContent('Check failed')
  expect(detail).toHaveTextContent(/It is stored as \w+ \d+ \w+ 2027 \d\d:\d\d UTC instead of/)
  expect(within(detail).getByRole('button', { name: 'Undo this move' })).toBeVisible()

  await userEvent.click(within(detail).getByRole('button', { name: 'Accept as it is' }))
  const dialog = screen.getByRole('dialog')
  await userEvent.click(within(dialog).getByRole('button', { name: 'Accept as it is' }))
  expect(within(dialog).getByRole('alert')).toHaveTextContent('Write a reason')
  expect(writes()).toHaveLength(0)
  await userEvent.type(within(dialog).getByRole('textbox'), 'Customer asked for the later time')
  await userEvent.click(within(dialog).getByRole('button', { name: 'Accept as it is' }))

  expect(await screen.findByText('Accepted by demo.operator, not confirmed.')).toBeVisible()
  expect(await writes()[0]!.json()).toEqual({ decision: 'ACCEPT_FAILURE', reason: 'Customer asked for the later time' })
  expect(screen.getByRole('row', { name: new RegExp(failed!.paymentId.slice(0, 8)) })).toHaveTextContent('Check failed, accepted')
  expect(detail).not.toHaveTextContent('Moved and checked')
  expect(screen.queryByRole('button', { name: 'Accept as it is' })).toBeNull()
  expect(within(detail).getByRole('heading', { level: 2 })).toHaveFocus()

  window.location.hash = `#/audit?paymentId=${failed!.paymentId}`
  expect(await screen.findByRole('row', { name: /Accepted a failed check.*Customer asked for the later time/ })).toBeVisible()
})

it('lets an auditor read a failed check but not accept it', async () => {
  const { id } = await active()
  await runToEnd(id)
  const [failed] = await rowsIn(id, 'MOVED')
  window.location.hash = `#/migrations/${id}?show=MOVED&row=${failed!.paymentId}`
  render(<App demo={demo} />)
  expect(await screen.findByRole('button', { name: 'Accept as it is' })).toBeVisible()
  await userEvent.selectOptions(screen.getByRole('combobox', { name: 'Role' }), 'auditor')
  expect(await screen.findByText(/What the check found/)).toBeVisible()
  expect(screen.queryByRole('button', { name: 'Accept as it is' })).toBeNull()
})

it('stays open at 100% until the last review is decided', async () => {
  const { id } = await active()
  await runToEnd(id)
  expect((await runToEnd(id)).status, 'still wrong, so it pauses again').toBe('PAUSED')
  const decide = (paymentId: string, decision: 'REJECT' | 'ACCEPT_FAILURE') =>
    unwrap(operator().POST('/api/v1/migrations/{id}/rows/{paymentId}/decision', { params: { path: { id, paymentId } }, body: { decision, reason: 'x' } }))
  for (const r of await rowsIn(id, 'MOVED')) await decide(r.paymentId, 'ACCEPT_FAILURE')
  expect((await runToEnd(id)).status).toBe('RUNNING')

  const open = await rowsIn(id, 'NEEDS_REVIEW')
  window.location.hash = `#/migrations/${id}`
  render(<App demo={demo} />)
  expect(await screen.findByText(new RegExp(`It stays open until ${open.length} decisions are made`))).toBeVisible()
  for (const r of open) await decide(r.paymentId, 'REJECT')
  expect(await screen.findByText(/1 of them failed the check and was accepted by a person/, {}, { timeout: 4000 })).toBeVisible()
}, 10_000)

it('shows the server’s own words when a step is refused', async () => {
  const m = await active()
  window.location.hash = `#/migrations/${m.id}`
  render(<App demo={demo} />)
  await userEvent.click(await screen.findByRole('button', { name: 'Run 1% trial' }))
  // Someone else drops it first.
  await unwrap(operator().POST('/api/v1/migrations/{id}/cancel', { params: { path: { id: m.id } }, body: { reason: 'x' } }))
  await userEvent.click(within(screen.getByRole('dialog')).getByRole('button', { name: 'Run 1% trial' }))
  expect(await within(screen.getByRole('dialog')).findByRole('alert')).toHaveTextContent('The migration is CANCELLED')
  // The page behind it catches up.
  expect(await screen.findByText('Dropped before anything was moved.')).toBeInTheDocument()
})

it('filters the audit log by payment and shows old and new values', async () => {
  window.location.hash = '#/audit'
  render(<App demo={demo} />)
  const entry = (await screen.findAllByRole('row', { name: /Moved a payment/ }))[0]!
  expect(entry.querySelector('del')).toHaveTextContent(/2027 .* UTC/)
  expect(entry.querySelector('ins')).toHaveTextContent(/2027 .* UTC/)
  await userEvent.click(within(entry).getByRole('link'))
  await waitFor(() => expect(screen.getAllByRole('row')).toHaveLength(2))
  await userEvent.clear(screen.getByLabelText('Payment ID'))
  await userEvent.type(screen.getByLabelText('Payment ID'), 'abc')
  await userEvent.click(screen.getByRole('button', { name: 'Show' }))
  expect(screen.getByRole('alert')).toHaveTextContent('whole payment ID')
})

const jwt = (claims: object) => `x.${btoa(JSON.stringify(claims)).replaceAll('=', '')}.y`

it('refuses a token without a known role and sends a good one with each call', async () => {
  const fetched = vi.spyOn(globalThis, 'fetch').mockImplementation(async () => Response.json([]))
  render(<App />)
  const field = screen.getByLabelText('Access token')
  await userEvent.type(field, jwt({ sub: 'sam', roles: ['guest'] }))
  await userEvent.click(screen.getByRole('button', { name: 'Sign in' }))
  expect(screen.getByRole('alert')).toHaveTextContent('operator or auditor')
  await userEvent.clear(field)
  const good = jwt({ sub: 'sam', roles: ['auditor'] })
  await userEvent.type(field, good)
  await userEvent.click(screen.getByRole('button', { name: 'Sign in' }))
  expect(await screen.findByText('sam, auditor')).toBeVisible()
  expect(screen.queryByText('Demo data.')).toBeNull()
  const sent = fetched.mock.calls[0]![0] as Request
  expect(sent.headers.get('Authorization')).toBe(`Bearer ${good}`)
  fetched.mockRestore()
})

it('signs out when the server stops accepting the token', async () => {
  const fetched = vi.spyOn(globalThis, 'fetch').mockImplementation(async () => new Response(null, { status: 401 }))
  sessionStorage.setItem('rebase.token', jwt({ sub: 'sam', roles: ['operator'] }))
  render(<App />)
  expect(await screen.findByText('Your session has ended. Sign in again.')).toBeVisible()
  expect(sessionStorage.getItem('rebase.token')).toBeNull()
  fetched.mockRestore()
})

it('reads names outside ASCII from a token', () => {
  const claims = btoa(String.fromCharCode(...new TextEncoder().encode(JSON.stringify({ sub: 'Zoé', roles: ['operator'] }))))
  expect(readToken(`x.${claims}.y`)).toEqual({ subject: 'Zoé', role: 'operator' })
})

it('has a server that refuses an auditor’s writes, not only a screen that hides them', async () => {
  const m = await active()
  const auditor = createApi({ fetch: server, token: demoToken('auditor') })
  const call = unwrap(auditor.POST('/api/v1/migrations/{id}/start', { params: { path: { id: m.id } }, body: { percent: 1 } }))
  await expect(call).rejects.toMatchObject({ status: 403 })
})

it('shows the front page at #/ in demo mode and opens the console at #/migrations', async () => {
  render(<App demo={{ ...demo, front: FrontPage }} />)
  expect(screen.getByRole('heading', { level: 1, name: /9:00 payment due in Vancouver.*10:00/ })).toBeVisible()
  const evidence = screen.getByRole('table', { name: /Comparison of Rebase/ })
  expect(evidence).toHaveTextContent('174,685')
  expect(evidence).toHaveTextContent('58,134')
  expect(screen.queryByText('Demo data.')).toBeNull()

  window.location.hash = '#/migrations'
  window.dispatchEvent(new HashChangeEvent('hashchange'))
  expect(await screen.findByText('Demo data.')).toBeVisible()
  expect(await screen.findByRole('row', { name: /Prairies, NWT and BC/ })).toBeVisible()
})

it('scrubs the temporal rebase preview and shows verified benchmark numbers in System proof', async () => {
  const user = userEvent.setup()
  const m = await active()
  window.location.hash = `#/migrations/${m.id}`
  render(<App demo={demo} />)

  const beforeRadio = await screen.findByRole('radio', { name: /Before \(2025c UTC\)/ })
  const afterRadio = screen.getByRole('radio', { name: /After \(2026f Rebased\)/ })
  expect(afterRadio).toBeChecked()
  await user.click(beforeRadio)
  expect(beforeRadio).toBeChecked()
  expect(screen.getByText('0m · 2025c')).toBeVisible()

  await user.click(screen.getByRole('link', { name: 'System proof' }))
  expect(await screen.findByRole('heading', { level: 1, name: 'System proof' })).toBeVisible()
  expect(screen.getByText('31 ms')).toBeVisible()
  expect(screen.getByText('0 / 0 / 0')).toBeVisible()
})
