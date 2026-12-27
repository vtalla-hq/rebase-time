import createClient, { type Middleware } from 'openapi-fetch'
import type { components, paths } from './schema'

type Schemas = components['schemas']
export type Migration = Schemas['Migration']
export type MigrationRow = Schemas['MigrationRow']
export type Candidate = MigrationRow['candidates'][number]
export type Payment = Schemas['Payment']
export type AuditEntry = Schemas['AuditEntry']
export type RowState = Schemas['RowState']
export type MigrationStatus = Schemas['MigrationStatus']
export type Classification = Schemas['Classification']

/** An RFC 9457 answer from the server, or a network failure (status 0). */
export class ApiError extends Error {
  readonly status: number
  constructor(status: number, message: string) {
    super(message)
    this.status = status
  }
}

export type Fetch = (request: Request) => Promise<Response>

export function createApi(options: { fetch: Fetch; token?: string; onUnauthorized?: () => void }) {
  const client = createClient<paths>({ baseUrl: window.location.origin, fetch: options.fetch })
  const middleware: Middleware = {
    onRequest({ request }) {
      if (options.token) request.headers.set('Authorization', `Bearer ${options.token}`)
      return request
    },
    onResponse({ response }) {
      if (response.status === 401) options.onUnauthorized?.()
    },
    onError() {
      return new ApiError(0, 'No answer from the server. Check that it is running, then try again.')
    },
  }
  client.use(middleware)
  return client
}

export type Api = ReturnType<typeof createApi>

/** Turns openapi-fetch's result into a value or a thrown ApiError. */
export async function unwrap<T>(call: Promise<{ data?: T; error?: unknown; response: Response }>): Promise<T> {
  const { data, error, response } = await call
  if (response.ok && data !== undefined) return data
  const problem = (typeof error === 'object' ? error : null) as { detail?: string; title?: string } | null
  throw new ApiError(
    response.status,
    problem?.detail ?? problem?.title ?? `The server answered with status ${response.status}.`,
  )
}
