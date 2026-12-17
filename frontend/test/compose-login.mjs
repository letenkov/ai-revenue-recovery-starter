// Read-only login smoke test for the local Compose demo seeded with C-A.
import { execFileSync } from 'node:child_process'
import { chromium } from 'playwright-core'
import assert from 'node:assert/strict'
import { roles } from '../src/api.ts'

const address = execFileSync('docker', ['compose', '-f', 'compose.demo.yaml', 'port', 'web', '8080'],
  { encoding: 'utf8' }).trim()
assert.match(address, /^127\.0\.0\.1:\d+$/)
const browser = await chromium.launch({ channel: 'chrome', headless: true })
try {
  const page = await browser.newPage({ ignoreHTTPSErrors: true })
  page.setDefaultTimeout(12000)
  await page.goto('https://' + address + '/index.html')
  for (const [role, label] of Object.entries(roles)) {
    const token = execFileSync('./scripts/ui.sh', ['compose-token', role], { encoding: 'utf8' }).trim()
    if (!token.startsWith(role + '-')) throw Error('Missing role prefix for ' + role)
    await page.getByLabel('Токен доступа').fill(token)
    await page.getByRole('button', { name: 'Войти' }).click()
    await page.locator('.account').filter({ hasText: label }).waitFor()
    if (role === 'ANALYST') await page.getByText('C-A', { exact: true }).waitFor()
    await page.getByLabel('Выйти').click()
    console.log('PASS Compose login', role)
  }
} finally {
  await browser.close()
}
