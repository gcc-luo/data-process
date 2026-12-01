import test from 'node:test'
import assert from 'node:assert/strict'
import { newDraft, addCondition, changeCondition, removeCondition, buildExternalRequest } from '../src/service-form.js'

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

test('GET and POST carry equivalent values in query and JSON', () => {
  const params = { customerId: '001', page: 2, size: 20 }
  const get = buildExternalRequest('GET', 'customer/orders', params, 'secret')
  assert.equal(get.url, '/api/data-service/customer/orders?customerId=001&page=2&size=20')
  assert.equal(get.headers.Authorization, 'Bearer secret')
  assert.equal(get.body, undefined)
  const post = buildExternalRequest('POST', 'customer/orders', params, 'secret')
  assert.equal(post.url, '/api/data-service/customer/orders')
  assert.deepEqual(JSON.parse(post.body), params)
  assert.equal(post.headers['Content-Type'], 'application/json')
})

test('rejects external path injection and non-scalar values', () => {
  for (const path of ['../admin', '/customer', 'a//b', 'https://evil.test']) {
    assert.throws(() => buildExternalRequest('GET', path, {}, 'secret'))
  }
  assert.throws(() => buildExternalRequest('DELETE', 'customer', {}, 'secret'))
  assert.throws(() => buildExternalRequest('POST', 'customer', { x: ['a', 'b'] }, 'secret'))
  assert.throws(() => buildExternalRequest('GET', 'customer', {}, ''))
})
