import test from 'node:test'
import assert from 'node:assert/strict'
import {
  newDraft,
  addCondition,
  changeCondition,
  removeCondition,
  addParameter,
  changeParameter,
  removeParameter,
  addSort,
  changeSort,
  removeSort,
  switchMode,
  toDraftPayload,
  fromServerDefinition,
  validateStep,
  buildDebugParams,
  buildExternalRequest,
} from '../src/service-form.js'

test('editing query conditions preserves other draft fields', () => {
  let draft = newDraft()
  draft.name = '客户查询'
  draft = addCondition(draft)
  draft = changeCondition(draft, 0, { field: 'customer_id', operator: 'EQ', parameter: 'customerId' })
  draft = addCondition(draft)
  assert.equal(draft.conditions.length, 2)
  assert.equal(draft.conditions[0].parameter, 'customerId')
  assert.equal(removeCondition(draft, 0).conditions.length, 1)
  assert.equal(draft.name, '客户查询')
  assert.throws(() => changeCondition(draft, 4, { field: 'x' }))
})

test('GET and POST carry equivalent values in query and JSON with credentials omit', () => {
  const params = { customerId: '001', page: 2, size: 20 }
  const get = buildExternalRequest('GET', 'customer/orders', params, 'secret')
  assert.equal(get.url, '/api/data-service/customer/orders?customerId=001&page=2&size=20')
  assert.equal(get.headers.Authorization, 'Bearer secret')
  assert.equal(get.credentials, 'omit')
  assert.equal(get.body, undefined)
  const post = buildExternalRequest('POST', 'customer/orders', params, 'secret')
  assert.equal(post.url, '/api/data-service/customer/orders')
  assert.deepEqual(JSON.parse(post.body), params)
  assert.equal(post.headers['Content-Type'], 'application/json')
  assert.equal(post.credentials, 'omit')
})

test('rejects external path injection and non-scalar values', () => {
  for (const path of ['../admin', '/customer', 'a//b', 'https://evil.test']) {
    assert.throws(() => buildExternalRequest('GET', path, {}, 'secret'))
  }
  assert.throws(() => buildExternalRequest('DELETE', 'customer', {}, 'secret'))
  assert.throws(() => buildExternalRequest('POST', 'customer', { x: ['a', 'b'] }, 'secret'))
  assert.throws(() => buildExternalRequest('GET', 'customer', {}, ''))
})

test('parameter and sort editing with step validation', () => {
  let draft = newDraft()
  draft.name = '客户订单查询'
  draft.method = 'POST'
  draft.path = 'customer/orders'
  assert.equal(validateStep(draft, 0), '')

  draft.sourceId = 10
  draft.objectIds = [101]
  draft.outputFields = ['id', 'order_no']
  draft = addParameter(draft)
  draft = changeParameter(draft, 0, { name: 'customerId', type: 'STRING', required: true })
  draft = addParameter(draft)
  draft = changeParameter(draft, 1, { name: 'page', type: 'INTEGER', required: false })
  assert.match(validateStep(draft, 1), /page/)

  draft = removeParameter(draft, 1)
  draft = addParameter(draft)
  draft = changeParameter(draft, 1, { name: 'customerId', type: 'STRING', required: false })
  assert.match(validateStep(draft, 1), /重复/)

  draft = removeParameter(draft, 1)
  draft = addSort(draft)
  draft = changeSort(draft, 0, { field: 'id', direction: 'DESC' })
  assert.equal(draft.sort.length, 1)
  assert.equal(validateStep(draft, 1), '')

  draft = removeSort(draft, 0)
  assert.equal(draft.sort.length, 0)
})

test('mode switching preserves unsubmitted state and payload strips inactive mode fields', () => {
  let draft = newDraft()
  draft.name = '双模式草稿'
  draft.path = 'orders/detail'
  draft.sourceId = 5
  draft.objectIds = [12]
  draft.outputFields = ['id', 'amount']
  draft = addParameter(draft)
  draft = changeParameter(draft, 0, { name: 'orderId', type: 'INTEGER', required: true })
  draft = addCondition(draft)
  draft = changeCondition(draft, 0, { field: 'id', operator: 'EQ', parameter: 'orderId' })
  draft = addSort(draft)
  draft = changeSort(draft, 0, { field: 'id', direction: 'ASC' })

  const objectPayload = toDraftPayload(draft)
  assert.equal(objectPayload.sql, '')
  assert.deepEqual(objectPayload.outputFields, ['id', 'amount'])
  assert.equal(objectPayload.conditions.length, 1)

  draft = switchMode(draft, 'SQL')
  assert.equal(draft.mode, 'SQL')
  assert.deepEqual(draft.objectIds, [])
  assert.equal(draft.sql, '')
  assert.equal(draft.parameters.length, 1)

  draft.objectIds = [12, 13]
  draft.sql = 'SELECT o.id, c.name FROM orders o JOIN customer c ON o.cid = c.id WHERE o.id = :orderId'
  const sqlPayload = toDraftPayload(draft)
  assert.deepEqual(sqlPayload.outputFields, [])
  assert.deepEqual(sqlPayload.conditions, [])
  assert.deepEqual(sqlPayload.sort, [])
  assert.equal(sqlPayload.objectIds.length, 2)

  draft = switchMode(draft, 'OBJECT')
  assert.deepEqual(draft.objectIds, [12])
  assert.deepEqual(draft.outputFields, ['id', 'amount'])
  assert.equal(draft.conditions.length, 1)
  assert.equal(draft.sort.length, 1)

  draft = switchMode(draft, 'SQL')
  assert.deepEqual(draft.objectIds, [12, 13])
  assert.match(draft.sql, /SELECT o\.id/)
})

test('fromServerDefinition maps ObjectRefs to objectIds and buildDebugParams enforces required scalars', () => {
  const restored = fromServerDefinition({
    name: '客户信息',
    description: 'desc',
    method: 'POST',
    path: 'customer/info',
    mode: 'OBJECT',
    sourceId: 7,
    objects: [{ id: 88, sourceId: 7, identityHash: 'h', version: 2, metadataHash: 'm' }],
    outputFields: ['id', 'name'],
    parameters: [
      { name: 'id', type: 'INTEGER', required: true },
      { name: 'active', type: 'BOOLEAN', required: false },
      { name: 'note', type: 'STRING', required: false },
    ],
    conditions: [{ field: 'id', operator: 'EQ', parameter: 'id' }],
    sort: [{ field: 'id', direction: 'ASC' }],
    sql: null,
    maxPageSize: 50,
  })
  assert.deepEqual(restored.objectIds, [88])
  assert.equal(restored.maxPageSize, 50)
  assert.equal(restored.method, 'POST')

  assert.throws(() => buildDebugParams(restored.parameters, { id: '' }))
  assert.deepEqual(buildDebugParams(restored.parameters, { id: '1001', active: 'true', note: '' }), {
    id: 1001,
    active: true,
  })
})
