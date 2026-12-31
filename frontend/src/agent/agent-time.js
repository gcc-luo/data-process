/**
 * 消息时间展示格式：统一显示完整的年-月-日 时:分:秒（本地时区）；
 * 无效时间返回空字符串由调用方跳过展示。
 */
export function formatMessageTime(value) {
  return formatMessageFullTime(value)
}

/** 悬停提示用的完整时间：YYYY-MM-DD HH:mm:ss。 */
export function formatMessageFullTime(value) {
  if (!value) return ''
  const date = value instanceof Date ? value : new Date(value)
  if (Number.isNaN(date.getTime())) return ''
  const pad = n => String(n).padStart(2, '0')
  return `${date.getFullYear()}-${pad(date.getMonth() + 1)}-${pad(date.getDate())} ${pad(date.getHours())}:${pad(date.getMinutes())}:${pad(date.getSeconds())}`
}
