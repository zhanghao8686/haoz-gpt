<script setup lang="ts">
import { ref } from 'vue'
import { KeyRound, LoaderCircle, LogIn } from '@lucide/vue'
import { useRoute, useRouter } from 'vue-router'
import { apiErrorMessage } from '../../api'
import { loginRedirect } from '../../router'
import { useSessionStore } from '../../stores/session'

const sessionStore = useSessionStore()
const route = useRoute()
const router = useRouter()
const username = ref('')
const password = ref('')
const errorMessage = ref('')
const isSubmitting = ref(false)

/**
 * 提交管理员登录，并在失败后清除密码。
 */
async function submitLogin(): Promise<void> {
  errorMessage.value = ''
  isSubmitting.value = true

  try {
    await sessionStore.login(username.value.trim(), password.value)
    await router.replace(loginRedirect(router, route.query.redirect))
  } catch (error) {
    errorMessage.value = apiErrorMessage(error, '登录请求失败，请稍后重试')
    password.value = ''
  } finally {
    isSubmitting.value = false
  }
}
</script>

<template>
  <main class="login-shell">
    <section class="login-panel" aria-labelledby="login-title">
      <div class="login-brand">
        <span class="login-brand__mark">
          <KeyRound :size="20" />
        </span>
        <div>
          <strong>HaozGPT</strong>
          <span>管理工作台</span>
        </div>
      </div>

      <header class="login-heading">
        <h1 id="login-title">登录 HaozGPT</h1>
        <p>使用部署时初始化的管理员账号。</p>
      </header>

      <form class="login-form" @submit.prevent="submitLogin">
        <label class="form-field">
          <span>用户名</span>
          <input
            v-model="username"
            name="username"
            autocomplete="username"
            required
            autofocus
          />
        </label>

        <label class="form-field">
          <span>密码</span>
          <input
            v-model="password"
            name="password"
            type="password"
            autocomplete="current-password"
            required
          />
        </label>

        <p v-if="errorMessage" class="form-error" role="alert">{{ errorMessage }}</p>

        <button class="login-button" type="submit" :disabled="isSubmitting">
          <LoaderCircle v-if="isSubmitting" class="spin" :size="16" />
          <LogIn v-else :size="16" />
          <span>{{ isSubmitting ? '登录中' : '登录' }}</span>
        </button>
      </form>
    </section>
  </main>
</template>

<style scoped>
.login-shell {
  width: 100%;
  height: 100%;
  display: grid;
  place-items: center;
  padding: 24px;
  overflow-y: auto;
  background:
    linear-gradient(rgba(255, 255, 255, 0.8), rgba(255, 255, 255, 0.8)),
    radial-gradient(circle at 1px 1px, #c5cfcc 1px, transparent 0);
  background-size: auto, 20px 20px;
}

.login-panel {
  width: min(100%, 390px);
  padding: 28px;
  background: var(--color-panel);
  border: 1px solid var(--color-line);
  border-radius: 8px;
  box-shadow: var(--shadow-panel);
}

.login-brand {
  display: flex;
  align-items: center;
  gap: 11px;
}

.login-brand__mark {
  width: 38px;
  height: 38px;
  display: grid;
  place-items: center;
  color: #ffffff;
  background: var(--color-rail);
  border-radius: 7px;
}

.login-brand strong,
.login-brand span {
  display: block;
}

.login-brand strong {
  font-size: 14px;
}

.login-brand div > span {
  margin-top: 3px;
  color: var(--color-muted);
  font-size: 11px;
}

.login-heading {
  margin: 34px 0 24px;
}

.login-heading h1 {
  margin: 0;
  color: var(--color-ink);
  font-size: 24px;
  line-height: 1.25;
}

.login-heading p {
  margin: 8px 0 0;
  color: var(--color-muted);
  font-size: 13px;
}

.login-form {
  display: grid;
  gap: 16px;
}

.form-field {
  display: grid;
  gap: 7px;
  color: #4d5a58;
  font-size: 12px;
  font-weight: 650;
}

.form-field input {
  width: 100%;
  height: 40px;
  padding: 0 11px;
  color: var(--color-ink);
  background: #ffffff;
  border: 1px solid var(--color-line);
  border-radius: 6px;
}

.form-field input:hover {
  border-color: #c4cecb;
}

.form-error {
  margin: -3px 0 0;
  padding: 9px 10px;
  color: #9f342d;
  background: #fff1ef;
  border: 1px solid #f0cbc7;
  border-radius: 6px;
  font-size: 12px;
}

.login-button {
  height: 40px;
  display: inline-flex;
  align-items: center;
  justify-content: center;
  gap: 8px;
  color: #ffffff;
  background: var(--color-accent-strong);
  border: 1px solid var(--color-accent-strong);
  border-radius: 6px;
  font-size: 13px;
  font-weight: 700;
}

.login-button:disabled {
  opacity: 0.65;
}

.spin {
  animation: spin 800ms linear infinite;
}

@keyframes spin {
  to {
    transform: rotate(360deg);
  }
}

@media (max-width: 520px) {
  .login-shell {
    align-items: start;
    padding: 14px;
  }

  .login-panel {
    margin: max(16px, 10vh) 0;
    padding: 22px;
  }
}

@media (prefers-reduced-motion: reduce) {
  .spin {
    animation: none;
  }
}
</style>
