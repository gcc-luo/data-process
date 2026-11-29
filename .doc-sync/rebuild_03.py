#!/usr/bin/env python3
"""Rebuild 03-详细设计说明书.md with restructured module chapters."""

import re

BASE = '/Users/gengcc/Documents/project/data_process'
ORIG = f'{BASE}/docs/delivery/03-详细设计说明书.md'
TMP = f'{BASE}/.doc-sync/tmp'

with open(ORIG, 'r', encoding='utf-8') as f:
    orig = f.read()


# ── helpers ──────────────────────────────────────────────────────────

def read_file(path):
    with open(path, 'r', encoding='utf-8') as f:
        return f.read()


def extract_section(text, sec_num):
    """Extract '### 3.{sec_num} ...' up to next ### heading."""
    pat = rf'^### 3\.{sec_num} .+'
    m = re.search(pat, text, re.MULTILINE)
    if not m:
        raise ValueError(f'Section 3.{sec_num} not found')
    start = m.start()
    rest = text[m.end():]
    nm = re.search(r'^### \d', rest, re.MULTILINE)
    end = m.end() + nm.start() if nm else len(text)
    return text[start:end]


def extract_h2_section(text, sec_num):
    """Extract '## {sec_num}. ...' up to next ## heading."""
    pat = rf'^## {sec_num}\. .+'
    m = re.search(pat, text, re.MULTILINE)
    if not m:
        raise ValueError(f'§{sec_num} not found')
    start = m.start()
    rest = text[m.end():]
    nm = re.search(r'^## \d', rest, re.MULTILINE)
    end = m.end() + nm.start() if nm else len(text)
    return text[start:end]


def renumber(content, old, new):
    """Replace 3.{old} → n in headings and sub-section numbers.
    new: int → '3.{new}', str → used directly."""
    o = f'3.{old}'
    n = f'3.{new}' if isinstance(new, int) else str(new)
    content = re.sub(
        rf'(### ){re.escape(o)}( )',
        lambda m: f'{m.group(1)}{n}{m.group(2)}', content)
    content = re.sub(
        rf'{re.escape(o)}\.([1-9])',
        lambda m: f'{n}.{m.group(1)}', content)
    return content


def renumber_ch(content, old, ch):
    """Replace 3.{old} → {ch}.{old} for chapter-scoped renumbering."""
    o = f'3.{old}'
    content = re.sub(
        rf'(### ){re.escape(o)}( )',
        lambda m: f'### {ch}.{old}{m.group(2)}', content)
    content = re.sub(
        rf'{re.escape(o)}\.([1-9])',
        lambda m: f'{ch}.{old}.{m.group(1)}', content)
    return content


def demote_headings(content):
    """Demote all ATX headings by one level."""
    def _demote(m):
        h = m.group(1)
        sp = m.group(2)
        if len(h) >= 6:
            return m.group(0)
        return '#' + h + sp
    return re.sub(r'^(#{1,6})( )', _demote, content, flags=re.MULTILINE)


# ── extract original sections ────────────────────────────────────────

sec_orig = {}
for n in [2, 3, 4, 5, 7, 8, 9, 10, 11, 12, 13, 14, 15, 16, 17, 18, 19, 20]:
    sec_orig[n] = extract_section(orig, n)

# §3.6 full (includes 补充设计 + 任务执行与监控设计)
sec_orig[6] = extract_section(orig, 6)

# Extract task monitoring part from §3.6 (from ##### 3.6.1 onwards)
task_mon_match = re.search(r'##### 3\.6\.1', sec_orig[6])
if not task_mon_match:
    raise ValueError('Cannot find 任务执行与监控设计 in §3.6')
task_mon_content = sec_orig[6][task_mon_match.start():]

# §4, §5, §6
sec4_orig = extract_h2_section(orig, 4)
sec5_orig = extract_h2_section(orig, 5)
sec6_orig = extract_h2_section(orig, 6)


# ── process temp files ───────────────────────────────────────────────

# Most temp files already use ### (h3) for main heading → correct level
# func-service-report.md uses ## (h2) → needs demotion

# func-asset-source.md → §3.2
fas = read_file(f'{TMP}/func-asset-source.md')
fas = renumber(fas, 'X', 2)

# func-dict.md → §3.4
fd = read_file(f'{TMP}/func-dict.md')
fd = renumber(fd, 'X', 4)

# func-object.md → §3.7
fo = read_file(f'{TMP}/func-object.md')
fo = renumber(fo, 'X', 7)

# func-query.md → §4.2
fq = read_file(f'{TMP}/func-query.md')
fq = renumber_ch(fq, 'X', 4)

# func-service-report.md → split into §6.2 and §6.3
fsr = read_file(f'{TMP}/func-service-report.md')
fsr = demote_headings(fsr)  # ## → ###, ### → ####
# Split at ### 3.Y
split_match = re.search(r'^### 3\.Y .+', fsr, re.MULTILINE)
if not split_match:
    raise ValueError('Cannot find FUNC-REPORT split point')
svc_part = fsr[:split_match.start()]
rpt_part = fsr[split_match.start():]
# Renumber: 3.X → 6.2, 3.Y → 6.3
svc_part = re.sub(r'(### )3\.X( )', lambda m: '### 6.2' + m.group(2), svc_part)
svc_part = re.sub(r'3\.X\.([1-9])', lambda m: f'6.2.{m.group(1)}', svc_part)
rpt_part = re.sub(r'(### )3\.Y( )', lambda m: '### 6.3' + m.group(2), rpt_part)
rpt_part = re.sub(r'3\.Y\.([1-9])', lambda m: f'6.3.{m.group(1)}', rpt_part)

# func-security.md → §7.3
fsec = read_file(f'{TMP}/func-security.md')
fsec = re.sub(r'### 3\.X (.+)', r'### 7.3 \1', fsec, count=1)
fsec = fsec.replace('### 7.3 用户、角色与审计管理（FUNC-SECURITY）', '### 7.3 FUNC-SECURITY')
fsec = re.sub(r'3\.X\.([1-9])', lambda m: f'7.3.{m.group(1)}', fsec)


# ── renumber original sections to new positions ──────────────────────

# §3 MOD-ASSET: renumber from 3.{old} to 3.{new}
s3_3  = renumber(sec_orig[12], 12, 3)    # 3.12 → 3.3
s3_5  = renumber(sec_orig[9],  9,  5)    # 3.9  → 3.5
s3_6  = renumber(sec_orig[11], 11, 6)    # 3.11 → 3.6
s3_8  = renumber(sec_orig[7],  7,  8)    # 3.7  → 3.8
s3_9  = renumber(sec_orig[20], 20, 9)    # 3.20 → 3.9
s3_10 = renumber(sec_orig[8],  8,  10)   # 3.8  → 3.10
s3_11 = renumber(sec_orig[2],  2,  11)   # 3.2  → 3.11
s3_12 = renumber(sec_orig[3],  3,  12)   # 3.3  → 3.12
s3_13 = renumber(sec_orig[10], 10, 13)   # 3.10 → 3.13

# §4 MOD-QUERY
s4_3 = renumber_ch(sec_orig[13], 13, 4)  # 3.13 → 4.3
s4_4 = renumber_ch(sec_orig[19], 19, 4)  # 3.19 → 4.4

# §5 MOD-TASK
s5_2 = renumber_ch(sec_orig[4],  4,  5)  # 3.4  → 5.2
s5_3 = renumber_ch(sec_orig[5],  5,  5)  # 3.5  → 5.3
s5_3 = s5_3.replace('第 3.6 节', '第 5.6 节')  # fix cross-ref
s5_4 = renumber_ch(sec_orig[16], 16, 5)  # 3.16 → 5.4
s5_5 = renumber_ch(sec_orig[17], 17, 5)  # 3.17 → 5.5

# §5.6 任务执行与监控设计 (from orig §3.6)
s5_6 = '### 5.6 任务执行与监控设计细节\n\n'
# Demote sub-headings: ##### 3.6.N → #### 5.6.N, ###### 3.6.3.N → ##### 5.6.3.N
task_demoted = re.sub(r'#{5} 3\.6\.(\d)',    lambda m: f'#### 5.6.{m.group(1)}', task_mon_content)
task_demoted = re.sub(r'#{6} 3\.6\.3\.(\d)', lambda m: f'##### 5.6.3.{m.group(1)}', task_demoted)
s5_6 += task_demoted

# §6 MOD-SERVICE
s6_4 = renumber(sec_orig[14], 14, '6.4')   # 3.14 → 6.4
s6_5 = renumber(sec_orig[15], 15, '6.5')   # 3.15 → 6.5

# §7 MOD-SEC
s7_2 = renumber(sec_orig[18], 18, '7.2')   # 3.18 → 7.2
s7_2 = s7_2.replace('第 3.14 节', '第 6.4 节')  # fix cross-ref

# §8, §9, §10
s8  = re.sub(r'(## )4( )',       lambda m: '## 8' + m.group(2), sec4_orig)
s8  = re.sub(r'(### )4\.(\d)',   lambda m: f'### 8.{m.group(2)}', s8)
s9  = re.sub(r'(## )5( )',       lambda m: '## 9' + m.group(2), sec5_orig)
s9  = re.sub(r'(### )5\.(\d)',   lambda m: f'### 9.{m.group(2)}', s9)
s10 = re.sub(r'(## )6( )',       lambda m: '## 10' + m.group(2), sec6_orig)
s10 = re.sub(r'(### )6\.(\d)',   lambda m: f'### 10.{m.group(2)}', s10)


# ── build output ─────────────────────────────────────────────────────

def section(text):
    return text.rstrip() + '\n\n'

parts = []

# Header
parts.append("""# 数据治理平台 — 详细设计说明书

| 文档属性 | 内容 |
|---|---|
| 文档编号 | DOC-03 |
| 文档版本 | 0.9（草稿） |
| 对应系统版本 | 0.1.0-SNAPSHOT |
| 源码基线 | fb41721778aa17cb7c9b949f9cb3787c9902312d，含未提交工作区更改 |
| 适用环境 | 当前仓库静态分析；实际部署环境另行确认 |
| 文档状态 | 草稿，待审核 |
| 编制日期 | 2026-11-26 |
| 更新日期 | 2026-11-27 |
| 编制 / 审核 / 批准 | 待确认 / 待审核 / 待批准 |

## 修订记录

| 版本 | 日期 | 修订内容 | 影响范围 | 修订人 |
|---|---|---|---|---|
| 0.1 | 2026-11-26 | 根据当前源码快照形成草稿 | 待核对 | 待确认 |
| 0.2 | 2026-11-26 | 扩充模块流程与设计约束 | 待核对 | 待确认 |
| 0.3 | 2026-11-26 | 将任务执行与监控整合为核心模块详细设计 | 待核对 | 待确认 |
| 0.4 | 2026-11-26 | 补充试运行边界与两层重试计数 | 待核对 | 待确认 |
| 0.5 | 2026-11-26 | 按交付模板调整章节结构 | 待核对 | 待确认 |
| 0.6 | 2026-11-27 | 补充功能清单、公共处理及后台任务，并更新验证结果 | 第 1、2、4—6 章 | 待确认 |
| 0.7 | 2026-11-27 | 重排核心功能结构，补充对象登记及主数据新增设计和任务运行图 | 相关章节 | 待确认 |
| 0.8 | 2026-11-27 | 补充数据源、查询、服务、工作流补跑、增量同步及字典和主数据设计 | 相关章节 | 待确认 |
| 0.9 | 2026-11-27 | 按模板拆分模块章节，补全缺失功能详细设计，移除补充设计 | 第 3—10 章 | 待确认 |
""")

# §1
parts.append("""## 1. 设计范围与组织方式

本文基于当前源码及未提交工作区分析数据资产、主数据、处理任务、查询、安全与应用模块。功能编号与系统概述对应；接口契约见第 05 册，数据结构见第 04 册。核心任务从草稿发布到执行监控的调用链保留在本册正文。当前仅部分功能按模板逐项展开，不能将概要段落视为全量详细设计。
""")

# §2
parts.append("""## 2. 模块及功能清单

| 模块编号 | 模块名称 | 功能编号 | 功能名称 | 实现状态 |
|---|---|---|---|---|
| MOD-ASSET | 数据资产 | FUNC-ASSET-SOURCE | 数据源与驱动 | 源码实现；详细结构待补全 |
| MOD-ASSET | 数据资产 | FUNC-ASSET-SOURCE-CREATE | 数据源连接登记 | 已展开功能设计；目标环境连接验证待补 |
| MOD-ASSET | 数据资产 | FUNC-DICT | 数据字典 | 源码实现；详细结构待补全 |
| MOD-ASSET | 数据资产 | FUNC-DICT-ENTRY | 数据字典条目维护 | 已展开功能设计；测试映射待补 |
| MOD-ASSET | 数据资产 | FUNC-DICT-IMPORT | 数据字典批量导入 | 已展开功能设计；目标环境验证待补 |
| MOD-ASSET | 数据资产 | FUNC-OBJECT | 数据对象 | 源码实现，工作区含未提交更改；详细结构待补全 |
| MOD-ASSET | 数据资产 | FUNC-OBJECT-REGISTER | 物理对象批量登记 | 已展开功能设计；测试与目标环境验证待映射 |
| MOD-ASSET | 数据资产 | FUNC-OBJECT-SCHEMA | 数据对象结构预览与发布 | 已展开状态和跨库边界；真实数据库 DDL 待验 |
| MOD-ASSET | 主数据 | FUNC-MD-CREATE | 主数据记录新增 | 已展开功能设计；专用自动测试及目标环境验证待补 |
| MOD-ASSET | 主数据 | FUNC-MD-READ | 主数据记录查询 | 已有功能说明，规则与验证仍需逐项完善 |
| MOD-ASSET | 主数据 | FUNC-MD-UPDATE | 主数据记录修改 | 已有功能说明，规则与验证仍需逐项完善 |
| MOD-ASSET | 主数据 | FUNC-MD-DELETE | 主数据记录删除 | 已展开功能设计；专用测试及目标环境验证待补 |
| MOD-TASK | 数据处理 | FUNC-TASK-PUBLISH | 草稿校验与发布 | 已展开核心流程；H2 自动测试部分覆盖 |
| MOD-TASK | 数据处理 | FUNC-TASK-RUN | 任务运行与监控 | 已展开端到端流程；目标环境待验证 |
| MOD-TASK | 工作流调度 | FUNC-WORKFLOW-BACKFILL | 工作流按日期补跑 | 已展开创建与派发边界；任务类型兼容性待验证 |
| MOD-TASK | 数据处理 | FUNC-REALTIME-POLL | 增量同步轮询 | 已展开游标、目标提交与平台状态边界；目标环境待验 |
| MOD-QUERY | 数据查询 | FUNC-QUERY | 数据集策略查询 | 源码实现；详细结构待补全 |
| MOD-QUERY | 数据查询 | FUNC-QUERY-PREVIEW | 数据集明细查询 | 已展开授权范围和字段脱敏设计；目标环境待验 |
| MOD-QUERY | 数据查询 | FUNC-QUERY-ANALYSIS | 数据集分组聚合查询 | 已展开参数与明文权限规则；目标环境待验 |
| MOD-SERVICE | 数据应用 | FUNC-SERVICE / FUNC-REPORT | 数据服务与报表 | 源码实现；详细结构待补全 |
| MOD-SERVICE | 数据应用 | FUNC-SERVICE-CALL | 数据服务外部调用 | 已展开令牌、授权、限流和调用记录；目标环境待验 |
| MOD-SERVICE | 数据应用 | FUNC-REPORT-RUN | 报表执行 | 已展开运行时重新授权与查询流程；目标环境待验 |
| MOD-SEC | 系统管理 | FUNC-SECURITY-SESSION | 会话登录与权限刷新 | 已展开认证、防护和会话失效；目标环境待验 |
| MOD-SEC | 系统管理 | FUNC-SECURITY | 用户、角色与审计 | 源码实现；详细结构待补全 |
""")

# §3 MOD-ASSET
parts.append("""## 3. 数据资产模块详细设计（MOD-ASSET）

### 3.1 模块概述

| 项目 | 内容 |
|---|---|
| 模块编号 | MOD-ASSET |
| 模块职责 | 管理数据源、对象、字典及主数据记录。 |
| 业务边界 | 数据源连接配置及加密凭据保存于平台库；主数据操作作用于已登记对象关联的业务库。 |
| 依赖模块 | 身份与权限。 |
| 关联页面 | 数据源、数据对象、数据字典、主数据。 |

""")
parts.append(section(fas))   # 3.2 FUNC-ASSET-SOURCE
parts.append(section(s3_3))  # 3.3 FUNC-ASSET-SOURCE-CREATE
parts.append(section(fd))    # 3.4 FUNC-DICT
parts.append(section(s3_5))  # 3.5 FUNC-DICT-ENTRY
parts.append(section(s3_6))  # 3.6 FUNC-DICT-IMPORT
parts.append(section(fo))    # 3.7 FUNC-OBJECT
parts.append(section(s3_8))  # 3.8 FUNC-OBJECT-REGISTER
parts.append(section(s3_9))  # 3.9 FUNC-OBJECT-SCHEMA
parts.append(section(s3_10)) # 3.10 FUNC-MD-CREATE
parts.append(section(s3_11)) # 3.11 FUNC-MD-READ
parts.append(section(s3_12)) # 3.12 FUNC-MD-UPDATE
parts.append(section(s3_13)) # 3.13 FUNC-MD-DELETE

# §4 MOD-QUERY
parts.append("""## 4. 数据查询模块详细设计（MOD-QUERY）

### 4.1 模块概述

| 项目 | 内容 |
|---|---|
| 模块编号 | MOD-QUERY |
| 模块职责 | 数据集访问和行列策略。 |
| 业务边界 | 查询使用限定字段和操作符、参数绑定以及分页；策略解析使用只读一致性快照。 |
| 依赖模块 | 数据资产。 |
| 关联页面 | 数据查询、报表。 |

""")
parts.append(section(fq))    # 4.2 FUNC-QUERY
parts.append(section(s4_3))  # 4.3 FUNC-QUERY-PREVIEW
parts.append(section(s4_4))  # 4.4 FUNC-QUERY-ANALYSIS

# §5 MOD-TASK
parts.append("""## 5. 处理任务模块详细设计（MOD-TASK）

### 5.1 模块概述

| 项目 | 内容 |
|---|---|
| 模块编号 | MOD-TASK |
| 模块职责 | 草稿、发布、调度、执行及监控。 |
| 业务边界 | 任务执行通过配置的数据源及组件访问外部系统；平台库与业务库不保证全局原子性。 |
| 依赖模块 | 数据资产。 |
| 关联页面 | 处理任务、编排画布、运行监控。 |

""")
parts.append(section(s5_2))  # 5.2 FUNC-TASK-PUBLISH
parts.append(section(s5_3))  # 5.3 FUNC-TASK-RUN
parts.append(section(s5_4))  # 5.4 FUNC-WORKFLOW-BACKFILL
parts.append(section(s5_5))  # 5.5 FUNC-REALTIME-POLL
parts.append(section(s5_6))  # 5.6 任务执行与监控设计细节

# §6 MOD-SERVICE
parts.append("""## 6. 数据应用模块详细设计（MOD-SERVICE）

### 6.1 模块概述

| 项目 | 内容 |
|---|---|
| 模块编号 | MOD-SERVICE |
| 模块职责 | 已授权数据访问及展示。 |
| 业务边界 | 数据服务使用独立令牌认证；报表运行时重新解析数据集策略。 |
| 依赖模块 | 数据查询。 |
| 关联页面 | 数据服务、报表。 |

""")
parts.append(section(svc_part))  # 6.2 FUNC-SERVICE
parts.append(section(rpt_part))  # 6.3 FUNC-REPORT
parts.append(section(s6_4))      # 6.4 FUNC-SERVICE-CALL
parts.append(section(s6_5))      # 6.5 FUNC-REPORT-RUN

# §7 MOD-SEC
parts.append("""## 7. 系统管理模块详细设计（MOD-SEC）

### 7.1 模块概述

| 项目 | 内容 |
|---|---|
| 模块编号 | MOD-SEC |
| 模块职责 | 账号、会话、权限、组织及审计。 |
| 业务边界 | 会话认证和功能权限控制管理端访问；主数据使用独立授权。 |
| 依赖模块 | 平台元数据库。 |
| 关联页面 | 用户管理、组织、在线会话。 |

""")
parts.append(section(s7_2))  # 7.2 FUNC-SECURITY-SESSION
parts.append(section(fsec))  # 7.3 FUNC-SECURITY

# §8, §9, §10
parts.append(section(s8))
parts.append(section(s9))
parts.append(section(s10))

# ── write output ─────────────────────────────────────────────────────

output = ''.join(parts)
output = re.sub(r'\n{4,}', '\n\n\n', output)

with open(ORIG, 'w', encoding='utf-8') as f:
    f.write(output)

print(f'Written {len(output)} chars, {output.count(chr(10))} lines')

# ── verification ─────────────────────────────────────────────────────
checks = [
    ('## 3. 数据资产模块详细设计', True),
    ('### 3.1 模块概述', True),
    ('### 3.2 数据源与驱动', True),
    ('### 3.3 数据源连接登记', True),
    ('### 3.4 数据字典目录管理', True),
    ('### 3.13 主数据记录删除', True),
    ('## 4. 数据查询模块详细设计', True),
    ('### 4.2 数据集策略查询总览', True),
    ('### 4.3 数据集明细查询', True),
    ('## 5. 处理任务模块详细设计', True),
    ('### 5.6 任务执行与监控设计细节', True),
    ('## 6. 数据应用模块详细设计', True),
    ('### 6.2 数据服务管理', True),
    ('### 6.3 报表配置管理', True),
    ('## 7. 系统管理模块详细设计', True),
    ('### 7.3 FUNC-SECURITY', True),
    ('## 8. 公共组件与共性处理逻辑', True),
    ('## 9. 后台任务、事件与异步流程', True),
    ('## 10. 验证范围与待确认事项', True),
]
print('\n── heading checks ──')
for text, expected in checks:
    found = text in output
    ok = '✓' if found == expected else '✗'
    print(f'  {ok} {"present" if found else "absent"}: {text}')

# Check no remaining old patterns
print('\n── stale reference checks ──')
stale = re.findall(r'^### 3\.X ', output, re.MULTILINE)
print(f'  {"✗" if stale else "✓"} 3.X headings: {len(stale)}')
stale_y = re.findall(r'^### 3\.Y ', output, re.MULTILINE)
print(f'  {"✗" if stale_y else "✓"} 3.Y headings: {len(stale_y)}')
# Check old section numbers don't appear as headings
for old in [12, 13, 14, 15, 16, 17, 18, 19, 20]:
    matches = re.findall(rf'^###? 3\.{old}[. ]', output, re.MULTILINE)
    if matches:
        print(f'  ✗ Found {len(matches)} remaining 3.{old} headings')

# Check cross-refs
if '第 3.14 节' in output:
    print('  ✗ Old cross-ref "第 3.14 节" still present')
else:
    print('  ✓ No stale "第 3.14 节" cross-ref')
if '第 3.6 节' in output:
    print('  ✗ Old cross-ref "第 3.6 节" still present')
else:
    print('  ✓ No stale "第 3.6 节" cross-ref')
