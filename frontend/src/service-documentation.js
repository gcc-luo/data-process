const cell = value => String(value ?? '').replace(/\|/g, '\\|').replace(/[\r\n]+/g, ' ')
const text = value => String(value ?? '').replace(/[\r\n]+/g, ' ')

function sample(type) {
  return ({ STRING: '示例值', INTEGER: 1, DECIMAL: 1.5, BOOLEAN: true, DATE: '2026-01-01', DATETIME: '2026-01-01T12:00:00' })[type] ?? '示例值'
}

function serviceSection(service) {
  const params = service.parameters || []
  const values = Object.fromEntries(params.map(p => [p.name, sample(p.type)]))
  values.page = 1
  values.size = Math.min(20, service.maxPageSize)
  const path = `/api/data-service/${service.path}`
  const example = service.method === 'GET'
    ? `curl --get "<服务地址>${path}" \\\n  -H "Authorization: Bearer <访问密钥>" \\\n${Object.entries(values).map(([key, value]) => `  --data-urlencode '${key}=${value}'`).join(' \\\n')}`
    : `curl -X POST "<服务地址>${path}" \\\n  -H "Authorization: Bearer <访问密钥>" \\\n  -H "Content-Type: application/json" \\\n  -d '${JSON.stringify(values)}'`
  const lines = [
    `## ${text(service.name)}`, '', text(service.description) || '暂无接口说明。', '',
    `- 请求方法：\`${service.method}\``, `- 请求路径：\`${path}\``, `- 已发布版本：v${service.version}`,
  ]
  if (service.limitPerMinute != null) lines.push(`- 当前空间限流：${service.limitPerMinute} 次/分钟`)
  lines.push('', '### 请求参数', '', service.method === 'GET' ? '参数通过 URL 查询字符串传递。' : '参数放在 JSON 请求体中，Content-Type 为 application/json。', '',
    '| 参数 | 类型 | 必填 | 说明 |', '| --- | --- | --- | --- |')
  for (const p of params) lines.push(`| ${cell(p.name)} | ${cell(p.type)} | ${p.required ? '是' : '否'} | ${p.type === 'DATE' ? 'YYYY-MM-DD' : p.type === 'DATETIME' ? 'ISO 8601 本地时间，例如 2026-01-01T12:00:00' : '业务参数'} |`)
  lines.push('| page | INTEGER | 否 | 页码，从 1 开始，默认 1 |', `| size | INTEGER | 否 | 每页条数，最大 ${service.maxPageSize}，默认 ${Math.min(20, service.maxPageSize)} |`, '',
    '### 请求示例', '', '将 `<服务地址>` 替换为平台提供的外部访问地址，将 `<访问密钥>` 替换为空间密钥。示例值仅用于说明。', '', '```bash', example, '```', '',
    '### 响应参数', '', '成功时返回 JSON，字段说明如下：', '',
    '| 参数 | 类型 | 说明 |', '| --- | --- | --- |',
    '| data | Array<Object> | 查询结果列表，无匹配记录时为空数组 |',
    '| page | Object | 分页信息 |',
    '| page.number | INTEGER | 当前页码，从 1 开始 |',
    '| page.size | INTEGER | 每页条数 |',
    '| page.total | INTEGER / null | 匹配记录总数；SQL 服务返回 null |',
    '| requestId | STRING | 请求标识，用于问题排查 |')
  if (service.outputFields?.length) {
    for (const field of service.outputFields) lines.push(`| data[].${cell(field)} | 以实际值为准 | 业务返回字段 |`)
    lines.push('', '业务字段类型和说明未在发布版本中保存，请以实际响应及服务提供方说明为准。')
  } else lines.push('', '业务返回字段以实际响应为准。')
  lines.push('', '### 响应示例', '', '以下示例的 `total: null` 适用于 SQL 服务。', '', '```json', JSON.stringify({ data: [], page: { number: 1, size: Math.min(20, service.maxPageSize), total: null }, requestId: '请求标识' }), '```', '')
  return lines.join('\n')
}

export function buildServiceMarkdown(title, services, enabled = true) {
  return [`# ${text(title)} API 接口文档`, '', '本文描述导出时的已发布接口；接口变更后请重新导出。',
    ...(enabled ? [] : ['**注意：该服务空间当前已停用，不能调用接口。**']), '',
    '## 调用约定', '', '- 使用服务空间访问密钥，在请求头中设置 `Authorization: Bearer <访问密钥>`。',
    '- 服务地址和访问密钥由服务提供方另行提供；请通过安全渠道传递密钥。',
    '- GET 参数会出现在 URL 中，请避免传递敏感信息。', '',
    ...(services.length ? services.map(serviceSection) : ['当前没有已授权且已发布的接口。', '']),
    '## 错误响应', '', '错误返回 JSON，包含 `code`、`message` 和 `requestId`。', '',
    '| HTTP 状态 | code | 说明 |', '| --- | --- | --- |',
    '| 400 | INVALID_PARAMETERS | 请求参数无效 |', '| 401 | UNAUTHENTICATED | 密钥无效或已停用 |',
    '| 403 | FORBIDDEN | 空间无权访问服务或已停用 |', '| 404 | NOT_FOUND | 服务未发布或路径不存在 |',
    '| 405 | METHOD_NOT_ALLOWED | 请求方法不匹配 |', '| 429 | RATE_LIMITED | 超出每分钟调用配额 |',
    '| 502 | QUERY_FAILED / SQL_DIALECT_UNVERIFIED | 服务执行失败或 SQL 方言未验证 |',
    '| 504 | QUERY_TIMEOUT | 服务查询超时 |', '', '发生错误时请向服务提供方提供 `requestId`。', ''].join('\n')
}

const escapeHtml = value => String(value).replace(/&/g, '&amp;').replace(/</g, '&lt;').replace(/>/g, '&gt;').replace(/"/g, '&quot;')

export async function createServiceDocument(markdown, format) {
  if (format === 'md') return new Blob([markdown], { type: 'text/markdown;charset=utf-8' })
  const { marked } = await import('marked')
  const tokens = marked.lexer(markdown)
  if (format === 'html') {
    const renderer = new marked.Renderer()
    renderer.html = token => escapeHtml(token.text)
    const body = marked.parser(tokens, { renderer })
    return new Blob([`<!doctype html><html lang="zh-CN"><head><meta charset="utf-8"><meta name="viewport" content="width=device-width, initial-scale=1"><title>API 接口文档</title><style>body{font:16px/1.7 system-ui,sans-serif;max-width:960px;margin:40px auto;padding:0 20px;color:#25334a}h1,h2{border-bottom:1px solid #dce3ed;padding-bottom:8px}table{border-collapse:collapse;width:100%}th,td{border:1px solid #dce3ed;padding:8px;text-align:left}th{background:#f2f6fb}pre{background:#f2f6fb;padding:16px;overflow:auto}code{word-break:break-word}</style></head><body>${body}</body></html>`], { type: 'text/html;charset=utf-8' })
  }
  if (format !== 'docx') throw new Error('不支持的文档格式')
  const { Document, Packer, Paragraph, TextRun, Table, TableRow, TableCell, HeadingLevel, WidthType } = await import('docx')
  const clean = value => String(value ?? '').replace(/`|\*\*/g, '').replace(/\\\|/g, '|')
  const children = []
  for (const token of tokens) {
    if (token.type === 'heading') children.push(new Paragraph({ text: clean(token.text), heading: [HeadingLevel.HEADING_1, HeadingLevel.HEADING_2, HeadingLevel.HEADING_3][Math.min(token.depth, 3) - 1] }))
    else if (token.type === 'paragraph' || token.type === 'html') children.push(new Paragraph({ text: clean(token.text), spacing: { after: 120 } }))
    else if (token.type === 'code') for (const line of token.text.split('\n')) children.push(new Paragraph({ children: [new TextRun({ text: line || ' ', font: 'Consolas', size: 19 })] }))
    else if (token.type === 'list') for (const item of token.items) children.push(new Paragraph({ text: clean(item.text), bullet: { level: 0 } }))
    else if (token.type === 'table') {
      const rows = [token.header, ...token.rows]
      children.push(new Table({ width: { size: 100, type: WidthType.PERCENTAGE }, rows: rows.map(row => new TableRow({ children: row.map(c => new TableCell({ children: [new Paragraph(clean(c.text))] })) })) }))
    }
  }
  return Packer.toBlob(new Document({ sections: [{ properties: {}, children }] }))
}

export async function downloadServiceDocument(name, markdown, format) {
  const blob = await createServiceDocument(markdown, format)
  const url = URL.createObjectURL(blob)
  const link = document.createElement('a')
  link.href = url
  link.download = `${String(name).replace(/[\\/:*?"<>|\x00-\x1f]/g, '_') || 'api'}-接口文档.${format}`
  document.body.appendChild(link)
  link.click()
  link.remove()
  setTimeout(() => URL.revokeObjectURL(url), 1000)
}
