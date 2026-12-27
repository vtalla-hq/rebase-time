import AxeBuilder from '@axe-core/playwright'
import { expect, test, type Page } from '@playwright/test'

const payments = (page: Page) => page.getByRole('table', { name: 'Payments' })

test.beforeEach(async ({ page, baseURL }) => {
  // Fonts, scripts and data all come from this origin.
  await page.route('**/*', (route) => (route.request().url().startsWith(baseURL!) ? route.continue() : Promise.reject(new Error(route.request().url()))))
  await page.goto('/')
})

test('dry run, trial, pause, finish, undo', async ({ page }) => {
  test.setTimeout(90_000)
  await page.getByRole('link', { name: /Prairies/ }).click()
  await expect(page.getByText('Nothing has been changed yet.')).toBeVisible()

  await page.getByRole('button', { name: 'Run 1% trial' }).click()
  await page.getByRole('dialog').getByRole('button', { name: 'Run 1% trial' }).click()
  await expect(page.getByText(/^Stopped at 1%\. \d+ payments? moved/)).toBeVisible({ timeout: 10_000 })

  await page.getByRole('button', { name: 'Resume' }).click()
  await page.getByRole('dialog').getByRole('button', { name: 'Resume' }).click()
  await page.getByRole('button', { name: 'Pause' }).click()
  await page.getByRole('dialog').getByRole('textbox').fill('Checking with support')
  await page.getByRole('dialog').getByRole('button', { name: 'Pause' }).click()
  await expect(page.getByText('Stopped because: Checking with support')).toBeVisible()

  await page.getByRole('button', { name: 'Undo everything' }).click()
  await page.getByRole('dialog').getByRole('textbox').fill('Only a rehearsal')
  await page.getByRole('dialog').getByRole('button', { name: 'Undo everything' }).click()
  await expect(page.getByText(/payments put back to the old time/)).toBeVisible({ timeout: 20_000 })

  await page.getByRole('navigation', { name: 'Main' }).getByRole('link', { name: 'Audit' }).click()
  await expect(page.getByRole('row', { name: /Undid the migration.*Only a rehearsal/s })).toBeVisible()
})

test('a failed check stops the move, and accepting it lets the rest wait for reviews', async ({ page }) => {
  test.setTimeout(90_000)
  const resume = async (percent: string) => {
    await page.getByRole('button', { name: 'Resume' }).click()
    await page.getByRole('dialog').getByRole('spinbutton').fill(percent)
    await page.getByRole('dialog').getByRole('button', { name: 'Resume' }).click()
  }
  await page.getByRole('link', { name: /Prairies/ }).click()
  await page.getByRole('button', { name: 'Run 1% trial' }).click()
  await page.getByRole('dialog').getByRole('button', { name: 'Run 1% trial' }).click()
  await resume('100')
  await expect(page.getByText(/did not pass verification/)).toBeVisible({ timeout: 60_000 })

  await page.getByRole('link', { name: /Moved, not confirmed/ }).click()
  await expect(payments(page).getByRole('button')).toHaveCount(1) // the full list stays up for a moment
  await payments(page).getByRole('button').click()
  await expect(page.getByText(/What the check found/)).toBeVisible()
  expect((await new AxeBuilder({ page }).analyze()).violations).toEqual([])
  await page.getByRole('button', { name: 'Accept as it is' }).click()
  await page.getByRole('dialog').getByRole('textbox').fill('Customer asked for this time')
  await page.getByRole('dialog').getByRole('button', { name: 'Accept as it is' }).click()
  await expect(page.getByText('Accepted by demo.operator, not confirmed.')).toBeVisible()
  await expect(page.getByRole('heading', { name: /^Payment/ })).toBeFocused()
  expect((await new AxeBuilder({ page }).analyze()).violations).toEqual([])

  await resume('100')
  await expect(page.getByText(/It stays open until \d+ decisions are made in Review/)).toBeVisible({ timeout: 10_000 })
})

test('a new dry run scans and becomes ready', async ({ page }) => {
  await page.getByRole('link', { name: /Prairies/ }).click()
  await page.getByRole('button', { name: 'Drop' }).click()
  await page.getByRole('dialog').getByRole('textbox').fill('Start over')
  await page.getByRole('dialog').getByRole('button', { name: 'Drop it' }).click()
  await expect(page.getByText('Dropped before anything was moved.')).toBeVisible()
  await page.getByRole('navigation', { name: 'Main' }).getByRole('link', { name: 'Migrations' }).click()
  await page.getByRole('button', { name: 'New dry run' }).click()
  await page.getByLabel('Name').fill('Second try')
  await page.getByLabel('Oldest rules in use').fill('2025c')
  await page.getByLabel('New rules').fill('2026f')
  await page.getByRole('button', { name: 'Start dry run' }).click()
  await expect(page.getByRole('heading', { name: 'Second try' })).toBeVisible()
  await expect(page.getByText('Nothing has been changed yet.')).toBeVisible({ timeout: 10_000 })
})

test('review with the keyboard only', async ({ page }) => {
  await page.goto('/#/review')
  const first = payments(page).getByRole('button').first()
  await first.focus()
  await page.keyboard.press('Enter')
  const heading = page.getByRole('heading', { name: /^Payment/ })
  await expect(heading).toBeFocused()
  await page.keyboard.press('Escape')
  await expect(first).toBeFocused()

  await page.keyboard.press('Enter')
  const before = await heading.textContent()
  await page.keyboard.press('Tab') // Close
  await page.keyboard.press('Tab') // first radio
  await expect(page.getByRole('radio').first()).toBeFocused()
  await page.keyboard.press('ArrowDown')
  await expect(page.getByRole('radio').nth(1)).toBeFocused()
  await expect(page.getByRole('radio').nth(1)).toBeChecked()
  await page.keyboard.press('Shift+Tab')
  await page.keyboard.press('Tab') // back to the picked one
  await expect(page.getByRole('radio').nth(1)).toBeFocused()
  await page.keyboard.press('Tab')
  await expect(page.getByLabel(/Reason/)).toBeFocused()
  await page.keyboard.type('Customer did not answer')
  await page.keyboard.press('Tab')
  await page.keyboard.press('Tab')
  await expect(page.getByRole('button', { name: 'Leave it alone' })).toBeFocused()
  await page.keyboard.press('Enter')
  await expect(page.getByText('Left alone. Next payment opened.')).toBeVisible()
  await expect(heading).not.toHaveText(before!)
  await expect(heading).toBeFocused()
})

test('Tab leaves the time options before one is picked', async ({ page }) => {
  await page.goto('/#/review')
  const first = payments(page).getByRole('button').first()
  const heading = page.getByRole('heading', { name: /^Payment/ })
  // Opening it twice is what set the fault off.
  await first.focus()
  await page.keyboard.press('Enter')
  await expect(heading).toBeFocused()
  await page.keyboard.press('Escape')
  await expect(first).toBeFocused()
  await page.keyboard.press('Enter')
  await heading.textContent()
  await page.keyboard.press('Tab')
  await page.keyboard.press('Tab')
  await expect(page.getByRole('radio').first()).toBeFocused()
  await page.keyboard.press('Tab')
  await expect(page.getByLabel(/Reason/)).toBeFocused({ timeout: 1000 })
})

test('dialogs trap focus and give it back', async ({ page }) => {
  await page.getByRole('link', { name: /Prairies/ }).click()
  const drop = page.getByRole('button', { name: 'Drop' })
  await drop.click()
  await expect(page.getByRole('dialog')).toBeVisible()
  await page.keyboard.press('Escape')
  await expect(page.getByRole('dialog')).toBeHidden()
  await expect(drop).toBeFocused()
})

for (const colorScheme of ['light', 'dark'] as const) {
  test(`axe finds nothing, ${colorScheme}, and nothing scrolls sideways`, async ({ page }) => {
    test.setTimeout(60_000)
    await page.emulateMedia({ colorScheme })
    const check = async (screen: string) => {
      const found = await new AxeBuilder({ page }).analyze()
      expect(found.violations.map((v) => `${screen}: ${v.id} ${v.nodes.map((n) => n.target).join(' ')}`)).toEqual([])
      const spare = await page.evaluate(() => document.documentElement.clientWidth - document.documentElement.scrollWidth)
      expect(spare, screen).toBeGreaterThanOrEqual(0)
    }
    await expect(page.getByRole('link', { name: /Prairies/ })).toBeVisible()
    await check('migrations')
    await page.getByRole('link', { name: /Prairies/ }).click()
    await expect(payments(page)).toBeVisible()
    await check('migration')
    await payments(page).getByRole('button').first().click()
    await expect(page.getByText('App version')).toBeVisible()
    await check('payment')
    await page.goto('/#/review')
    await payments(page).getByRole('button').first().click()
    await expect(page.getByText('What time did the customer mean?')).toBeVisible()
    await check('decision')
    await page.goto('/#/audit')
    await expect(page.getByRole('row').nth(3)).toBeVisible()
    await check('audit')
    await page.goto('/#/migrations')
    await page.getByRole('link', { name: /Prairies/ }).click()
    await page.getByRole('button', { name: 'Run 1% trial' }).click()
    await check('dialog')
  })
}
