<script setup>
import { computed, reactive, ref, watch } from 'vue'
import { ElMessage } from 'element-plus'
import { CronElementPlus } from '@vue-js-cron/element-plus'
import '@vue-js-cron/element-plus/dist/element-plus.css'
import * as api from './orch-api.js'
import { SCHEDULE_MODES, WEEKDAY_OPTIONS, buildCron, parseCron, nextRuns, formatRunTime } from './schedule-cron.js'

const props = defineProps({ modelValue: Boolean, taskId: [Number, String] })
const emit = defineEmits(['update:modelValue', 'saved'])

const loading = ref(false), saving = ref(false), deleting = ref(false)
const existing = ref(null)
const cronError = ref('')
const scheduleForm = reactive({ cron: '0 0 0 * * *', zone: 'Asia/Shanghai', enabled: true })
const mode = ref('daily')
const time = reactive({ hour: 0, minute: 0, second: 0 })
const weekday = ref(1)
const day = ref(1)

const HOURS = Array.from({ length: 24 }, (_, i) => i)
const MINUTES = Array.from({ length: 60 }, (_, i) => i)
const DAYS = Array.from({ length: 31 }, (_, i) => i + 1)
const pad = n => String(n).padStart(2, '0')

const generatedCron = computed(() => buildCron({ mode: mode.value, ...time, weekday: weekday.value, day: day.value, expression: scheduleForm.cron }))
watch(generatedCron, value => { if (mode.value !== 'custom') scheduleForm.cron = value })
watch(() => scheduleForm.cron, () => { cronError.value = '' })
watch(() => props.modelValue, open => { if (open) load() })

const runs = computed(() => nextRuns(scheduleForm.cron, scheduleForm.zone, 3))
const runText = computed(() => runs.value.map(d => formatRunTime(d, scheduleForm.zone)).filter(Boolean).join('、'))
const invalid = computed(() => !String(scheduleForm.cron || '').trim() || !!cronError.value || runs.value.length === 0)

async function load() {
  loading.value = true
  cronError.value = ''
  try {
    const schedule = await api.fetchSchedule(props.taskId)
    existing.value = schedule
    if (schedule) {
      scheduleForm.cron = schedule.cron
      scheduleForm.zone = schedule.zone
      scheduleForm.enabled = schedule.enabled
    } else {
      scheduleForm.cron = '0 0 0 * * *'
      scheduleForm.zone = 'Asia/Shanghai'
      scheduleForm.enabled = true
    }
    applyExpression()
  } catch (e) {
    ElMessage.error(e.message)
  } finally {
    loading.value = false
  }
}

function applyExpression() {
  const parsed = parseCron(scheduleForm.cron)
  mode.value = parsed.mode
  if (parsed.mode === 'custom') return
  time.hour = parsed.hour ?? 0
  time.minute = parsed.minute ?? 0
  time.second = parsed.second ?? 0
  weekday.value = parsed.weekday ?? 1
  day.value = parsed.day ?? 1
}

function close() { emit('update:modelValue', false) }

async function save() {
  if (saving.value) return
  if (!String(scheduleForm.cron || '').trim()) { ElMessage.warning('请配置执行频率'); return }
  if (invalid.value) { ElMessage.warning('Cron 表达式或时区无效，请检查'); return }
  saving.value = true
  try {
    existing.value = await api.saveSchedule(props.taskId, { ...scheduleForm })
    ElMessage.success('定时计划已保存')
    emit('saved')
    close()
  } catch (e) {
    ElMessage.error(e.message)
  } finally {
    saving.value = false
  }
}

async function remove() {
  if (deleting.value) return
  deleting.value = true
  try {
    await api.deleteSchedule(props.taskId)
    ElMessage.success('定时计划已删除')
    emit('saved')
    close()
  } catch (e) {
    ElMessage.error(e.message)
  } finally {
    deleting.value = false
  }
}
</script>

<template>
  <el-dialog :model-value="modelValue" title="定时计划" width="min(640px,95vw)" @update:model-value="emit('update:modelValue', $event)">
    <div v-loading="loading">
      <el-form label-position="top">
        <el-form-item label="执行频率">
          <el-radio-group v-model="mode" class="schedule-modes">
            <el-radio-button v-for="m in SCHEDULE_MODES" :key="m.value" :value="m.value">{{ m.label }}</el-radio-button>
          </el-radio-group>
        </el-form-item>

        <template v-if="mode !== 'custom'">
          <el-form-item v-if="mode === 'weekly'" label="星期">
            <el-select v-model="weekday" style="width:140px">
              <el-option v-for="w in WEEKDAY_OPTIONS" :key="w.value" :label="w.label" :value="w.value" />
            </el-select>
          </el-form-item>
          <el-form-item v-if="mode === 'monthly'" label="日期">
            <el-select v-model="day" style="width:140px">
              <el-option v-for="d in DAYS" :key="d" :label="d + ' 日'" :value="d" />
            </el-select>
          </el-form-item>
          <el-form-item v-if="mode !== 'hourly'" label="执行时间">
            <div class="schedule-time">
              <el-select v-model="time.hour" class="time-select" aria-label="小时">
                <el-option v-for="h in HOURS" :key="h" :label="pad(h) + ' 时'" :value="h" />
              </el-select>
              <el-select v-model="time.minute" class="time-select" aria-label="分钟">
                <el-option v-for="m in MINUTES" :key="m" :label="pad(m) + ' 分'" :value="m" />
              </el-select>
              <el-select v-model="time.second" class="time-select" aria-label="秒">
                <el-option v-for="s in MINUTES" :key="s" :label="pad(s) + ' 秒'" :value="s" />
              </el-select>
            </div>
          </el-form-item>
        </template>

        <el-form-item v-else label="自定义 Cron（Spring 6 字段：秒 分 时 日 月 周）">
          <div class="schedule-cron-editor">
            <CronElementPlus v-model="scheduleForm.cron" format="spring" locale="zh" :clearable="false"
                             :button-props="{ size: 'small' }" @error="cronError = $event?.code || 'invalid'" />
          </div>
          <div class="schedule-hint">支持指定值、范围、间隔；保存时由服务端再次校验。</div>
        </el-form-item>

        <div class="schedule-preview" :class="{ 'is-invalid': invalid }">
          <div class="preview-row"><span class="preview-label">表达式</span><code>{{ scheduleForm.cron || '—' }}</code></div>
          <div v-if="!invalid" class="preview-row"><span class="preview-label">下次执行</span><span>{{ runText }}</span></div>
          <div v-else class="preview-row"><span class="preview-label">提示</span><span>Cron 表达式或时区无效，请检查</span></div>
        </div>

        <el-form-item label="时区"><el-input v-model="scheduleForm.zone" placeholder="Asia/Shanghai" /></el-form-item>
        <el-form-item label="启用"><el-switch v-model="scheduleForm.enabled" /></el-form-item>
      </el-form>
      <el-alert type="info" :closable="false" show-icon title="定时运行固定使用已发布版本；错过的触发不补跑。" />
    </div>
    <template #footer>
      <el-button v-if="existing" type="danger" link :loading="deleting" @click="remove">删除计划</el-button>
      <el-button @click="close">取消</el-button>
      <el-button type="primary" :loading="saving" @click="save">保存</el-button>
    </template>
  </el-dialog>
</template>

<style scoped>
.schedule-modes{display:flex;flex-wrap:wrap;gap:6px}
.schedule-modes :deep(.el-radio-button){margin:0}
.schedule-modes :deep(.el-radio-button__inner){border-left:1px solid var(--el-border-color);border-radius:4px}
.schedule-time{display:flex;gap:8px;align-items:center;flex-wrap:wrap}
.time-select{width:96px}
.schedule-cron-editor{width:100%;background:#fbfcfe;border:1px solid var(--el-border-color-lighter);border-radius:6px;padding:10px 12px;line-height:2.2}
.schedule-cron-editor :deep(.vcron-el-spacer){display:inline-block}
.schedule-hint{margin-top:6px;color:#8a94a6;font-size:12px;line-height:1.6}
.schedule-preview{background:#f7f9fc;border:1px dashed #d9e2ec;border-radius:6px;padding:9px 12px;margin:2px 0 16px;font-size:12px;line-height:1.9;color:#5a6b82}
.schedule-preview.is-invalid{border-color:#f3c6c6;background:#fef7f7;color:#c45656}
.preview-row{display:flex;gap:10px;align-items:flex-start}
.preview-label{flex:0 0 60px;color:#8a94a6}
.schedule-preview code{background:#eef3f9;border-radius:3px;padding:1px 5px;color:#3d6ea8;font-family:Consolas,monospace;word-break:break-all}
@media (max-width:520px){.schedule-time{gap:6px}.time-select{width:calc(33.33% - 4px)}}
</style>
