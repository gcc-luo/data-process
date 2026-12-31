<script setup lang="ts">
import { withBase } from 'vitepress'

interface Chapter {
  title: string
  desc: string
  link: string
}

interface Showcase {
  title: string
  desc: string
  link: string
  linkText: string
  image: string
  alt: string
}

const chapters: Chapter[] = [
  { title: '入门指南', desc: '界面导航、快速上手与核心业务流程', link: '/manual/guide/' },
  { title: '数据资产', desc: '数据源、驱动、字典、数据对象与主数据', link: '/manual/assets/' },
  { title: '数据处理', desc: 'DAG 编排画布、定时调度与运行控制台', link: '/manual/processing/' },
  { title: '数据服务', desc: '服务空间、API 发布、限流与调用统计', link: '/manual/service/' },
  { title: 'BI 分析', desc: '数据集、仪表板、数据大屏与公开分享', link: '/manual/bi/' },
  { title: '智能问数', desc: '自然语言问答、知识库与模型管理', link: '/manual/askdata/' },
  { title: 'AI 助手', desc: '对话式操作、工具轨迹与高风险确认', link: '/manual/agent/' },
  { title: '系统管理', desc: '部门、用户、角色、菜单与审计记录', link: '/manual/system/' },
  { title: '常见问题', desc: '部署运维、使用疑难与故障排查', link: '/manual/faq/' }
]

const showcases: Showcase[] = [
  {
    title: 'AI 助手，对话即操作',
    desc: '自动调用平台工具完成查询、诊断与执行，工具轨迹全程可见，高风险操作先确认再执行。',
    link: '/manual/agent/',
    linkText: '阅读 AI 助手章节',
    image: '/images/26-ai-assistant.png',
    alt: 'AI 助手对话与工具轨迹'
  },
  {
    title: '平台工作台',
    desc: '一个入口覆盖资产纳管、任务编排、服务发布、分析看板与智能问数。',
    link: '/manual/guide/',
    linkText: '从入门指南开始',
    image: '/images/00-home.png',
    alt: '数据治理平台首页工作台'
  }
]
</script>

<template>
  <div class="ds-home">
    <header class="ds-cover">
      <div class="ds-cover-inner">
        <div class="ds-cover-main">
          <h1>数据治理平台<br /><span>在线用户手册</span></h1>
          <p class="ds-lead">
            从数据源接入、任务编排、API 发布到分析与智能问数，一套系统完成数据治理全链路。全部源码开放，遵循 Apache-2.0，可免费商用。
          </p>
          <div class="ds-actions">
            <a class="ds-btn ds-btn-primary" :href="withBase('/manual/guide/')">开始阅读手册</a>
            <a class="ds-btn" :href="withBase('/manual/guide/flows')">核心业务流程</a>
            <a class="ds-textlink" :href="withBase('/deploy/')">部署指南</a>
          </div>
        </div>

        <nav class="ds-toc" aria-label="手册目录">
          <div class="ds-toc-head">
            <span>手册目录</span>
            <span class="ds-toc-count">共 {{ chapters.length }} 章</span>
          </div>
          <ul>
            <li v-for="c in chapters" :key="c.link">
              <a :href="withBase(c.link)">
                <span class="ds-toc-title">{{ c.title }}</span>
                <span class="ds-toc-desc">{{ c.desc }}</span>
              </a>
            </li>
          </ul>
        </nav>
      </div>
    </header>

    <section v-for="s in showcases" :key="s.image" class="ds-showcase">
      <div class="ds-showcase-inner">
        <div class="ds-showcase-head">
          <div class="ds-showcase-copy">
            <h2>{{ s.title }}</h2>
            <p>{{ s.desc }}</p>
          </div>
          <a class="ds-textlink" :href="withBase(s.link)">{{ s.linkText }}</a>
        </div>
        <figure class="ds-shot">
          <img :src="withBase(s.image)" :alt="s.alt" width="1440" height="900" loading="lazy" />
        </figure>
      </div>
    </section>
  </div>
</template>

<style scoped>
.ds-home {
  --ds-ink: #1d2129;
  --ds-muted: #5f6b7a;
  --ds-line: #e4e9f0;
  --ds-line-soft: #eef1f6;
  --ds-card: #ffffff;
  --ds-cover: #f5f7fa;
  --ds-brand: #1677ff;
  --ds-brand-hover: #0e63e6;
  --ds-brand-soft: #f0f6ff;
  --ds-control-border: #d5dce6;
  font-family: 'Inter', 'PingFang SC', 'HarmonyOS Sans SC', 'Microsoft YaHei', 'Noto Sans SC', -apple-system, BlinkMacSystemFont, 'Segoe UI', sans-serif;
  color: var(--ds-ink);
}

.ds-home a {
  text-decoration: none;
}

.ds-home a:focus-visible {
  outline: 2px solid var(--ds-brand);
  outline-offset: 2px;
  border-radius: 6px;
}

/* 封面区：左侧标题 + 右侧手册目录 */
.ds-cover {
  padding-top: var(--vp-nav-height);
  background: var(--ds-cover);
  border-bottom: 1px solid var(--ds-line);
}

.ds-cover-inner {
  display: grid;
  grid-template-columns: minmax(0, 1fr) 440px;
  gap: 72px;
  align-items: center;
  max-width: 1120px;
  margin: 0 auto;
  padding: 72px 24px 80px;
}

.ds-cover h1 {
  margin: 0;
  font-size: 54px;
  font-weight: 700;
  line-height: 1.16;
  letter-spacing: 0;
  color: var(--ds-ink);
}

.ds-lead {
  max-width: 31em;
  margin: 24px 0 0;
  font-size: 16px;
  line-height: 1.85;
  color: var(--ds-muted);
}

.ds-actions {
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  gap: 12px;
  margin-top: 32px;
}

.ds-btn {
  display: inline-flex;
  align-items: center;
  height: 42px;
  padding: 0 20px;
  border: 1px solid var(--ds-control-border);
  border-radius: 8px;
  background: var(--ds-card);
  color: var(--ds-ink);
  font-size: 14.5px;
  font-weight: 500;
  line-height: 1;
  transition: background-color 0.15s ease, border-color 0.15s ease, color 0.15s ease;
}

.ds-btn:hover {
  border-color: var(--ds-brand);
  color: var(--ds-brand);
}

.ds-btn-primary {
  border-color: var(--ds-brand);
  background: var(--ds-brand);
  color: #ffffff;
  font-weight: 600;
}

.ds-btn-primary:hover {
  border-color: var(--ds-brand-hover);
  background: var(--ds-brand-hover);
  color: #ffffff;
}

.ds-textlink {
  margin-left: 8px;
  color: var(--ds-brand);
  font-size: 14px;
  font-weight: 500;
  white-space: nowrap;
}

.ds-textlink:hover {
  color: var(--ds-brand-hover);
  text-decoration: underline;
  text-underline-offset: 4px;
}

/* 手册目录卡片 */
.ds-toc {
  overflow: hidden;
  border: 1px solid var(--ds-line);
  border-radius: 14px;
  background: var(--ds-card);
  box-shadow: 0 24px 48px -36px rgba(16, 42, 82, 0.35);
}

.ds-toc-head {
  display: flex;
  align-items: center;
  justify-content: space-between;
  padding: 14px 18px;
  border-bottom: 1px solid var(--ds-line);
  font-size: 13px;
  font-weight: 600;
  color: var(--ds-ink);
}

.ds-toc-count {
  font-size: 12px;
  font-weight: 500;
  color: var(--ds-muted);
}

.ds-toc ul {
  margin: 0;
  padding: 6px;
  list-style: none;
}

.ds-toc li + li {
  border-top: 1px solid var(--ds-line-soft);
}

.ds-toc li a {
  display: flex;
  align-items: baseline;
  gap: 14px;
  padding: 10px 12px;
  border-radius: 8px;
  transition: background-color 0.15s ease;
}

.ds-toc li a:hover {
  background: var(--ds-brand-soft);
}

.ds-toc-title {
  flex: none;
  width: 5em;
  font-size: 14px;
  font-weight: 600;
  color: var(--ds-ink);
  transition: color 0.15s ease;
}

.ds-toc li a:hover .ds-toc-title {
  color: var(--ds-brand);
}

.ds-toc-desc {
  flex: 1;
  min-width: 0;
  overflow: hidden;
  font-size: 12.5px;
  color: var(--ds-muted);
  white-space: nowrap;
  text-overflow: ellipsis;
}

/* 预览区 */
.ds-showcase {
  max-width: 1120px;
  margin: 0 auto;
  padding: 72px 24px 0;
}

.ds-showcase + .ds-showcase .ds-showcase-inner {
  padding-top: 64px;
  border-top: 1px solid var(--ds-line);
}

.ds-showcase:last-child {
  padding-bottom: 96px;
}

.ds-showcase-head {
  display: flex;
  align-items: flex-end;
  justify-content: space-between;
  gap: 24px;
  margin-bottom: 28px;
}

.ds-showcase-copy h2 {
  margin: 0;
  border: 0;
  font-size: 26px;
  font-weight: 650;
  line-height: 1.4;
  color: var(--ds-ink);
}

.ds-showcase-copy p {
  max-width: 46em;
  margin: 10px 0 0;
  font-size: 15px;
  line-height: 1.75;
  color: var(--ds-muted);
}

.ds-showcase-head .ds-textlink {
  flex: none;
  margin: 0 0 4px;
}

.ds-shot {
  margin: 0;
  padding: 8px;
  border: 1px solid var(--ds-line);
  border-radius: 14px;
  background: var(--ds-card);
  box-shadow: 0 1px 2px rgba(16, 42, 82, 0.04), 0 28px 60px -36px rgba(16, 42, 82, 0.35);
}

.ds-shot img {
  display: block;
  width: 100%;
  height: auto;
  border: 1px solid var(--ds-line);
  border-radius: 8px;
}

@media (max-width: 1023px) {
  .ds-cover-inner {
    grid-template-columns: minmax(0, 1fr);
    gap: 40px;
    padding: 48px 24px 56px;
  }

  .ds-cover h1 {
    font-size: 42px;
  }

  .ds-toc {
    max-width: 560px;
  }
}

@media (max-width: 640px) {
  .ds-cover-inner {
    padding: 36px 20px 44px;
  }

  .ds-cover h1 {
    font-size: 34px;
  }

  .ds-lead {
    font-size: 15px;
  }

  .ds-toc li a {
    gap: 10px;
    padding: 10px;
  }

  .ds-toc-desc {
    display: none;
  }

  .ds-showcase {
    padding: 48px 20px 0;
  }

  .ds-showcase + .ds-showcase .ds-showcase-inner {
    padding-top: 44px;
  }

  .ds-showcase:last-child {
    padding-bottom: 64px;
  }

  .ds-showcase-head {
    flex-direction: column;
    align-items: flex-start;
    gap: 12px;
    margin-bottom: 20px;
  }

  .ds-showcase-copy h2 {
    font-size: 22px;
  }

  .ds-showcase-head .ds-textlink {
    margin: 0;
  }

  .ds-shot {
    padding: 5px;
    border-radius: 10px;
  }

  .ds-shot img {
    border-radius: 6px;
  }
}

@media (min-width: 960px) {
  .ds-cover {
    padding-top: 0;
  }
}
</style>
