import { test } from 'node:test'
import assert from 'node:assert/strict'
import { randomBytes } from 'node:crypto'
import { spawnSync } from 'node:child_process'
import { mkdtempSync, rmSync, writeFileSync } from 'node:fs'
import { tmpdir } from 'node:os'
import { join } from 'node:path'
import { fileURLToPath } from 'node:url'

const tool = fileURLToPath(new URL('./backup.mjs', import.meta.url))

test('backup authenticates before returning any plaintext', t => {
  const dir = mkdtempSync(join(tmpdir(), 'rr-backup-'))
  t.after(() => rmSync(dir, { recursive: true, force: true }))
  const key = join(dir, 'key')
  const run = (mode, input) => spawnSync(process.execPath, [tool, mode, key], { input })
  const reject = result => {
    assert.equal(result.status, 1)
    assert.equal(result.stdout.length, 0)
  }
  writeFileSync(key, randomBytes(32), { mode: 0o600 })
  const fixture = Buffer.concat([Buffer.from('PGDMP'), randomBytes(4096)])
  const sealed = run('seal', fixture)
  assert.equal(sealed.status, 0)
  assert.deepEqual(run('open', sealed.stdout).stdout, fixture)
  assert.notDeepEqual(run('seal', fixture).stdout, sealed.stdout)
  reject(run('seal', Buffer.from('not a dump')))
  reject(run('open', sealed.stdout.subarray(0, -1)))
  const corrupted = Buffer.from(sealed.stdout)
  corrupted[25] ^= 1
  reject(run('open', corrupted))
  writeFileSync(key, randomBytes(32))
  reject(run('open', sealed.stdout))
})
