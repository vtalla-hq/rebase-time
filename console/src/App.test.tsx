import { render, screen, waitFor, within } from '@testing-library/react'
import userEvent from '@testing-library/user-event'
import { beforeEach, expect, it, vi } from 'vitest'
import { App, type Demo } from './App'
import { createApi, type Fetch, unwrap } from './api/client'
import { readToken } from './api/session'
import { createMockServer, demoSubject, demoToken } from './mock/server'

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
