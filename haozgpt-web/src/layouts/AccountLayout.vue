<script setup lang="ts">
import { ref } from 'vue'
import {
  Activity,
  ArchiveRestore,
  CircleAlert,
  CircleUserRound,
  HardDrive,
  KeyRound,
  ListChecks,
  LoaderCircle,
  LogOut,
  PlugZap,
  ServerCog,
} from '@lucide/vue'
import { useRouter } from 'vue-router'
import { apiErrorMessage } from '../api'
import { useSessionStore } from '../stores/session'

const router = useRouter()
const sessionStore = useSessionStore()
const isLoggingOut = ref(false)
const logoutError = ref('')

/**
 * 退出当前管理员会话并返回登录页。
 */
async function logout(): Promise<void> {
  if (isLoggingOut.value) {
    return
  }
  isLoggingOut.value = true
  logoutError.value = ''
  try {
    await sessionStore.logout()
    await router.replace('/login')
  } catch (error) {
    logoutError.value = apiErrorMessage(error, '退出失败，请稍后重试')
  } finally {
    isLoggingOut.value = false
  }
}
</script>

<template>
  <section class="account-layout">
    <header class="account-layout__header">
      <span class="account-layout__avatar">
        {{
          (sessionStore.user?.displayName || sessionStore.user?.username || 'HZ')
            .slice(0, 2)
            .toUpperCase()
        }}
      </span>
      <div>
        <strong>{{ sessionStore.user?.displayName || sessionStore.user?.username }}</strong>
        <small>{{ sessionStore.user?.username }}</small>
      </div>
    </header>

    <nav class="account-layout__nav" aria-label="账号管理">
      <div class="account-layout__links">
        <RouterLink to="/account/profile" data-testid="account-nav-profile">
          <CircleUserRound :size="16" />
          个人信息
        </RouterLink>
        <RouterLink to="/account/models" data-testid="account-nav-models">
          <ServerCog :size="16" />
          模型配置
        </RouterLink>
        <RouterLink to="/account/usage" data-testid="account-nav-usage">
          <Activity :size="16" />
          使用记录
        </RouterLink>
        <RouterLink to="/account/open-platform" data-testid="account-nav-open-platform">
          <KeyRound :size="16" />
          开放平台
        </RouterLink>
        <RouterLink
          to="/account/operations/external-services"
          data-testid="account-nav-external-services"
        >
          <PlugZap :size="16" />
          外部服务
        </RouterLink>
        <RouterLink
          to="/account/operations/tasks"
          data-testid="account-nav-operation-tasks"
        >
          <ListChecks :size="16" />
          运行任务
        </RouterLink>
        <RouterLink
          to="/account/operations/storage"
          data-testid="account-nav-storage-governance"
        >
          <HardDrive :size="16" />
          存储治理
        </RouterLink>
        <RouterLink
          to="/account/operations/archive"
          data-testid="account-nav-archive-operations"
        >
          <ArchiveRestore :size="16" />
          归档恢复
        </RouterLink>
      </div>
      <div class="account-layout__nav-spacer" />
      <p v-if="logoutError" class="account-layout__error" role="alert">
        <CircleAlert :size="14" />
        {{ logoutError }}
      </p>
      <button
        type="button"
        :title="isLoggingOut ? '正在退出' : '退出登录'"
        :aria-label="isLoggingOut ? '正在退出' : '退出登录'"
        data-testid="account-logout-button"
        :disabled="isLoggingOut"
        @click="logout"
      >
        <LoaderCircle v-if="isLoggingOut" class="spin" :size="16" />
        <LogOut v-else :size="16" />
        {{ isLoggingOut ? '退出中' : '退出登录' }}
      </button>
    </nav>

    <main class="account-layout__content">
      <RouterView />
    </main>
  </section>
</template>

<style scoped>
.account-layout {
  width: 100%;
  height: 100%;
  min-width: 0;
  min-height: 0;
  display: grid;
  grid-template-columns: 204px minmax(0, 1fr);
  grid-template-rows: 64px minmax(0, 1fr);
  overflow: hidden;
  background: #f7f9fc;
}

.account-layout__header {
  grid-column: 1 / -1;
  min-width: 0;
  display: flex;
  align-items: center;
  gap: 10px;
  padding: 0 18px;
  background: #ffffff;
  border-bottom: 1px solid var(--color-line);
}

.account-layout__avatar {
  width: 36px;
  height: 36px;
  display: grid;
  flex: 0 0 auto;
  place-items: center;
  color: #24554f;
  background: #e4f2ef;
  border: 1px solid #cae4de;
  border-radius: 50%;
  font-size: 11px;
  font-weight: 800;
}

.account-layout__header strong,
.account-layout__header small {
  display: block;
}

.account-layout__header strong {
  color: var(--color-ink);
  font-size: 13px;
}

.account-layout__header small {
  margin-top: 3px;
  color: var(--color-subtle);
  font-size: 9px;
}

.account-layout__nav {
  min-height: 0;
  display: grid;
  grid-template-rows: repeat(8, 38px) minmax(12px, 1fr) auto auto;
  align-content: start;
  gap: 4px;
  padding: 14px 10px;
  background: #ffffff;
  border-right: 1px solid var(--color-line);
}

.account-layout__links {
  display: contents;
}

.account-layout__nav a,
.account-layout__nav button {
  min-width: 0;
  min-height: 38px;
  display: flex;
  align-items: center;
  gap: 8px;
  padding: 0 10px;
  border-radius: 6px;
  font-size: 10px;
  font-weight: 700;
}

.account-layout__nav a {
  color: #667085;
  text-decoration: none;
}

.account-layout__nav a.router-link-active {
  color: #255fd6;
  background: #eef3ff;
}

.account-layout__nav button {
  color: #8e2e27;
  background: #fff7f5;
  border: 1px solid #f0d4cf;
}

.account-layout__nav button:disabled {
  opacity: 0.6;
}

.account-layout__error {
  display: flex;
  align-items: flex-start;
  gap: 6px;
  margin: 0;
  padding: 8px;
  color: #8e2e27;
  background: #fff7f5;
  border-radius: 6px;
  font-size: 9px;
  line-height: 1.5;
}

.account-layout__error svg {
  flex: 0 0 auto;
  margin-top: 1px;
}

.account-layout__content {
  min-width: 0;
  min-height: 0;
  overflow: hidden;
}

@media (max-width: 760px) {
  .account-layout {
    grid-template-columns: 1fr;
    grid-template-rows: 58px auto minmax(0, 1fr);
  }

  .account-layout__header {
    grid-column: 1;
  }

  .account-layout__nav {
    grid-row: 2;
    grid-template-columns: minmax(0, 1fr) 44px;
    grid-template-rows: 38px auto;
    overflow: hidden;
    padding: 5px 8px;
    border-right: 0;
    border-bottom: 1px solid var(--color-line);
  }

  .account-layout__links {
    min-width: 0;
    display: grid;
    grid-column: 1;
    grid-row: 1;
    grid-auto-columns: minmax(72px, 1fr);
    grid-auto-flow: column;
    gap: 4px;
    overflow-x: auto;
  }

  .account-layout__nav-spacer {
    display: none;
  }

  .account-layout__error {
    grid-column: 1 / -1;
    grid-row: 2;
    margin-top: 4px;
  }

  .account-layout__nav a,
  .account-layout__nav button {
    justify-content: center;
    padding: 0 6px;
    font-size: 9px;
  }

  .account-layout__nav button {
    grid-column: 2;
    grid-row: 1;
    font-size: 0;
  }

  .account-layout__content {
    grid-row: 3;
  }
}

@media (max-width: 480px) {
  .account-layout__nav a {
    font-size: 0;
  }

  .account-layout__nav a svg {
    width: 17px;
    height: 17px;
  }
}
</style>
