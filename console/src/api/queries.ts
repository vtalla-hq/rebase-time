import { useInfiniteQuery, useMutation, useQuery, useQueryClient } from '@tanstack/react-query'
import { unwrap, type Classification, type Migration, type RowState } from './client'
import { useSession } from './session'

const WORKING = new Set(['SCANNING', 'RUNNING', 'REVERTING'])
export const isWorking = (m?: Migration) => !!m && WORKING.has(m.status)
/** The server allows one of these at a time. */
export const isActive = (m: Migration) => !['COMPLETED', 'CANCELLED', 'REVERTED'].includes(m.status)

const POLL_MS = 1500

export function useMigrations() {
  const { api } = useSession()
  return useQuery({
    queryKey: ['migrations'],
    queryFn: () => unwrap(api.GET('/api/v1/migrations')),
    refetchInterval: (q) => (q.state.data?.some(isWorking) ? POLL_MS : false),
  })
}

export function useMigration(id: string) {
  const { api } = useSession()
  return useQuery({
    queryKey: ['migration', id],
    queryFn: () => unwrap(api.GET('/api/v1/migrations/{id}', { params: { path: { id } } })),
    refetchInterval: (q) => (isWorking(q.state.data) ? POLL_MS : false),
  })
}

export interface RowFilter {
  state?: RowState
  classification?: Classification
}

export function useRows(id: string, filter: RowFilter, live: boolean) {
  const { api } = useSession()
  return useInfiniteQuery({
    queryKey: ['rows', id, filter],
    initialPageParam: undefined as string | undefined,
    queryFn: ({ pageParam }) =>
      unwrap(
        api.GET('/api/v1/migrations/{id}/rows', {
          params: { path: { id }, query: { ...filter, cursor: pageParam, limit: 50 } },
        }),
      ),
    getNextPageParam: (page) => page.nextCursor ?? undefined,
    refetchInterval: live ? 2 * POLL_MS : false,
  })
}

export function usePayment(id: string) {
  const { api } = useSession()
  return useQuery({
    queryKey: ['payment', id],
    queryFn: () => unwrap(api.GET('/api/v1/payments/{id}', { params: { path: { id } } })),
  })
}

export function useAudit(filter: { migrationId?: string; paymentId?: string }) {
  const { api } = useSession()
  return useInfiniteQuery({
    queryKey: ['audit', filter],
    initialPageParam: undefined as number | undefined,
    queryFn: ({ pageParam }) =>
      unwrap(api.GET('/api/v1/audit', { params: { query: { ...filter, cursor: pageParam, limit: 50 } } })),
    getNextPageParam: (page) => page.nextCursor ?? undefined,
  })
}

/** Every write can change counts, rows and the audit log, so all of it is read again afterwards. */
export function useWrite<Input, Output>(write: (input: Input) => Promise<Output>) {
  const client = useQueryClient()
  // Also after a failure: a 409 means the screen was out of date.
  return useMutation({ mutationFn: write, onSettled: () => client.invalidateQueries() })
}
