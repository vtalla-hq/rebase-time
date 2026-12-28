import '@fontsource-variable/atkinson-hyperlegible-mono/wght.css'
import '@fontsource-variable/atkinson-hyperlegible-next/wght.css'
import { StrictMode } from 'react'
import { createRoot } from 'react-dom/client'
import { App, type Demo } from './App'
import './styles.css'

document.documentElement.dataset.theme = localStorage.getItem('rebase.theme') ?? ''

async function loadDemo(): Promise<Demo | undefined> {
  if (!__DEMO__) return undefined
  const [{ createMockServer, demoSubject, demoToken }, { FrontPage }] = await Promise.all([
    import('./mock/server'),
    import('./screens/FrontPage'),
  ])
  return { fetch: createMockServer({ delayMs: 120 }), token: demoToken, subject: demoSubject, front: FrontPage }
}

const demo = await loadDemo()

createRoot(document.getElementById('root')!).render(
  <StrictMode>
    <App demo={demo} />
  </StrictMode>,
)
