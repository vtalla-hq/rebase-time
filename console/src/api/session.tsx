import { createContext, use } from 'react'
import type { Api } from './client'

export type Role = 'operator' | 'auditor'

export interface Session {
  api: Api
  subject: string
  role: Role
}

export const SessionContext = createContext<Session | null>(null)

export function useSession(): Session {
  const session = use(SessionContext)
  if (!session) throw new Error('No session')
  return session
}

/** Hides controls. The server is what actually refuses an auditor's writes. */
export const useCanWrite = () => useSession().role === 'operator'

/** Reads who the token is for. The signature is the server's business. Null if it is no use here. */
export function readToken(token: string): { subject: string; role: Role } | null {
  try {
    const part = (token.split('.')[1] ?? '').replace(/-/g, '+').replace(/_/g, '/')
    const bytes = Uint8Array.from(atob(part), (c) => c.charCodeAt(0))
    const claims = JSON.parse(new TextDecoder().decode(bytes)) as { sub?: string; roles?: string[] }
    const role = (['operator', 'auditor'] as const).find((r) => claims.roles?.includes(r))
    return claims.sub && role ? { subject: claims.sub, role } : null
  } catch {
    return null
  }
}
