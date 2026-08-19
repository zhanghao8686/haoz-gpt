<script setup lang="ts">
import { ArrowLeft, SearchX } from '@lucide/vue'
</script>

<template>
  <main class="not-found">
    <SearchX :size="30" />
    <h1>页面不存在</h1>
    <p>地址无效，或者对应资源已经不可用。</p>
    <RouterLink to="/portal">
      <ArrowLeft :size="16" />
      返回门户
    </RouterLink>
  </main>
</template>

<style scoped>
.not-found {
  width: 100%;
  height: 100%;
  display: grid;
  place-content: center;
  justify-items: center;
  gap: 10px;
  padding: 24px;
  color: var(--color-muted);
  background: var(--color-canvas);
  text-align: center;
}

.not-found svg {
  color: var(--color-accent-strong);
}

.not-found h1,
.not-found p {
  margin: 0;
}

.not-found h1 {
  color: var(--color-ink);
  font-size: 22px;
}

.not-found p {
  font-size: 13px;
}

.not-found a {
  height: 36px;
  display: inline-flex;
  align-items: center;
  gap: 7px;
  margin-top: 8px;
  padding: 0 13px;
  color: #ffffff;
  background: var(--color-accent-strong);
  border-radius: 6px;
  text-decoration: none;
}
</style>
