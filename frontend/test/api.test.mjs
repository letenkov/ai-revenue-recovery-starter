import test from 'node:test'
import assert from 'node:assert/strict'
import { money, amount, draft, extraction, client } from '../src/api.ts'

test('exact RUB display and input without floating point', () => {
  assert.equal(money('90071992547409999.01'), '90 071 992 547 409 999,01 ₽')
  assert.equal(amount('100000,01'), '100000.01')
  for (const bad of ['0.00', '-1.00', '1e9', '1', '1.2', '1.001', '']) assert.throws(() => amount(bad))
})
test('draft requires explicit version and a valid identifier', () => {
  const d = { termId: '00000000-0000-0000-0000-000000000001', source: { file: 'a', quote: 'text' } }
  assert.equal(draft(JSON.stringify(d)), undefined)
  assert.equal(draft(JSON.stringify({ ...d, expectedVersion: 0 })).version, 0)
  assert.equal(draft(JSON.stringify({ ...d, expectedVersion: 0, termId: '../runs' })), undefined)
})
test('token stays in headers and conflict shows correlation ID', async (t) => {
  t.mock.method(globalThis, 'fetch', async (path, options) => {
    assert.equal(path, '/api/v1/runs')
    assert.equal(options.headers.Authorization, 'Bearer demo')
    assert.equal(options.headers['Idempotency-Key'], 'retry')
    assert.equal(options.body, '{"period":"2026-11"}')
    return Response.json({ message: 'STALE_VERSION', correlationId: 'trace' }, { status: 409 })
  })
  await assert.rejects(client('demo')('runs', { period: '2026-11' }, 'retry'), /STALE_VERSION.*trace/)
})

test('abstention cannot expose the approval form even with an attached draft', () => {
  const d = {
    termId: '00000000-0000-0000-0000-000000000001',
    expectedVersion: 0,
    source: { file: 'a', quote: 'q' },
  }
  const proposal = { needs_review: true, ambiguities: ['REGISTER_MISMATCH'] }
  const text = JSON.stringify({ model: 'fixture-v1', proposal, draft: d })
  assert.match(extraction(text).warning, /реестром/)
  assert.equal(draft(text), undefined)
  assert.equal(draft(JSON.stringify({ ...d, proposal })), undefined)
})
