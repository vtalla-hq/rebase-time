// Saves every main screen at both widths and themes, to look at by eye. Needs a running demo:
//   npm run demo, then: node e2e/shots.mjs http://localhost:5173 screenshots
import { chromium } from '@playwright/test'

const [url, out] = process.argv.slice(2)
const browser = await chromium.launch()
for (const [name, width, height] of [['desktop', 1440, 900], ['phone', 390, 844]]) {
  for (const colorScheme of ['light', 'dark']) {
    const page = await browser.newPage({ viewport: { width, height }, colorScheme })
    page.on('pageerror', (e) => console.log('page error', e.message))
    const shot = async (screen, fullPage = false) => {
      await page.waitForTimeout(300)
      const used = await page.evaluate(() => document.documentElement.scrollWidth)
      if (used > width) console.log('too wide', name, screen, used)
      await page.screenshot({ path: `${out}/${name}-${colorScheme}-${screen}.png`, fullPage })
    }
    const rows = page.getByRole('table', { name: 'Payments' })
    await page.goto(url)
    await page.locator('.front-ruler.is-moved').waitFor()
    await shot('front', true)
    await page.goto(`${url}/#/migrations`)
    await page.locator('.migrations').waitFor()
    await shot('migrations')
    await page.getByRole('link', { name: /Prairies/ }).click()
    await rows.waitFor()
    await shot('migration')
    await page.locator('.rows .open').first().click()
    await shot('payment', true)
    await page.goto(`${url}/#/review`)
    await rows.waitFor()
    await shot('review')
    await page.evaluate(() => [...document.querySelectorAll('.rows tr')].find((r) => r.textContent.includes('several time zones')).querySelector('.open').click())
    await shot('decision', true)
    await page.goto(`${url}/#/audit`)
    await page.locator('.audit').waitFor()
    await shot('audit')
    await page.goto(`${url}/#/proof`)
    await page.locator('.proof-grid').waitFor()
    await shot('proof', true)
    await page.close()
  }
}
await browser.close()
