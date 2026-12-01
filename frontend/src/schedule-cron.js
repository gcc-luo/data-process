/** 定时计划 cron 工具：常用预设与 Spring 6 段表达式互转、下次执行时间预览。 */
import { CronExpressionParser } from 'cron-parser'

export const SCHEDULE_MODES = [
  { value: 'hourly', label: '每小时' },
  { value: 'daily', label: '每天' },
  { value: 'weekly', label: '每周' },
  { value: 'monthly', label: '每月' },
  { value: 'custom', label: '自定义' }
]

export const WEEKDAY_OPTIONS = [
  { value: 1, label: '周一' }, { value: 2, label: '周二' }, { value: 3, label: '周三' },
  { value: 4, label: '周四' }, { value: 5, label: '周五' }, { value: 6, label: '周六' },
  { value: 0, label: '周日' }
]

const int = (value, min, max) => {
  const n = Number(value)
  return Number.isInteger(n) && n >= min && n <= max ? n : null
}

/** 由预设生成 Spring 6 段表达式（秒 分 时 日 月 周）。 */
export function buildCron({ mode, hour = 0, minute = 0, second = 0, weekday = 1, day = 1, expression = '' } = {}) {
  const s = int(second, 0, 59) ?? 0
  const m = int(minute, 0, 59) ?? 0
  const h = int(hour, 0, 23) ?? 0
  switch (mode) {
    case 'hourly': return '0 0 * * * *'
    case 'daily': return `${s} ${m} ${h} * * *`
    case 'weekly': {
      const w = int(weekday, 0, 7) ?? 1
      return `${s} ${m} ${h} * * ${w === 7 ? 0 : w}`
    }
    case 'monthly': {
      const d = int(day, 1, 31) ?? 1
      return `${s} ${m} ${h} ${d} * *`
    }
    default: return expression
  }
}

/** 将已有表达式识别为预设；无法无损识别时返回 custom，保留原表达式。 */
export function parseCron(expression) {
  const parts = String(expression || '').trim().split(/\s+/)
  if (parts.length !== 6) return { mode: 'custom' }
  const [s, m, h, dom, mon, dow] = parts
  const second = int(s, 0, 59)
  const minute = int(m, 0, 59)
  const hour = h === '*' ? null : int(h, 0, 23)
  if (second == null || minute == null || mon !== '*') return { mode: 'custom' }
  if (dom === '*' && dow === '*') {
    if (h === '*' && second === 0 && minute === 0) return { mode: 'hourly' }
    if (hour != null) return { mode: 'daily', second, minute, hour }
    return { mode: 'custom' }
  }
  if (dom === '*' && dow !== '*' && hour != null) {
    const weekday = int(dow, 0, 7)
    if (weekday != null) return { mode: 'weekly', second, minute, hour, weekday: weekday === 7 ? 0 : weekday }
  }
  if (dow === '*' && dom !== '*' && hour != null) {
    const day = int(dom, 1, 31)
    if (day != null) return { mode: 'monthly', second, minute, hour, day }
  }
  return { mode: 'custom' }
}

/** 计算未来 count 次执行时间；表达式或时区非法时返回空数组。 */
export function nextRuns(expression, zone = 'Asia/Shanghai', count = 3, from = new Date()) {
  try {
    const interval = CronExpressionParser.parse(String(expression || '').trim(), { currentDate: from, tz: zone || undefined })
    const runs = []
    for (let i = 0; i < count; i++) runs.push(interval.next().toDate())
    return runs
  } catch {
    return []
  }
}

/** 按计划时区格式化为 YYYY-MM-DD HH:mm:ss。 */
export function formatRunTime(date, zone = 'Asia/Shanghai') {
  try {
    const formatter = new Intl.DateTimeFormat('en-CA', {
      timeZone: zone || 'Asia/Shanghai',
      year: 'numeric', month: '2-digit', day: '2-digit',
      hour: '2-digit', minute: '2-digit', second: '2-digit', hourCycle: 'h23'
    })
    const parts = Object.fromEntries(formatter.formatToParts(date).map(p => [p.type, p.value]))
    return `${parts.year}-${parts.month}-${parts.day} ${parts.hour}:${parts.minute}:${parts.second}`
  } catch {
    return ''
  }
}

const pad2 = n => String(n).padStart(2, '0')

function summarizeCron(cron) {
  const parsed = parseCron(cron)
  switch (parsed.mode) {
    case 'hourly':
      return '每小时'
    case 'daily':
      return `每日 ${pad2(parsed.hour)}:${pad2(parsed.minute)}`
    case 'weekly': {
      const weekdayLabel = WEEKDAY_OPTIONS.find(w => w.value === parsed.weekday)?.label || '周一'
      return `每${weekdayLabel} ${pad2(parsed.hour)}:${pad2(parsed.minute)}`
    }
    case 'monthly':
      return `每月${parsed.day}日 ${pad2(parsed.hour)}:${pad2(parsed.minute)}`
    default:
      return ''
  }
}

/** 生成编辑器顶栏「定时调度」入口的状态、简短标签与悬浮说明。 */
export function describeScheduleBadge(schedule) {
  if (!schedule || !String(schedule.cron || '').trim()) {
    return { status: 'none', label: '定时调度', tooltip: '配置定时调度计划（当前未配置）' }
  }
  const summary = summarizeCron(schedule.cron)
  const zone = schedule.zone || 'Asia/Shanghai'
  if (schedule.enabled === false) {
    return {
      status: 'paused',
      label: '定时 · 已暂停',
      tooltip: summary
        ? `定时调度已暂停：${summary}（${zone}），点击修改`
        : `定时调度已暂停（${schedule.cron}），点击修改`
    }
  }
  return {
    status: 'enabled',
    label: summary ? `定时 · ${summary}` : '定时 · 已开启',
    tooltip: summary
      ? `定时调度已开启：${summary}（${zone}），点击修改`
      : `定时调度已开启：${schedule.cron}（${zone}），点击修改`
  }
}
