<script setup lang="ts">
import {
  Activity,
  Bot,
  CircleUserRound,
  Database,
  LayoutDashboard,
  MessagesSquare,
  type LucideIcon,
} from '@lucide/vue'
import { useRoute } from 'vue-router'
import { useSessionStore } from '../stores/session'
import type { RouteArea } from '../router'

interface NavigationItem {
  area: RouteArea
  label: string
  path: string
  icon: LucideIcon
}

const navigationItems: NavigationItem[] = [
  { area: 'portal', label: '门户', path: '/portal', icon: MessagesSquare },
  { area: 'workbench', label: '工作台', path: '/workbench', icon: LayoutDashboard },
  { area: 'knowledge', label: '知识库', path: '/knowledge', icon: Database },
  { area: 'operations', label: '运营', path: '/operations/analytics', icon: Activity },
  { area: 'account', label: '账号', path: '/account/profile', icon: CircleUserRound },
]

const route = useRoute()
const sessionStore = useSessionStore()
</script>

<template>
  <div class="platform-shell" data-testid="platform-shell">
    <aside class="platform-navigation" aria-label="HaozGPT 平台导航">
      <RouterLink
        class="brand-link"
        to="/portal"
        title="HaozGPT 门户"
        aria-label="HaozGPT 门户"
      >
        <Bot :size="21" />
      </RouterLink>

      <nav class="navigation-list" aria-label="主要功能">
        <RouterLink
          v-for="item in navigationItems"
          :key="item.area"
          class="navigation-item"
          :class="{ 'navigation-item--active': route.meta.area === item.area }"
          :to="item.path"
          :data-testid="`nav-${item.area}`"
          :title="item.label"
          :aria-label="item.label"
          :aria-current="route.meta.area === item.area ? 'page' : undefined"
        >
          <component :is="item.icon" :size="20" />
          <span>{{ item.label }}</span>
        </RouterLink>
      </nav>

      <div class="navigation-spacer" />

      <div
        class="admin-user"
        :title="sessionStore.user?.displayName || sessionStore.user?.username"
      >
        {{
          (sessionStore.user?.displayName || sessionStore.user?.username || 'ZH')
            .slice(0, 2)
            .toUpperCase()
        }}
      </div>
    </aside>

    <div class="platform-content">
      <RouterView />
    </div>
  </div>
</template>

<style scoped>
.platform-shell {
  width: 100%;
  height: 100%;
  min-width: 0;
  min-height: 0;
  display: grid;
  grid-template-columns: 72px minmax(0, 1fr);
  background: var(--color-canvas);
}

.platform-navigation {
  min-height: 0;
  display: flex;
  flex-direction: column;
  align-items: center;
  padding: 16px 8px 12px;
  color: #738096;
  background: #ffffff;
  border-right: 1px solid var(--color-line);
  z-index: 30;
}

.brand-link {
  width: 38px;
  height: 38px;
  display: grid;
  place-items: center;
  margin-bottom: 24px;
  color: #ffffff;
  background: var(--color-accent-strong);
  border-radius: 8px;
}

.navigation-list {
  width: 100%;
  display: grid;
  gap: 6px;
}

.navigation-item {
  width: 100%;
  min-height: 54px;
  display: flex;
  flex-direction: column;
  align-items: center;
  justify-content: center;
  gap: 5px;
  padding: 6px 3px;
  color: inherit;
  background: transparent;
  border: 0;
  border-radius: 7px;
  font-size: 10px;
  font-weight: 600;
  text-decoration: none;
}

.navigation-item:hover {
  color: var(--color-ink);
  background: #f3f6fb;
}

.navigation-item--active {
  color: var(--color-accent-strong);
  background: var(--color-accent-soft);
}

.navigation-spacer {
  flex: 1;
}

.admin-user {
  width: 34px;
  height: 34px;
  display: grid;
  place-items: center;
  margin-bottom: 6px;
  overflow: hidden;
  color: #344054;
  background: #f2f5fa;
  border: 1px solid #dce4ef;
  border-radius: 50%;
  font-size: 11px;
  font-weight: 800;
}

.platform-content {
  position: relative;
  min-width: 0;
  min-height: 0;
  overflow: hidden;
}

@media (max-width: 720px) {
  .platform-shell {
    grid-template-columns: 56px minmax(0, 1fr);
  }

  .platform-navigation {
    padding-inline: 6px;
  }

  .navigation-item {
    min-height: 44px;
  }

  .navigation-item span {
    display: none;
  }
}
</style>
