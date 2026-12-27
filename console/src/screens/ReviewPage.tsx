import { isActive, useMigrations } from '../api/queries'
import { go, href } from '../route'
import { Loading, PageHeading, Problem } from '../ui/common'
import { count, states } from '../words'
import { RowBrowser } from './RowBrowser'

/** Rows the rules would not guess about, from the active migration (only one can be active). */
export function ReviewPage({ query }: { query: URLSearchParams }) {
  const { data, error, refetch } = useMigrations()
  if (error && !data) return <Problem error={error} retry={() => void refetch()} />
  if (!data) return <Loading />
  const m = data.find(isActive)
  const left = m ? states(m, 'NEEDS_REVIEW') : 0
  return (
    <>
      <div className="page-head">
        <div>
          <PageHeading>Review</PageHeading>
          {m && (
            <p>
              {left ? `${count(left, 'payment')} in ` : 'Nothing left in '}
              <a href={href(`/migrations/${m.id}`)}>{m.name}</a>
              {left ? ' could mean more than one time. Until someone decides, each runs at its stored time.' : '.'}
            </p>
          )}
        </div>
      </div>
      {m && m.status !== 'SCANNING' ? (
        <RowBrowser
          migration={m}
          filter={{ state: 'NEEDS_REVIEW' }}
          selected={query.get('row')}
          onSelect={(row) => go('/review', { row: row ?? undefined }, { replace: true })}
          empty="No payments are waiting for a decision."
        />
      ) : (
        <p className="empty">{m ? 'The scan is still running. Payments that need a person show up here when it ends.' : 'No migration is active, so there is nothing to decide.'}</p>
      )}
    </>
  )
}
