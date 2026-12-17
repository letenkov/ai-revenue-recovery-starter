// Run only against the fresh synthetic Compose project created by scripts/verify_ui.sh.
import Ajv2020 from 'ajv/dist/2020.js'
import addFormats from 'ajv-formats'
import { chromium } from 'playwright-core'
import { execFileSync } from 'node:child_process'
import { readFileSync } from 'node:fs'
import assert from 'node:assert/strict'

assert.match(process.env.RR_UI_PROJECT ?? '', /^rr-ui-test-[a-f0-9]+$/)
const url = 'https://127.0.0.1:' + process.env.RR_UI_PORT + '/index.html'
const schema = JSON.parse(readFileSync('../contracts/contract-term.schema.json', 'utf8'))
const validator = addFormats(new Ajv2020({ strict: true })).compile(schema)
const browser = await chromium.launch({ channel: 'chrome', headless: true })
try {
  const context = await browser.newContext({
    ignoreHTTPSErrors: true,
    viewport: { width: 1366, height: 850 },
  })
  const page = await context.newPage()
  const errors = []
  page.on('pageerror', (e) => errors.push(e.message))
  page.setDefaultTimeout(12000)
  const click = (name) => page.getByRole('button', { name, exact: true }).click()
  const fill = (label, text) => page.getByLabel(label, { exact: true }).fill(text)
  const seen = (text) => page.getByText(text, { exact: true }).first().waitFor()
  const fit = async () =>
    assert.ok(await page.evaluate(() => document.documentElement.scrollWidth <= innerWidth))
  const screenshot = async (name) => {
    await fit()
    if (process.env.RR_UI_SHOTS)
      await page.screenshot({ path: '../.rr-local/' + name + '.png', fullPage: true })
  }
  async function login(role) {
    await page.goto(url)
    await fill('Токен доступа', readFileSync('../.rr-local/' + role, 'utf8').trim())
    await click('Войти')
    await page.getByLabel('Выйти').waitFor()
  }
  async function upload(name) {
    await login('ADMIN')
    await page.locator('input[type=file]').setInputFiles('../.rr-local/' + name + '.zip')
    await click('Загрузить ZIP')
    await seen('SUCCEEDED')
    await click('Выйти')
  }
  // Inspect the outgoing JSON without creating extra jobs or allocations in the UAT ledger.
  async function checkIds(path, button, fields) {
    const requests = []
    const intercept = async route => {
      requests.push(route.request().postDataJSON())
      await route.fulfill({ status: 422, json: { message: 'ID_CHECK_' + requests.length } })
    }
    await page.route(path, intercept)
    for (const [index, value] of ['extra-1', ' extra-1 '].entries()) {
      for (const label of Object.keys(fields)) await fill(label, value)
      await click(button)
      await page.getByRole('alert').filter({ hasText: 'ID_CHECK_' + (index + 1) }).waitFor()
      for (const key of Object.values(fields)) assert.equal(requests[index][key], value)
    }
    for (const label of Object.keys(fields)) {
      for (const [value, message] of [
        ['   ', 'Заполните все обязательные поля.'],
        ['extra\n-1', 'Введите ID без переносов строк и нулевых символов.'],
      ]) {
        await fill(label, value)
        await click(button)
        await seen(message)
      }
      await fill(label, 'extra-1')
    }
    assert.equal(requests.length, 2)
    await page.unroute(path, intercept)
  }
  const card = () => page.getByRole('button', { name: /C-A/ }).click()
  const metric = async (n, expected) =>
    assert.equal((await page.locator('.metric strong').nth(n).innerText()).replace(/\s/g, ''), expected)

  await page.goto(url)
  await screenshot('login')
  await upload('demo')
  console.log('PASS admin import')
  const cli = (...args) => execFileSync('../scripts/ui.sh', args, { encoding: 'utf8' })
  const ids = ['DEMO-2026-11', 'C-A', 'C-A-V1']
  const quote =
    'Ежемесячная стоимость 150000.00 RUB включает 100 принятых заявок. Каждая принятая заявка сверх лимита оплачивается по 2500.00 RUB.'
  assert.ok(JSON.parse(cli('inspect', ...ids)).text.includes(quote))
  const blocked = JSON.parse(cli('extract', ids[0], 'C-H', 'C-H-V1'))
  assert.ok(validator(blocked.proposal), JSON.stringify(validator.errors))
  assert.equal(blocked.draft, null)
  const result = JSON.parse(cli('extract', ...ids))
  assert.ok(validator(result.proposal), JSON.stringify(validator.errors))
  assert.equal(result.proposal.needs_review, false)
  assert.equal(result.proposal.evidence.length, 6)
  const draft = result.draft
  await login('CONTROLLER')
  await click('Тарифы')
  await fill('Черновик JSON', JSON.stringify(blocked))
  await page.getByText(/Черновик не создан/).waitFor()
  assert.equal(await page.getByRole('button', { name: 'Утвердить тариф' }).count(), 0)
  await fill('Черновик JSON', JSON.stringify(result))
  await page.getByText(/Предложение mock/).waitFor()
  await page.getByText(/за 100 заявок/).waitFor()
  console.log('PASS mock proposal schema, coverage abstention and controller preview')
  await seen(quote)
  const otherTab = await context.newPage()
  await otherTab.goto(url)
  await otherTab.getByLabel('Токен доступа').fill(readFileSync('../.rr-local/CONTROLLER', 'utf8').trim())
  await otherTab.getByRole('button', { name: 'Войти' }).click()
  await otherTab.getByRole('button', { name: 'Тарифы' }).click()
  await otherTab.getByLabel('Черновик JSON').fill(JSON.stringify(result))
  await otherTab.getByLabel('Основание').fill('Вторая вкладка')

  await fill('Основание', 'Сверены даты и п. 4.3')
  await click('Утвердить тариф')
  await seen('Тариф утверждён · ' + draft.termId)
  await page.getByText(/попросите аналитика.*2026-11.*DEMO-2026-11/).waitFor()
  const approve = { name: 'Утвердить тариф' }
  assert.equal(await page.getByRole('button', approve).count(), 0)
  await otherTab.getByRole('button', approve).click()
  await otherTab.getByText(/Тариф уже утверждён/).waitFor()
  assert.equal(await otherTab.getByRole('button', approve).count(), 0)
  assert.equal(await otherTab.getByRole('alert').count(), 0)
  await otherTab.close()

  const repeated = JSON.parse(cli('extract', ...ids))
  assert.notEqual(repeated.draft.termId, draft.termId)
  await fill('Черновик JSON', JSON.stringify(repeated))
  await seen('Тариф уже утверждён · ' + repeated.draft.termId)
  assert.equal(await page.getByRole('button', approve).count(), 0)
  console.log('PASS controller tariff, concurrent approval and new draft of approved version')
  await login('ANALYST')
  await click('Сверка')
  await checkIds('**/api/v1/runs', 'Запустить сверку', { 'ID снимка': 'snapshotId' })
  await fill('ID снимка', ids[0])
  await click('Запустить сверку')
  await seen('SUCCEEDED')
  await click('Сводка')
  await seen('C-A')
  await metric(0, '117500,00₽')
  await metric(3, '7')
  await screenshot('dashboard')
  const download = page.waitForEvent('download')
  await page.getByText('Скачать JSON').click()
  const report = JSON.parse(readFileSync(await (await download).path(), 'utf8'))
  assert.equal(report.potential, '117500.00')
  await fill('Поиск договора', 'C-X')
  await seen('Совпадений нет')
  await fill('Поиск договора', '')
  const opened = page.waitForResponse(response => /\/api\/v1\/findings\/[0-9a-f-]+$/.test(response.url()))
  await card()
  const finding = await (await opened).json()
  const tools = JSON.parse(cli('tools', finding.id, finding.revisionId))
  assert.equal(Object.keys(tools).length, 8)
  for (const result of Object.values(tools)) assert.equal(result.error, null)
  assert.equal(tools.getFinding.data.revisionId, finding.revisionId)
  assert.equal(tools.getCalculation.data.potential, '117500.00')
  assert.equal(tools.getContractTerms.data.span.excerpt, quote)
  assert.equal(tools.getCoverage.data.contract_id, 'C-A')
  assert.equal(tools.listServiceEvents.data.acceptedQuantity, 147)
  assert.equal(tools.listInvoices.data.invoiced, '150000.00')
  assert.deepEqual(tools.listPayments.data.items.map(row => row.payment_id), ['P-A'])
  assert.ok(finding.evidenceIds.includes(tools.getEvidence.data.evidenceId))
  console.log('PASS eight scoped investigation tools on the open revision')
  const investigation = page.waitForResponse(r => r.url().endsWith('/investigation'))
  await click('Запустить расследование')
  const draftReport = await (await investigation).json()
  const validateReport = new Ajv2020().compile(JSON.parse(readFileSync('../contracts/investigation.schema.json', 'utf8')))
  assert.ok(validateReport(draftReport.conclusion), JSON.stringify(validateReport.errors))
  assert.equal(draftReport.revisionId, finding.revisionId)
  assert.equal(draftReport.stale, false)
  assert.equal(draftReport.conclusion.status, 'SUPPORTED')
  assert.ok(draftReport.conclusion.evidence_ids.includes(tools.getEvidence.data.evidenceId))
  assert.ok(draftReport.conclusion.evidence_ids.every(id => finding.evidenceIds.includes(id)))
  await seen('Расхождение обосновано')
  await seen(draftReport.conclusion.summary)
  console.log('PASS investigation schema, evidence and analyst draft')
  await page.locator('summary').last().click()
  await seen(quote)
  assert.equal(await page.locator('form').count(), 0)
  console.log('PASS analyst calculation, search and evidence')
  await page.setViewportSize({ width: 390, height: 844 })
  await login('CONTROLLER')
  await seen('C-A')
  await screenshot('mobile')
  await page.locator('.blocks summary').press('Enter')
  await page.getByText(/Тариф не утверждён/).waitFor()
  await screenshot('mobile-blocks')
  await page.locator('.blocks summary').press('Enter')
  await page.getByLabel('Статус', { exact: true }).selectOption('REJECTED')
  await seen('Совпадений нет')
  await page.getByLabel('Статус', { exact: true }).selectOption('')
  await card()
  const calculation = (await page.locator('.calculation').innerText()).replace(/\s/g, '')
  assert.match(calculation, /267500,00₽.*150000,00₽.*117500,00₽/)
  await page.locator('summary').filter({ hasText: 'Цитата договора' }).press('Enter')
  await seen(quote)
  assert.ok(await page.locator('.sources').evaluate(el => el.scrollHeight <= el.clientHeight))
  await screenshot('mobile-evidence')
  const stale = await context.newPage()
  await stale.goto(url)
  await stale.getByLabel('Токен доступа').fill(readFileSync('../.rr-local/CONTROLLER', 'utf8').trim())
  await stale.getByRole('button', { name: 'Войти' }).click()
  await stale.getByRole('button', { name: /C-A/ }).click()
  await stale.getByLabel('Сумма, ₽').fill('117500,00')
  await stale.getByLabel('Основание').fill('Устаревшая карточка')
  await fill('Сумма, ₽', '100000,01')
  await fill('Основание', 'Проверены счёт и договор')
  await fit()
  await click('Сохранить решение')
  await seen('Изменения сохранены')
  assert.match((await page.locator('.success').innerText()).replace(/\s/g, ''), /C-A·Подтверждено·Суммарешения100000,01₽/)
  await seen('C-A')
  await metric(0, '0,00₽')
  await metric(1, '100000,01₽')
  await stale.getByRole('button', { name: 'Сохранить решение' }).click()
  assert.match(
    await stale.getByRole('alert').innerText(),
    /Конфликт данных.*(STALE_VERSION|ALREADY_REVIEWED)/,
  )
  await stale.close()
  console.log('PASS mobile partial confirmation and stale review conflict')
  await upload('receipts')
  await login('CONTROLLER')
  await card()
  await fill('Сумма, ₽', '60000.00')
  await fill('Основание', 'Оплата I-extra')
  await checkIds('**/api/v1/findings/*/recoveries', 'Учесть поступление', {
    'ID платежа': 'paymentId',
    'ID распределения': 'allocationId',
  })
  await fill('ID платежа', 'extra-1')
  await fill('ID распределения', 'part-1')
  await click('Учесть поступление')
  await page.locator('button.row .badge.PARTIALLY_RECOVERED').waitFor()
  assert.equal(await page.locator('button.row .badge').innerText(), 'Частично возвращено')
  await login('AUDITOR')
  await seen('C-A')
  await metric(2, '60000,00₽')
  await card()
  await seen('Договор C-A')
  assert.equal(await page.locator('form').count(), 0)
  console.log('PASS recovery and read-only audit')

  await login('CONTROLLER')
  await card()
  await fill('ID платежа', 'extra-2')
  await fill('ID распределения', 'part-2')
  await fill('Сумма, ₽', '40000.01')
  await fill('Основание', 'Остаток по I-extra')
  await click('Учесть поступление')
  await page.locator('button.row .badge.RECOVERED').waitFor()
  await metric(1, '100000,01₽')
  await metric(2, '100000,01₽')
  console.log('PASS full recovery in two payments')

  // Complete the original snapshot, keeping C-A and its reviewed revision unchanged.
  await click('Тарифы')
  for (const suffix of 'BCDEFGH') {
    const contract = 'C-' + suffix
    const term = JSON.parse(cli('draft', ids[0], contract, contract + '-V1', quote))
    assert.equal(term.source.file, 'contracts/' + contract + '.md')
    assert.equal(term.source.quote, quote)
    await fill('Черновик JSON', JSON.stringify(term))
    await seen(quote)
    await fill('Основание', 'Синтетическая проверка тарифа ' + contract)
    await click('Утвердить тариф')
    await seen('Тариф утверждён · ' + term.termId)
  }
  await login('ANALYST')
  await click('Сверка')
  await click('Запустить сверку')
  await seen('SUCCEEDED')
  await click('Сводка')
  await seen('C-E')
  await metric(0, '150000,00₽')
  await metric(3, '2')
  await page.locator('.blocks summary').press('Enter')
  await page.getByText(/Неполная выгрузка/).waitFor()
  await page.getByText(/Тариф действует не весь месяц/).waitFor()

  await login('CONTROLLER')
  const row = page.getByRole('button', { name: /C-E/ })
  await row.focus()
  await page.keyboard.press('Enter')
  await seen('Договор C-E')
  await page.locator('summary').last().press('Enter')
  await seen(quote)
  await page.getByRole('combobox', { name: /Решение/ }).selectOption('REJECT')
  assert.equal(await page.getByLabel('Сумма, ₽').inputValue(), '0.00')
  await fill('Основание', 'Синтетический сценарий отклонения C-E')
  await page.getByRole('button', { name: 'Сохранить решение' }).press('Enter')
  await row.locator('.REJECTED').waitFor()
  assert.match(await page.locator('.success').innerText(), /C-E · Отклонено/)
  await page.locator('button.row .badge.RECOVERED').waitFor()
  const finalDownload = page.waitForEvent('download')
  await page.getByText('Скачать JSON').click()
  assert.deepEqual(JSON.parse(readFileSync(await (await finalDownload).path(), 'utf8')), {
    period: '2026-11',
    potential: '0.00',
    confirmed: '100000.01',
    recovered: '100000.01',
    blockedCount: 2,
  })
  assert.deepEqual(errors, [])
  console.log('PASS rejection, keyboard navigation and final dashboard export')
} finally {
  await browser.close()
}
