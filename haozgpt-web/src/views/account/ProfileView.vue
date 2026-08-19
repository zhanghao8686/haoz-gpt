<script setup lang="ts">
import { onMounted, ref } from 'vue'
import {
  CircleAlert,
  CircleUserRound,
  LoaderCircle,
  Save,
} from '@lucide/vue'
import { apiErrorMessage, apiRequest } from '../../api'
import { useSessionStore } from '../../stores/session'

interface AccountProfile {
  id: number
  username: string
  displayName: string
  status: 'ENABLED' | 'DISABLED'
  createdAt: string
  lastLoginAt?: string
}

const sessionStore = useSessionStore()
const profile = ref<AccountProfile>()
const displayName = ref('')
const isLoading = ref(true)
const isSaving = ref(false)
const pageError = ref('')
const successMessage = ref('')

/**
 * 查询当前管理员资料。
 */
async function loadProfile(): Promise<void> {
  isLoading.value = true
  pageError.value = ''
  try {
    profile.value = await apiRequest<AccountProfile>('/api/admin/v1/account/profile')
    displayName.value = profile.value.displayName
  } catch (error) {
    pageError.value = apiErrorMessage(error, '无法加载个人资料')
  } finally {
    isLoading.value = false
  }
}

/**
 * 保存当前管理员展示名。
 */
async function saveProfile(): Promise<void> {
  if (isSaving.value) {
    return
  }
  isSaving.value = true
  pageError.value = ''
  successMessage.value = ''
  try {
    profile.value = await apiRequest<AccountProfile>('/api/admin/v1/account/profile', {
      method: 'PUT',
      body: JSON.stringify({ displayName: displayName.value.trim() }),
    })
    displayName.value = profile.value.displayName
    sessionStore.updateDisplayName(profile.value.displayName)
    successMessage.value = '个人资料已保存'
  } catch (error) {
    pageError.value = apiErrorMessage(error, '保存个人资料失败')
  } finally {
    isSaving.value = false
  }
}

/**
 * 格式化账号时间。
 *
 * @param value ISO 时间
 * @return 本地时间文案
 */
function formatDate(value?: string): string {
  if (!value) {
    return '暂无记录'
  }
  return new Intl.DateTimeFormat('zh-CN', {
    dateStyle: 'medium',
    timeStyle: 'short',
  }).format(new Date(value))
}

onMounted(loadProfile)
</script>

<template>
  <section class="profile-page">
    <header>
      <span>PROFILE</span>
      <h1>个人信息</h1>
      <p>维护平台中展示的管理员名称。</p>
    </header>

    <div v-if="isLoading" class="profile-page__state" aria-live="polite">
      <LoaderCircle class="spin" :size="20" />
      正在加载个人资料
    </div>

    <form
      v-else-if="profile"
      class="profile-form"
      data-testid="profile-form"
      @submit.prevent="saveProfile"
    >
      <div class="profile-summary">
        <span><CircleUserRound :size="24" /></span>
        <div>
          <strong>{{ profile.displayName }}</strong>
          <small>{{ profile.username }}</small>
        </div>
        <em :class="{ 'profile-summary__disabled': profile.status === 'DISABLED' }">
          {{ profile.status === 'ENABLED' ? '正常' : '已停用' }}
        </em>
      </div>

      <div class="profile-fields">
        <label>
          <span>登录名</span>
          <input name="username" :value="profile.username" readonly />
          <small>登录名由部署管理员维护。</small>
        </label>
        <label>
          <span>展示名</span>
          <input
            v-model="displayName"
            name="displayName"
            maxlength="100"
            autocomplete="name"
            required
          />
          <small>用于平台导航和账号摘要。</small>
        </label>
        <label>
          <span>创建时间</span>
          <input :value="formatDate(profile.createdAt)" readonly />
        </label>
        <label>
          <span>最后登录</span>
          <input :value="formatDate(profile.lastLoginAt)" readonly />
        </label>
      </div>

      <p v-if="pageError" class="profile-page__error" role="alert">
        <CircleAlert :size="15" />
        {{ pageError }}
      </p>
      <p v-if="successMessage" class="profile-page__success" role="status">
        {{ successMessage }}
      </p>

      <button type="submit" :disabled="isSaving">
        <LoaderCircle v-if="isSaving" class="spin" :size="15" />
        <Save v-else :size="15" />
        {{ isSaving ? '保存中' : '保存资料' }}
      </button>
    </form>

    <p v-else class="profile-page__error" role="alert">
      <CircleAlert :size="15" />
      {{ pageError }}
    </p>
  </section>
</template>

<style scoped>
.profile-page {
  height: 100%;
  overflow: auto;
  padding: 24px 28px 44px;
  color: var(--color-ink);
}

.profile-page > header,
.profile-form {
  width: min(100%, 760px);
}

.profile-page > header > span {
  color: #748096;
  font-size: 9px;
  font-weight: 800;
}

.profile-page h1 {
  margin: 6px 0 0;
  font-size: 20px;
}

.profile-page > header p {
  margin: 7px 0 0;
  color: var(--color-muted);
  font-size: 11px;
}

.profile-form {
  margin-top: 22px;
}

.profile-summary {
  display: grid;
  grid-template-columns: 42px minmax(0, 1fr) auto;
  align-items: center;
  gap: 10px;
  padding: 15px 0;
  border-bottom: 1px solid var(--color-line);
}

.profile-summary > span {
  width: 40px;
  height: 40px;
  display: grid;
  place-items: center;
  color: #24554f;
  background: #e4f2ef;
  border-radius: 50%;
}

.profile-summary strong,
.profile-summary small {
  display: block;
}

.profile-summary strong {
  font-size: 13px;
}

.profile-summary small {
  margin-top: 3px;
  color: var(--color-muted);
  font-size: 10px;
}

.profile-summary em {
  padding: 4px 7px;
  color: #17685f;
  background: #e8f5f1;
  border-radius: 5px;
  font-size: 9px;
  font-style: normal;
  font-weight: 700;
}

.profile-summary .profile-summary__disabled {
  color: #8e2e27;
  background: #fff1ef;
}

.profile-fields {
  display: grid;
  grid-template-columns: repeat(2, minmax(0, 1fr));
  gap: 16px;
  margin-top: 20px;
}

.profile-fields label {
  display: grid;
  gap: 7px;
}

.profile-fields label > span {
  color: #4f5d71;
  font-size: 10px;
  font-weight: 700;
}

.profile-fields input {
  width: 100%;
  height: 39px;
  padding: 0 11px;
  color: var(--color-ink);
  background: #ffffff;
  border: 1px solid var(--color-line);
  border-radius: 6px;
}

.profile-fields input[readonly] {
  color: #667085;
  background: #f5f7fa;
}

.profile-fields small {
  color: var(--color-subtle);
  font-size: 9px;
}

.profile-form > button {
  min-height: 36px;
  display: inline-flex;
  align-items: center;
  justify-content: center;
  gap: 7px;
  margin-top: 20px;
  padding: 0 13px;
  color: #ffffff;
  background: var(--color-accent-strong);
  border: 1px solid var(--color-accent-strong);
  border-radius: 6px;
  font-size: 11px;
  font-weight: 700;
}

.profile-form > button:disabled {
  opacity: 0.6;
}

.profile-page__state {
  width: min(100%, 760px);
  min-height: 180px;
  display: flex;
  align-items: center;
  justify-content: center;
  gap: 8px;
  color: var(--color-muted);
  font-size: 11px;
}

.profile-page__error,
.profile-page__success {
  width: min(100%, 760px);
  display: flex;
  align-items: center;
  gap: 7px;
  margin: 16px 0 0;
  padding: 9px 10px;
  border-radius: 6px;
  font-size: 10px;
}

.profile-page__error {
  color: #8e2e27;
  background: #fff2f0;
  border: 1px solid #efc8c2;
}

.profile-page__success {
  color: #17685f;
  background: #edf8f5;
  border: 1px solid #c9e8e1;
}

@media (max-width: 680px) {
  .profile-page {
    padding: 20px 16px 36px;
  }

  .profile-fields {
    grid-template-columns: 1fr;
  }
}
</style>
