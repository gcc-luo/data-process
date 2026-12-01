import { test } from 'node:test'
import assert from 'node:assert/strict'
import { buildCron, parseCron, nextRuns, formatRunTime, WEEKDAY_OPTIONS, describeScheduleBadge } from '../src/schedule-cron.js'

test('buildCron 生成 Spring 六段预设表达式', () => {
  assert.equal(buildCron({ mode: 'hourly' }), '0 0 * * * *')
  assert.equal(buildCron({ mode: 'daily', hour: 9, minute: 30, second: 5 }), '5 30 9 * * *')
  assert.equal(buildCron({ mode: 'weekly', weekday: 1, hour: 8, minute: 0, second: 0 }), '0 0 8 * * 1')
  assert.equal(buildCron({ mode: 'weekly', weekday: 0, hour: 8 }), '0 0 8 * * 0')
  assert.equal(buildCron({ mode: 'monthly', day: 15, hour: 2 }), '0 0 2 15 * *')
  assert.equal(buildCron({ mode: 'custom', expression: '0 0 0 L * *' }), '0 0 0 L * *')
})

test('parseCron 识别常用预设并保留时间', () => {
  assert.deepEqual(parseCron('0 0 * * * *'), { mode: 'hourly' })
  assert.deepEqual(parseCron('5 30 9 * * *'), { mode: 'daily', second: 5, minute: 30, hour: 9 })
  assert.deepEqual(parseCron('0 0 8 * * 7'), { mode: 'weekly', second: 0, minute: 0, hour: 8, weekday: 0 })
  assert.deepEqual(parseCron('0 0 2 15 * *'), { mode: 'monthly', second: 0, minute: 0, hour: 2, day: 15 })
})

test('parseCron 无法无损识别时回退自定义', () => {
  assert.deepEqual(parseCron('0 0 2 * * *'), { mode: 'daily', second: 0, minute: 0, hour: 2 })
  assert.equal(parseCron('0 0 0 * *').mode, 'custom')
  assert.equal(parseCron('0 0 0 ? * *').mode, 'custom')
  assert.equal(parseCron('0 0 9-18 * * *').mode, 'custom')
  assert.equal(parseCron('0 0 0 1 1 *').mode, 'custom')
  assert.equal(parseCron('0 15 * * * *').mode, 'custom')
})

test('预设与解析可往返', () => {
  const modes = [
    { mode: 'daily', hour: 9, minute: 30, second: 5 },
    { mode: 'weekly', weekday: 3, hour: 18, minute: 0, second: 0 },
    { mode: 'monthly', day: 1, hour: 0, minute: 0, second: 0 }
  ]
  for (const input of modes) {
    const parsed = parseCron(buildCron(input))
    for (const [key, value] of Object.entries(input)) assert.equal(parsed[key], value, key)
  }
})

test('nextRuns 按指定时区计算未来三次执行时间', () => {
  const from = new Date('2026-11-30T00:00:00+08:00')
  const runs = nextRuns('0 0 0 * * *', 'Asia/Shanghai', 3, from)
  assert.equal(runs.length, 3)
  assert.deepEqual(runs.map(d => formatRunTime(d, 'Asia/Shanghai')), [
    '2026-12-01 00:00:00',
    '2026-12-02 00:00:00',
    '2026-12-03 00:00:00'
  ])
})

test('nextRuns 对非法表达式或时区返回空数组', () => {
  assert.deepEqual(nextRuns('bad cron here', 'Asia/Shanghai'), [])
  assert.deepEqual(nextRuns('0 0 0 * * *', 'Not/AZone'), [])
  assert.equal(formatRunTime(new Date(), 'Not/AZone'), '')
})

test('星期选项覆盖周一到周日', () => {
  assert.deepEqual(WEEKDAY_OPTIONS.map(o => o.label), ['周一', '周二', '周三', '周四', '周五', '周六', '周日'])
})

test('describeScheduleBadge 格式化未配置、暂停与各预设状态', () => {
  assert.deepEqual(describeScheduleBadge(null), {
    status: 'none',
    label: '定时调度',
    tooltip: '配置定时调度计划（当前未配置）'
  })
  assert.equal(describeScheduleBadge({ cron: '   ', enabled: true }).status, 'none')

  const paused = describeScheduleBadge({ cron: '0 0 0 * * *', zone: 'Asia/Shanghai', enabled: false })
  assert.equal(paused.status, 'paused')
  assert.equal(paused.label, '定时 · 已暂停')
  assert.match(paused.tooltip, /每日 00:00/)

  const hourly = describeScheduleBadge({ cron: '0 0 * * * *', zone: 'Asia/Shanghai', enabled: true })
  assert.equal(hourly.status, 'enabled')
  assert.equal(hourly.label, '定时 · 每小时')

  const daily = describeScheduleBadge({ cron: '0 0 0 * * *', zone: 'Asia/Shanghai', enabled: true })
  assert.equal(daily.status, 'enabled')
  assert.equal(daily.label, '定时 · 每日 00:00')

  const weekly = describeScheduleBadge({ cron: '0 30 8 * * 1', zone: 'Asia/Shanghai', enabled: true })
  assert.equal(weekly.status, 'enabled')
  assert.equal(weekly.label, '定时 · 每周一 08:30')

  const monthly = describeScheduleBadge({ cron: '0 0 2 15 * *', zone: 'Asia/Shanghai', enabled: true })
  assert.equal(monthly.status, 'enabled')
  assert.equal(monthly.label, '定时 · 每月15日 02:00')

  const custom = describeScheduleBadge({ cron: '0 0 9-18 * * *', zone: 'Asia/Shanghai', enabled: true })
  assert.equal(custom.status, 'enabled')
  assert.equal(custom.label, '定时 · 已开启')
  assert.match(custom.tooltip, /0 0 9-18 \* \* \*/)
})
