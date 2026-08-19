<script setup lang="ts">
import { computed } from 'vue'
import { LoaderCircle } from '@lucide/vue'
import { useRoute, useRouter } from 'vue-router'
import { useSessionStore } from './stores/session'

const route = useRoute()
const router = useRouter()
const sessionStore = useSessionStore()
const protectedRoute = computed(() => Boolean(route.meta.requiresAuth))

/**
 * 重试管理员会话检查，并在失效时保留当前地址进入登录页。
 */
async function retrySession(): Promise<void> {
  await sessionStore.checkSession()
  if (sessionStore.status === 'unauthenticated') {
    await router.replace({
      name: 'login',
      query: { redirect: route.fullPath },
    })
  }
}
</script>

<template>
  <main
    v-if="protectedRoute && sessionStore.status === 'checking'"
    class="session-checking"
    aria-live="polite"
  >
    <LoaderCircle :size="22" />
    <span>正在检查会话</span>
  </main>
  <main
    v-else-if="protectedRoute && sessionStore.status === 'error'"
    class="session-checking"
    role="alert"
  >
    <strong>会话检查失败</strong>
    <span>{{ sessionStore.errorMessage }}</span>
    <button
      class="retry-button"
      type="button"
      data-testid="retry-session-button"
      @click="retrySession"
    >
      重试
    </button>
  </main>
  <RouterView v-else />
</template>

<style scoped>
.session-checking {
  width: 100%;
  height: 100%;
  display: grid;
  place-content: center;
  justify-items: center;
  gap: 10px;
  color: var(--color-muted);
  background: var(--color-canvas);
  font-size: 12px;
}

.session-checking svg {
  color: var(--color-accent);
  animation: spin 800ms linear infinite;
}

.retry-button {
  height: 34px;
  padding: 0 14px;
  color: #ffffff;
  background: var(--color-accent-strong);
  border: 1px solid var(--color-accent-strong);
  border-radius: 6px;
  font-size: 12px;
  font-weight: 700;
}

@keyframes spin {
  to {
    transform: rotate(360deg);
  }
}

@media (prefers-reduced-motion: reduce) {
  .session-checking svg {
    animation: none;
  }
}

</style>
