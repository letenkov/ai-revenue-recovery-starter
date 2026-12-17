// Additional UI burst on the disposable benchmark database, after the HTTPS measurements.
import assert from 'node:assert/strict'
import { randomUUID } from 'node:crypto'
import { readFileSync } from 'node:fs'
import { setTimeout as delay } from 'node:timers/promises'
import { chromium } from 'playwright-core'

assert.match(process.env.RR_UI_PROJECT ?? '', /^rr-load-[a-f0-9]{12}$/)
const url = 'https://127.0.0.1:' + process.env.RR_UI_PORT
const token = name => readFileSync('../.rr-local/' + name, 'utf8').trim()
const browser = await chromium.launch({ channel: 'chrome', headless: true })
try {
  const pages = await Promise.all(Array.from({ length: Number(process.argv[2]) }, async (_, i) => {
    const page = await browser.newPage({ ignoreHTTPSErrors: true })
    await page.goto(url + '/index.html')
    await page.getByLabel('Токен доступа').fill(token('reader' + i))
    await page.getByRole('button', { name: 'Войти' }).click()
    await page.locator('button.row').nth(99).waitFor()
    return page
  }))
  const api = pages[0].request
  const headers = { Authorization: 'Bearer ' + token('ANALYST') }
  const jobs = await Promise.all(['2026-10', '2026-11'].map(async (period, i) => {
    const response = await api.post(url + '/api/v1/runs', {
      headers: { ...headers, 'Idempotency-Key': randomUUID() },
      data: { period, snapshotId: process.argv[3 + i] },
    })
    assert.equal(response.status(), 202)
    return (await response.json()).id
  }))
  const report = {}
  const statuses = () => Promise.all(jobs.map(async id => {
    const response = await api.get(url + '/api/v1/jobs/' + id, { headers })
    assert.equal(response.status(), 200)
    const { status } = await response.json()
    assert.ok(['PENDING', 'RUNNING', 'SUCCEEDED'].includes(status))
    return status
  }))
  const deadline = Date.now() + 660000
  while (!(await statuses()).every(s => s === 'RUNNING')) {
    assert.ok(Date.now() < deadline && !(await statuses()).includes('SUCCEEDED'), 'Missed concurrent jobs')
    await delay(30)
  }
  report.refreshMs = await Promise.all(pages.map(async page => {
    const response = page.waitForResponse(r => r.url().endsWith('/overview?period=2026-11'))
    const start = performance.now()
    await page.getByLabel('Обновить', { exact: true }).click()
    assert.equal((await response).status(), 200)
    await page.locator('button.row').nth(99).waitFor()
    return Math.round((performance.now() - start) * 1000) / 1000
  }))
  while (!(await statuses()).every(s => s === 'SUCCEEDED')) {
    assert.ok(Date.now() < deadline, 'Reconciliation timed out')
    await delay(100)
  }
  // Check a real contract beyond the first page after the timed burst.
  const page = pages[0]
  const ids = () => page.locator('button.row strong:first-child').allTextContents()
  async function turn(name, suffix) {
    const response = page.waitForResponse(r => r.url().endsWith('/overview?period=2026-11' + suffix))
    await page.getByRole('button', { name, exact: true }).click()
    const result = await response
    assert.equal(result.status(), 200)
    const expected = (await result.json()).findings.items.map(item => item.contractId)
    assert.equal(expected.length, 100)
    await page.getByText(expected[0], { exact: true }).waitFor()
    assert.deepEqual(await ids(), expected)
    return expected
  }
  // Take both pages after concurrent publications have finished.
  const first = await turn('Обновить', '')
  const second = await turn('Далее', '&offset=100')
  assert.equal(new Set([...first, ...second]).size, 200)
  const target = second[0]
  assert.deepEqual(await turn('Назад', ''), first)
  const match = page.waitForResponse(r => r.url().endsWith('/overview?period=2026-11&q=' + target))
  await page.getByLabel('Поиск договора').fill(target)
  assert.equal((await match).status(), 200)
  await page.getByText(target, { exact: true }).waitFor()
  assert.deepEqual(await ids(), [target])
  console.log(JSON.stringify(report))
} finally {
  await browser.close()
}
