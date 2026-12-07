<script setup>
import { computed } from 'vue'
import { Marked, Renderer } from 'marked'

const props = defineProps({
  content: {
    type: String,
    default: '',
  },
  streaming: {
    type: Boolean,
    default: false,
  },
})

function escapeHtml(value) {
  return String(value ?? '')
    .replace(/&/g, '&amp;')
    .replace(/</g, '&lt;')
    .replace(/>/g, '&gt;')
    .replace(/"/g, '&quot;')
    .replace(/'/g, '&#39;')
}

const SAFE_LINK_RE = /^(https?:|mailto:|\/|#)/i
const baseTableRenderer = Renderer.prototype.table

const markdownParser = new Marked({
  gfm: true,
  breaks: true,
  renderer: {
    html(token) {
      return escapeHtml(token.raw ?? token.text ?? '')
    },
    link(token) {
      const rawHref = String(token.href ?? '').trim()
      const safeHref = SAFE_LINK_RE.test(rawHref) ? escapeHtml(rawHref) : ''
      const text = this.parser.parseInline(token.tokens)
      if (!safeHref) return text
      const titleAttr = token.title ? ` title="${escapeHtml(token.title)}"` : ''
      return `<a href="${safeHref}"${titleAttr} target="_blank" rel="noopener noreferrer">${text}</a>`
    },
    image(token) {
      return escapeHtml(token.text || '')
    },
    code(token) {
      const lang = String(token.lang ?? '').trim().split(/\s+/)[0]
      const escapedCode = escapeHtml(token.text ?? '')
      const langBadge = lang ? `<div class="md-code-lang">${escapeHtml(lang)}</div>` : ''
      return `<div class="md-code-block">${langBadge}<pre><code>${escapedCode}</code></pre></div>`
    },
    table(token) {
      return `<div class="md-table-wrap">${baseTableRenderer.call(this, token)}</div>`
    },
  },
})

const renderedHtml = computed(() => {
  const source = props.content
  if (!source) return ''
  return markdownParser.parse(source)
})
</script>

<template>
  <div class="askdata-markdown" :class="{ 'is-streaming': streaming }">
    <div v-if="renderedHtml" class="askdata-markdown-body" v-html="renderedHtml" />
    <span v-if="streaming" class="md-streaming-cursor" aria-hidden="true" />
  </div>
</template>

<style scoped>
.askdata-markdown {
  font-size: 14px;
  line-height: 1.75;
  color: #1e293b;
  font-variant-numeric: tabular-nums;
  word-break: break-word;
}

.askdata-markdown-body :deep(> *:first-child) {
  margin-top: 0;
}

.askdata-markdown-body :deep(> *:last-child) {
  margin-bottom: 0;
}

.askdata-markdown-body :deep(h1),
.askdata-markdown-body :deep(h2),
.askdata-markdown-body :deep(h3),
.askdata-markdown-body :deep(h4) {
  color: #0f172a;
  line-height: 1.4;
  letter-spacing: -0.01em;
}

.askdata-markdown-body :deep(h1) {
  margin: 16px 0 8px;
  font-size: 17px;
  font-weight: 700;
}

.askdata-markdown-body :deep(h2) {
  position: relative;
  margin: 15px 0 8px;
  padding-left: 10px;
  font-size: 15.5px;
  font-weight: 650;
}

.askdata-markdown-body :deep(h2::before) {
  content: '';
  position: absolute;
  left: 0;
  top: 0.22em;
  width: 3px;
  height: 0.96em;
  border-radius: 2px;
  background: #2563eb;
}

.askdata-markdown-body :deep(h3) {
  margin: 12px 0 6px;
  font-size: 14.5px;
  font-weight: 650;
}

.askdata-markdown-body :deep(h4) {
  margin: 10px 0 4px;
  font-size: 14px;
  font-weight: 600;
}

.askdata-markdown-body :deep(p) {
  margin: 0 0 10px;
}

.askdata-markdown-body :deep(p:last-child) {
  margin-bottom: 0;
}

.askdata-markdown-body :deep(strong) {
  font-weight: 600;
  color: #0f172a;
}

.askdata-markdown-body :deep(ul),
.askdata-markdown-body :deep(ol) {
  margin: 6px 0 10px;
  padding-left: 0;
}

.askdata-markdown-body :deep(ul:last-child),
.askdata-markdown-body :deep(ol:last-child) {
  margin-bottom: 0;
}

.askdata-markdown-body :deep(ul > li) {
  position: relative;
  list-style: none;
  padding-left: 16px;
  margin: 4px 0;
}

.askdata-markdown-body :deep(ul > li::before) {
  content: '';
  position: absolute;
  left: 3px;
  top: 0.72em;
  width: 5px;
  height: 5px;
  border-radius: 50%;
  background: #2563eb;
  transform: translateY(-50%);
}

.askdata-markdown-body :deep(ul ul) {
  margin: 4px 0 4px 2px;
  padding-left: 14px;
  border-left: 1px solid #e2e8f0;
}

.askdata-markdown-body :deep(ul ul > li::before) {
  left: 2px;
  width: 5px;
  height: 5px;
  background: transparent;
  border: 1.5px solid #94a3b8;
  box-sizing: border-box;
}

.askdata-markdown-body :deep(ol) {
  padding-left: 20px;
}

.askdata-markdown-body :deep(ol > li) {
  list-style: decimal;
  padding-left: 2px;
  margin: 4px 0;
}

.askdata-markdown-body :deep(ol > li::marker) {
  color: #475569;
  font-weight: 600;
  font-variant-numeric: tabular-nums;
}

.askdata-markdown-body :deep(li > p) {
  margin: 0;
}

.askdata-markdown-body :deep(li input[type='checkbox']) {
  accent-color: #2563eb;
  margin-right: 6px;
  vertical-align: middle;
}

.askdata-markdown-body :deep(:not(pre) > code) {
  background: #eff4fb;
  color: #1d4ed8;
  border: 1px solid #dbeafe;
  border-radius: 5px;
  padding: 1px 6px;
  font-size: 0.875em;
  font-family: 'JetBrains Mono', 'Fira Code', ui-monospace, SFMono-Regular, Menlo, Consolas, monospace;
}

.askdata-markdown-body :deep(.md-code-block) {
  margin: 10px 0;
  border: 1px solid #e2e8f0;
  border-radius: 8px;
  background: #f8fafc;
  overflow: hidden;
}

.askdata-markdown-body :deep(.md-code-lang) {
  padding: 4px 12px;
  background: #f1f5f9;
  border-bottom: 1px solid #e2e8f0;
  font-size: 11px;
  font-weight: 600;
  color: #64748b;
  font-family: 'JetBrains Mono', 'Fira Code', ui-monospace, SFMono-Regular, Menlo, Consolas, monospace;
}

.askdata-markdown-body :deep(.md-code-block pre) {
  margin: 0;
  padding: 10px 12px;
  overflow-x: auto;
  font-size: 12.5px;
  line-height: 1.6;
  color: #0f172a;
  font-family: 'JetBrains Mono', 'Fira Code', ui-monospace, SFMono-Regular, Menlo, Consolas, monospace;
}

.askdata-markdown-body :deep(blockquote) {
  margin: 10px 0;
  padding: 8px 14px;
  border-left: 3px solid #2563eb;
  background: #f8fafc;
  border-radius: 0 8px 8px 0;
  color: #475569;
}

.askdata-markdown-body :deep(.md-table-wrap) {
  overflow-x: auto;
  margin: 10px 0;
  border: 1px solid #e2e8f0;
  border-radius: 8px;
  background: #ffffff;
}

.askdata-markdown-body :deep(table) {
  width: 100%;
  border-collapse: collapse;
  font-size: 13px;
}

.askdata-markdown-body :deep(th),
.askdata-markdown-body :deep(td) {
  padding: 8px 12px;
  border-bottom: 1px solid #eef2f7;
  text-align: left;
  vertical-align: top;
}

.askdata-markdown-body :deep(th) {
  background: #f8fafc;
  color: #0f172a;
  font-weight: 600;
}

.askdata-markdown-body :deep(tbody tr:last-child td) {
  border-bottom: none;
}

.askdata-markdown-body :deep(tbody tr:hover) {
  background: #f8fafc;
}

.askdata-markdown-body :deep(hr) {
  border: none;
  border-top: 1px solid #e2e8f0;
  margin: 14px 0;
}

.askdata-markdown-body :deep(a) {
  color: #2563eb;
  text-decoration: none;
  border-bottom: 1px solid rgba(37, 99, 235, 0.3);
}

.askdata-markdown-body :deep(a:hover) {
  border-bottom-color: #2563eb;
}

.md-streaming-cursor {
  display: inline-block;
  width: 7px;
  height: 15px;
  margin-top: 2px;
  vertical-align: text-bottom;
  background: #2563eb;
  animation: askdata-md-blink 0.9s steps(1) infinite;
}

@keyframes askdata-md-blink {
  50% {
    opacity: 0;
  }
}

@media (prefers-reduced-motion: reduce) {
  .md-streaming-cursor {
    animation: none;
  }
}
</style>
