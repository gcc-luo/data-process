import { test } from 'node:test'
import assert from 'node:assert/strict'
import { login, authorizedRequest, sessionExpired } from '../src/auth.js'

test('login fetches CSRF token and submits encoded credentials', async () => {
  const requests = []
  const fetcher = async (url, options) => {
    requests.push([url, options])
    return url === '/api/csrf' ? { ok: true, json: async () => ({ headerName: 'X-CSRF-TOKEN', token: 'abc' }) } : { ok: true, status: 204 }
  }
  await login('alice', 'p&ss', null, fetcher)
  assert.equal(requests[1][0], '/api/login')
  assert.equal(requests[1][1].headers['X-CSRF-TOKEN'], 'abc')
  assert.equal(new URLSearchParams(requests[1][1].body).get('password'), 'p&ss')
})

test('authorized mutation uses fresh CSRF token', async () => {
  const requests = []
  const fetcher = async (url, options) => {
    requests.push([url, options])
    return url === '/api/csrf' ? { ok: true, json: async () => ({ headerName: 'X-CSRF-TOKEN', token: 'new' }) } : { ok: true }
  }
  await authorizedRequest('/api/workflows/validate', { method: 'POST', headers: { 'Content-Type': 'application/json' }, body: '{}' }, fetcher)
  assert.equal(requests[1][1].headers['X-CSRF-TOKEN'], 'new')
})
test('sessionExpired marks sessions superseded by another login', () => {
  const events = []
  globalThis.window = { dispatchEvent: event => events.push(event) }
  const response = { status: 401, headers: { get: name => name === 'X-Session-Expired' ? 'superseded' : null } }
  assert.equal(sessionExpired(response), true)
  assert.equal(events.length, 1)
  assert.equal(events[0].type, 'governance:session-expired')
  assert.equal(events[0].detail.reason, 'superseded')
  delete globalThis.window
})

test('sessionExpired keeps the generic reason for ordinary expiry and ignores non-401', () => {
  const events = []
  globalThis.window = { dispatchEvent: event => events.push(event) }
  const response = { status: 401, headers: { get: () => null } }
  assert.equal(sessionExpired(response), true)
  assert.equal(events[0].detail.reason, 'expired')
  assert.equal(sessionExpired({ status: 200, headers: { get: () => null } }), false)
  delete globalThis.window
})

test('authorizedRequest reports a superseded 401 to the app', async () => {
  const events = []
  globalThis.window = { dispatchEvent: event => events.push(event) }
  const fetcher = async url => url === '/api/csrf'
    ? { ok: true, json: async () => ({ headerName: 'X-CSRF-TOKEN', token: 't' }) }
    : { ok: false, status: 401, headers: { get: name => name === 'X-Session-Expired' ? 'superseded' : null } }
  const response = await authorizedRequest('/api/session', {}, fetcher)
  assert.equal(response.status, 401)
  assert.equal(events[0].detail.reason, 'superseded')
  delete globalThis.window
})
