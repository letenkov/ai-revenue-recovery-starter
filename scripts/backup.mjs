// Small synthetic dumps only. Authenticate the entire archive before emitting any plaintext.
import { createCipheriv, createDecipheriv, randomBytes } from 'node:crypto'
import { readFileSync } from 'node:fs'

const header = Buffer.from('RRPG1')
const [mode, keyPath] = process.argv.slice(2)
const key = readFileSync(keyPath)
const input = readFileSync(0)
if (key.length !== 32) throw Error('Expected a 32-byte key')
if (mode === 'seal') {
  if (!input.subarray(0, 5).equals(Buffer.from('PGDMP'))) throw Error('Expected custom pg_dump')
  const nonce = randomBytes(12)
  const cipher = createCipheriv('aes-256-gcm', key, nonce)
  cipher.setAAD(header)
  process.stdout.write(Buffer.concat([header, nonce, cipher.update(input), cipher.final(), cipher.getAuthTag()]))
} else if (mode === 'open') {
  if (input.length < 38 || !input.subarray(0, 5).equals(header)) throw Error('Invalid backup')
  const cipher = createDecipheriv('aes-256-gcm', key, input.subarray(5, 17))
  cipher.setAAD(header)
  cipher.setAuthTag(input.subarray(-16))
  process.stdout.write(Buffer.concat([cipher.update(input.subarray(17, -16)), cipher.final()]))
} else {
  throw Error('Usage: node scripts/backup.mjs seal|open KEY_FILE < input > output')
}
