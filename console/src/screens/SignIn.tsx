import { useState, type FormEvent } from 'react'
import { createApi, unwrap } from '../api/client'
import { readToken, type Role } from '../api/session'
import { PageHeading } from '../ui/common'

export function SignIn({ notice, onToken }: { notice: string; onToken: (token: string) => void }) {
  const [error, setError] = useState(notice)
  const [busy, setBusy] = useState(false)

  const accept = (token: string) => {
    if (readToken(token)) onToken(token)
    else setError('That is not a token with the operator or auditor role.')
  }

  const paste = (e: FormEvent<HTMLFormElement>) => {
    e.preventDefault()
    accept(String(new FormData(e.currentTarget).get('token')).trim())
  }

  const local = async (e: FormEvent<HTMLFormElement>) => {
    e.preventDefault()
    const form = new FormData(e.currentTarget)
    const subject = String(form.get('subject')).trim()
    if (!subject) return setError('Give a name for the audit log.')
    setBusy(true)
    try {
      const api = createApi({ fetch: (r) => fetch(r) })
      const answer = await unwrap(api.POST('/api/v1/dev/token', { body: { subject, role: form.get('role') as Role } }))
      accept(answer.accessToken)
    } catch (cause) {
      const problem = cause as Error & { status?: number }
      setError(problem.status === 404 ? 'This server does not hand out tokens. Paste one instead.' : problem.message)
    } finally {
      setBusy(false)
    }
  }

  return (
    <main id="main" className="sign-in">
      <PageHeading>Sign in</PageHeading>
      <p role="alert" className="error">
        {error}
      </p>
      <form onSubmit={paste} noValidate>
        <label className="field">
          Access token
          <textarea name="token" rows={3} className="mono" spellCheck={false} autoComplete="off" />
        </label>
        <button className="primary">Sign in</button>
      </form>
      <form onSubmit={local} noValidate>
        <h2>On a development server</h2>
        <div className="fields">
          <label className="field">
            Name
            <input name="subject" autoComplete="off" />
          </label>
          <label className="field">
            Role
            <select name="role">
              <option value="operator">Operator</option>
              <option value="auditor">Auditor</option>
            </select>
          </label>
          <button disabled={busy}>Get a token</button>
        </div>
      </form>
    </main>
  )
}
