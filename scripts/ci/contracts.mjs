import assert from 'node:assert/strict'
import { readFileSync } from 'node:fs'
import SwaggerParser from '@apidevtools/swagger-parser'

const api = await SwaggerParser.validate('contracts/openapi.yaml', { resolve: { external: false } })
const schema = JSON.parse(readFileSync('contracts/investigation.schema.json', 'utf8'))
delete schema.$schema
// OpenAPI 3.0 needs an explicit string type for this enum.
schema.properties.status.type ??= 'string'
assert.deepEqual(api.components.schemas.InvestigationReport.properties.conclusion, schema)
const operations = Object.values(api.paths).flatMap(path => Object.values(path).map(op => op.operationId))
assert.ok(operations.every(Boolean) && operations.length === new Set(operations).size)
console.log('PASS OpenAPI', api.info.version, operations.length, 'operations and investigation schema')
