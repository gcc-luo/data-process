<script setup>
import { computed, reactive, ref, watch } from 'vue'
import { ElMessage, ElMessageBox } from 'element-plus'
import { biShareApi } from './bi-share-api.js'

const props = defineProps({
  modelValue: Boolean,
  resourceType: { type: String, required: true },
  resourceId: { type: Number, required: true },
  resourceName: { type: String, default: '' },
  published: Boolean,
})
const emit = defineEmits(['update:modelValue', 'updated'])

const visible = computed({
  get: () => props.modelValue,
  set: value => emit('update:modelValue', value),
})

const loading = ref(false)
const saving = ref(false)
const shareData = ref(null)
const form = reactive({
  enabled: true,
  passwordMode: 'none',
  password: '',
  expiryPreset: 'forever',
  customExpiresAt: null,
})

const shareUrl = computed(() => {
  if (!shareData.value?.token) return ''
  return `${window.location.origin}/?share=${encodeURIComponent(shareData.value.token)}`
})

function detectPreset(expiresAt) {
  if (!expiresAt) return 'forever'
  return 'custom'
}

async function loadShare() {
  if (!props.resourceId) return
  loading.value = true
  try {
    const res = await biShareApi.getShare(props.resourceType, props.resourceId)
    if (res && res.token) {
      shareData.value = res
      form.enabled = Boolean(res.enabled)
      form.passwordMode = res.hasPassword ? 'password' : 'none'
      form.password = ''
      form.expiryPreset = detectPreset(res.expiresAt)
      form.customExpiresAt = res.expiresAt || null
    } else {
      shareData.value = null
      form.enabled = true
      form.passwordMode = 'none'
      form.password = ''
      form.expiryPreset = 'forever'
      form.customExpiresAt = null
    }
  } catch (error) {
    ElMessage.error(error?.message || '读取分享配置失败')
  } finally {
    loading.value = false
  }
}

watch(() => [props.modelValue, props.resourceId], ([open]) => {
  if (open) loadShare()
})

function resolveExpiresAt() {
  const now = Date.now()
  if (form.expiryPreset === '1d') return new Date(now + 24 * 3600 * 1000).toISOString()
  if (form.expiryPreset === '7d') return new Date(now + 7 * 24 * 3600 * 1000).toISOString()
  if (form.expiryPreset === '30d') return new Date(now + 30 * 24 * 3600 * 1000).toISOString()
  if (form.expiryPreset === 'custom') return form.customExpiresAt || null
  return null
}

async function save(regenerateToken = false) {
  if (form.passwordMode === 'password' && !shareData.value?.hasPassword && !form.password.trim()) {
    ElMessage.warning('请设置访问密码')
    return
  }
  saving.value = true
  try {
    const payload = {
      enabled: form.enabled,
      password: form.passwordMode === 'password' && form.password.trim() ? form.password.trim() : null,
      clearPassword: form.passwordMode === 'none',
      expiresAt: resolveExpiresAt(),
      regenerateToken,
    }
    const saved = await biShareApi.saveShare(props.resourceType, props.resourceId, payload)
    shareData.value = saved
    form.password = ''
    form.expiryPreset = detectPreset(saved.expiresAt)
    form.customExpiresAt = saved.expiresAt || null
    ElMessage.success(regenerateToken ? '已重置分享链接' : '分享设置已保存')
    emit('updated', saved)
  } catch (error) {
    ElMessage.error(error?.message || '保存分享设置失败')
  } finally {
    saving.value = false
  }
}

async function confirmRegenerate() {
  try {
    await ElMessageBox.confirm('重置后原分享链接将立即失效，已分发的用户需使用新链接。', '重置分享链接', {
      type: 'warning', confirmButtonText: '确定重置', cancelButtonText: '取消',
    })
  } catch { return }
  await save(true)
}

async function copyLink() {
  if (!shareUrl.value) return
  try {
    await navigator.clipboard.writeText(shareUrl.value)
    ElMessage.success('已复制分享链接')
  } catch {
    ElMessage.warning('请手动复制输入框中的链接')
  }
}

function openPreview() {
  if (!shareUrl.value) return
  window.open(shareUrl.value, '_blank', 'noopener')
}
</script>

<template>
  <el-dialog v-model="visible" :title="`公开分享 · ${resourceName || ''}`" width="560px" destroy-on-close>
    <div v-loading="loading" class="share-body">
      <el-alert v-if="!published" type="warning" :closable="false" show-icon class="share-alert"
        title="当前资源尚未发布（或已撤回），外部免登录链接仅在“已发布”状态下可访问。" />

      <el-form label-width="100px" size="small">
        <el-form-item label="公开分享">
          <el-switch v-model="form.enabled" />
        </el-form-item>

        <el-form-item v-if="shareData?.token" label="分享链接">
          <div class="link-row">
            <el-input :model-value="shareUrl" readonly />
            <el-button @click="copyLink">复制</el-button>
            <el-button @click="openPreview">打开</el-button>
          </div>
          <div class="link-sub">
            <el-button link type="primary" size="small" :disabled="saving" @click="confirmRegenerate">重置链接 Token</el-button>
          </div>
        </el-form-item>

        <el-form-item label="访问控制">
          <el-radio-group v-model="form.passwordMode">
            <el-radio value="none">公开免密</el-radio>
            <el-radio value="password">密码验证</el-radio>
          </el-radio-group>
        </el-form-item>

        <el-form-item v-if="form.passwordMode === 'password'" label="访问密码">
          <el-input v-model="form.password" type="password" show-password maxlength="64"
            :placeholder="shareData?.hasPassword ? '已设置密码，留空则保持原密码不变' : '请输入 4–64 位访问密码'" />
        </el-form-item>

        <el-form-item label="有效期">
          <el-select v-model="form.expiryPreset" style="width: 100%">
            <el-option label="永久有效" value="forever" />
            <el-option label="1 天后过期" value="1d" />
            <el-option label="7 天后过期" value="7d" />
            <el-option label="30 天后过期" value="30d" />
            <el-option label="自定义时间" value="custom" />
          </el-select>
        </el-form-item>

        <el-form-item v-if="form.expiryPreset === 'custom'" label="截止时间">
          <el-date-picker v-model="form.customExpiresAt" type="datetime" value-format="YYYY-MM-DDTHH:mm:ss[Z]"
            placeholder="选择过期时间 (UTC)" style="width: 100%" />
        </el-form-item>
      </el-form>
    </div>

    <template #footer>
      <el-button @click="visible = false">关闭</el-button>
      <el-button type="primary" :loading="saving" @click="save(false)">
        {{ shareData?.token ? '保存设置' : '生成分享链接' }}
      </el-button>
    </template>
  </el-dialog>
</template>

<style scoped>
.share-body { display: flex; flex-direction: column; gap: 12px; }
.share-alert { margin-bottom: 4px; }
.link-row { display: flex; width: 100%; gap: 6px; }
.link-sub { margin-top: 4px; }
</style>
