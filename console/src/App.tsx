import { QueryClient, QueryClientProvider } from '@tanstack/react-query'
import { useMemo, useState, type ComponentType, type ReactNode } from 'react'
import { ApiError, createApi, type Fetch } from './api/client'
import { isActive, useMigrations } from './api/queries'
import { readToken, SessionContext, useSession, type Role, type Session } from './api/session'
import { href, useRoute } from './route'
import { AuditPage } from './screens/AuditPage'
import { MigrationPage } from './screens/MigrationPage'
import { MigrationsPage } from './screens/MigrationsPage'
import { ReviewPage } from './screens/ReviewPage'
import { SignIn } from './screens/SignIn'
import { SystemProofPage } from './screens/SystemProofPage'
import { BrandMark } from './ui/common'
import { states } from './words'

function Page() {
  const { parts, query } = useRoute()
  const [root, id] = parts
  if (root === 'review') return <ReviewPage query={query} />
  if (root === 'audit') return <AuditPage query={query} />
  if (root === 'proof') return <SystemProofPage />
  if (root === 'migrations' && id) return <MigrationPage key={id} id={id} query={query} />
  return <MigrationsPage />
}

function Nav() {
  const { parts } = useRoute()
  const { data } = useMigrations()
  const active = data?.find(isActive)
  const waiting = active ? states(active, 'NEEDS_REVIEW') : 0
  const at = parts[0] ?? 'migrations'
  const link = (key: string, label: string, n = 0) => (
    <a href={href(`/${key}`)} aria-current={at === key ? 'page' : undefined}>
      {label}
      {n > 0 && (
        <b className="nav-count">
          {n}
          <span className="sr"> waiting</span>
        </b>
      )}
    </a>
  )
  return (
    <nav aria-label="Main">
      {link('migrations', 'Migrations')}
      {link('review', 'Review', waiting)}
      {link('audit', 'Audit')}
      {link('proof', 'System proof')}
    </nav>
  )
}

const THEME_KEY = 'rebase.theme'

function ThemePicker() {
  const [theme, setTheme] = useState(() => localStorage.getItem(THEME_KEY) ?? '')
  return (
    <label>
      <span>Theme</span>
      <select
        value={theme}
        onChange={(e) => {
          setTheme(e.target.value)
          localStorage.setItem(THEME_KEY, e.target.value)
          document.documentElement.dataset.theme = e.target.value
        }}
      >
        <option value="">System</option>
        <option value="light">Light</option>
        <option value="dark">Dark</option>
      </select>
    </label>
  )
}

function Shell({
  demo,
  hasFront,
  onRole,
  onSignOut,
}: {
  demo: boolean
  hasFront: boolean
  onRole: (role: Role) => void
  onSignOut: () => void
}) {
  const { subject, role } = useSession()
  return (
    <>
      <button className="skip" onClick={() => document.getElementById('main')?.focus()}>
        Skip to content
      </button>
      <header className="chrome">
        <div className="top">
          <a href={href(hasFront ? '/' : '/migrations')} className="brand" translate="no">
            <BrandMark />
            Rebase
          </a>
          <Nav />
          <div className="who">
            <ThemePicker />
            {demo ? (
              <label>
                <span>Role</span>
                <select value={role} onChange={(e) => onRole(e.target.value as Role)}>
                  <option value="operator">Operator</option>
                  <option value="auditor">Auditor</option>
                </select>
              </label>
            ) : (
              <>
                <span className="subject-tag">
                  {subject}, {role}
                </span>
                <button onClick={onSignOut}>Sign out</button>
              </>
            )}
          </div>
        </div>
        {demo && (
          <div className="demo-bar">
            <div className="demo-bar-inner">
              <p className="demo">
                <span className="demo-pill">
                  <i className="demo-dot" aria-hidden="true" />
                  <b>Demo data.</b>
                </span>
                <span>Every payment and person is made up, and no server is connected.</span>
              </p>
              <span className="demo-meta mono" aria-hidden="true">
                <span>tzdata 2025c → 2026f</span>
                <span className="demo-meta-sep">/</span>
                <span>in-browser mock API</span>
              </span>
            </div>
          </div>
        )}
      </header>
      <main id="main" tabIndex={-1}>
        <Page />
      </main>
    </>
  )
}

export interface Demo {
  fetch: Fetch
  token: (role: Role) => string
  subject: (role: Role) => string
  front?: ComponentType<{ themePicker: ReactNode }>
}

const TOKEN_KEY = 'rebase.token'

export function App({ demo }: { demo?: Demo }) {
  const { parts } = useRoute()
  const [token, setToken] = useState(() => (demo ? null : sessionStorage.getItem(TOKEN_KEY)))
  const [demoRole, setDemoRole] = useState<Role>('operator')
  const [notice, setNotice] = useState('')

  const signOut = (why = '') => {
    sessionStorage.removeItem(TOKEN_KEY)
    setToken(null)
    setNotice(why)
  }

  const session = useMemo((): Session | null => {
    const who = demo ? { subject: demo.subject(demoRole), role: demoRole } : token ? readToken(token) : null
    if (!who) return null
    const api = createApi({
      fetch: demo?.fetch ?? ((r) => fetch(r)),
      token: demo ? demo.token(demoRole) : token!,
      onUnauthorized: () => signOut('Your session has ended. Sign in again.'),
    })
    return { ...who, api }
  }, [demo, demoRole, token])

  // A new cache for every session, so one person's data never shows up under another's role.
  const client = useMemo(
    () =>
      new QueryClient({
        defaultOptions: { queries: { retry: (n, e) => n < 2 && e instanceof ApiError && (e.status === 0 || e.status >= 500), staleTime: 2_000 } },
      }),
    [session],
  )

  if (demo?.front && parts.length === 0) {
    const Front = demo.front
    return <Front themePicker={<ThemePicker />} />
  }

  if (!session) {
    return (
      <SignIn
        key={notice}
        notice={notice}
        onToken={(t) => {
          sessionStorage.setItem(TOKEN_KEY, t)
          setToken(t)
        }}
      />
    )
  }
  return (
    <SessionContext value={session}>
      <QueryClientProvider client={client}>
        <Shell demo={!!demo} hasFront={!!demo?.front} onRole={setDemoRole} onSignOut={() => signOut()} />
      </QueryClientProvider>
    </SessionContext>
  )
}
