import { useEffect, useId, useRef, useState, type FormEvent, type ReactNode } from 'react'

interface Props {
  title: string
  children: ReactNode
  confirm: string
  danger?: boolean
  askReason?: boolean
  onConfirm: (reason: string, form: FormData) => Promise<unknown>
  onClose: () => void
}

/** Every step that changes payments goes through one of these. Escape and focus come from <dialog>. */
export function ActionDialog({ title, children, confirm, danger, askReason = true, onConfirm, onClose }: Props) {
  const dialog = useRef<HTMLDialogElement>(null)
  const id = useId()
  const [error, setError] = useState('')
  const [busy, setBusy] = useState(false)

  useEffect(() => {
    const opener = document.activeElement
    const home = opener?.closest('.detail') ? 'detail-title' : 'main'
    const el = dialog.current
    if (el && !el.open) el.showModal()
    return () => {
      // The step just taken may have removed the button that opened this.
      const back = opener?.isConnected ? opener : document.getElementById(home)
      if (back instanceof HTMLElement) back.focus()
    }
  }, [])

  const submit = async (e: FormEvent<HTMLFormElement>) => {
    e.preventDefault()
    const form = new FormData(e.currentTarget)
    const reason = String(form.get('reason') ?? '').trim()
    if (askReason && !reason) {
      setError('Write a reason. It goes in the audit log.')
      return
    }
    setBusy(true)
    setError('')
    try {
      await onConfirm(reason, form)
      onClose()
    } catch (cause) {
      setError((cause as Error).message)
      setBusy(false)
    }
  }

  return (
    <dialog ref={dialog} aria-labelledby={`${id}-title`} onClose={onClose}>
      <form onSubmit={submit} noValidate>
        <h2 id={`${id}-title`}>{title}</h2>
        {children}
        {askReason && (
          <label className="field">
            Reason, for the audit log
            <textarea name="reason" rows={2} maxLength={500} aria-invalid={!!error} aria-describedby={`${id}-error`} />
          </label>
        )}
        <p id={`${id}-error`} role="alert" className="error">
          {error}
        </p>
        <div className="buttons">
          <button type="submit" className={danger ? 'danger' : 'primary'} disabled={busy}>
            {busy ? 'Working…' : confirm}
          </button>
          <button type="button" onClick={onClose}>
            Go back
          </button>
        </div>
      </form>
    </dialog>
  )
}
