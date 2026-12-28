import react from '@vitejs/plugin-react'
import { defineConfig } from 'vitest/config'

const SCHEDULER = process.env.REBASE_SCHEDULER_URL ?? 'http://localhost:8080'
const MIGRATOR = process.env.REBASE_MIGRATOR_URL ?? 'http://localhost:8081'

// The services send no CORS headers, so both must appear behind this one origin.
const proxy = {
  '/api/v1/migrations': MIGRATOR,
  '/api/v1/audit': MIGRATOR,
  '/api/v1/late-policies': MIGRATOR,
  '/graphql': MIGRATOR,
  '/api/v1': SCHEDULER,
}

const demoHtml = {
  name: 'demo-html',
  transformIndexHtml(html: string) {
    return html
      .replace('<title>Rebase</title>', '<title>Rebase: repair scheduled payments after clock-rule changes</title>')
      .replace(
        'Operator console for moving payments stored under old clock rules.',
        'Repairs future payments saved under old time zone rules while the system keeps running. Interactive demo and 528,000-payment results.',
      )
  },
}

export default defineConfig(({ mode }) => ({
  plugins: mode === 'demo' ? [react(), demoHtml] : [react()],
  // A constant, so an ordinary build contains no demo code at all.
  define: { __DEMO__: JSON.stringify(mode === 'demo' || mode === 'test') },
  server: { proxy },
  preview: { proxy },
  test: {
    environment: 'jsdom',
    setupFiles: ['src/test-setup.ts'],
    include: ['src/**/*.test.{ts,tsx}'],
    maxWorkers: 2,
  },
}))
