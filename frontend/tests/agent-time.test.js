import test from 'node:test'
import assert from 'node:assert/strict'
import { formatMessageTime, formatMessageFullTime } from '../src/agent/agent-time.js'

test('message time shows full year-month-day hour:minute:second', () => {
  const iso = new Date(2026, 11, 31, 9, 5, 7).toISOString()
  assert.equal(formatMessageTime(iso), '2026-12-31 09:05:07')
})

test('yesterday and cross-year values keep the same full format', () => {
  assert.equal(formatMessageTime(new Date(2026, 11, 30, 18, 42, 3).toISOString()), '2026-12-30 18:42:03')
  assert.equal(formatMessageTime(new Date(2025, 0, 3, 7, 8, 9).toISOString()), '2025-01-03 07:08:09')
})

test('pads every component to two digits', () => {
  assert.equal(formatMessageTime(new Date(2026, 0, 1, 0, 0, 0).toISOString()), '2026-01-01 00:00:00')
})

test('accepts Date instances', () => {
  assert.equal(formatMessageTime(new Date(2026, 5, 15, 14, 30, 45)), '2026-06-15 14:30:45')
})

test('invalid or empty values return empty string', () => {
  assert.equal(formatMessageTime(''), '')
  assert.equal(formatMessageTime('not-a-date'), '')
  assert.equal(formatMessageTime(null), '')
  assert.equal(formatMessageFullTime(''), '')
})
