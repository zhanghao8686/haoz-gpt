<script setup lang="ts">
import {
  BarChart3,
  ClipboardCheck,
  FlaskConical,
  Headphones,
  ListChecks,
  MessageSquareWarning,
} from '@lucide/vue'
</script>

<template>
  <section class="operations-layout">
    <header class="operations-layout__header">
      <div>
        <strong>运营中心</strong>
        <small>问答效果、质量闭环与人工客服</small>
      </div>
    </header>

    <nav class="operations-layout__nav" aria-label="运营中心">
      <RouterLink to="/operations/analytics">
        <BarChart3 :size="16" />
        统计总览
      </RouterLink>
      <RouterLink to="/operations/quality/feedback">
        <MessageSquareWarning :size="16" />
        反馈处理
      </RouterLink>
      <RouterLink to="/operations/quality/datasets">
        <ClipboardCheck :size="16" />
        样本集
      </RouterLink>
      <RouterLink to="/operations/quality/evaluations">
        <FlaskConical :size="16" />
        评测运行
      </RouterLink>
      <RouterLink to="/operations/quality/tasks">
        <ListChecks :size="16" />
        优化任务
      </RouterLink>
      <RouterLink to="/operations/customer-service">
        <Headphones :size="16" />
        人工客服
      </RouterLink>
    </nav>

    <main class="operations-layout__content">
      <RouterView />
    </main>
  </section>
</template>

<style scoped>
.operations-layout {
  width: 100%;
  height: 100%;
  min-width: 0;
  min-height: 0;
  display: grid;
  grid-template-columns: 190px minmax(0, 1fr);
  grid-template-rows: 64px minmax(0, 1fr);
  overflow: hidden;
  background: #f7f9fc;
}

.operations-layout__header {
  grid-column: 1 / -1;
  display: flex;
  align-items: center;
  padding: 0 18px;
  background: #ffffff;
  border-bottom: 1px solid var(--color-line);
}

.operations-layout__header strong,
.operations-layout__header small {
  display: block;
}

.operations-layout__header strong {
  color: var(--color-ink);
  font-size: 14px;
}

.operations-layout__header small {
  margin-top: 3px;
  color: var(--color-subtle);
  font-size: 9px;
}

.operations-layout__nav {
  min-height: 0;
  display: grid;
  align-content: start;
  gap: 4px;
  padding: 14px 10px;
  background: #ffffff;
  border-right: 1px solid var(--color-line);
}

.operations-layout__nav a {
  min-height: 38px;
  display: flex;
  align-items: center;
  gap: 8px;
  padding: 0 10px;
  color: #667085;
  border-radius: 6px;
  font-size: 10px;
  font-weight: 700;
  text-decoration: none;
}

.operations-layout__nav a.router-link-active {
  color: #255fd6;
  background: #eef3ff;
}

.operations-layout__content {
  min-width: 0;
  min-height: 0;
  overflow: auto;
}

@media (max-width: 760px) {
  .operations-layout {
    grid-template-columns: 1fr;
    grid-template-rows: 58px auto minmax(0, 1fr);
  }

  .operations-layout__header {
    grid-column: 1;
  }

  .operations-layout__nav {
    display: flex;
    overflow-x: auto;
    padding: 6px 8px;
    border-right: 0;
    border-bottom: 1px solid var(--color-line);
  }

  .operations-layout__nav a {
    min-width: max-content;
  }
}
</style>
