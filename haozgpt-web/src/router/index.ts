import type { Pinia } from 'pinia'
import {
  createRouter,
  createWebHistory,
  type Router,
  type RouterHistory,
  type RouteLocationNormalized,
  type RouteRecordRaw,
} from 'vue-router'
import { setUnauthorizedHandler } from '../api'
import PlatformShell from '../layouts/PlatformShell.vue'
import AccountLayout from '../layouts/AccountLayout.vue'
import AgentLayout from '../layouts/AgentLayout.vue'
import KnowledgeLayout from '../layouts/KnowledgeLayout.vue'
import PortalLayout from '../layouts/PortalLayout.vue'
import OperationsLayout from '../views/operations/OperationsLayout.vue'
import { useSessionStore } from '../stores/session'
import PublicChatView from '../views/agent/PublicChatView.vue'
import LoginView from '../views/auth/LoginView.vue'
import KnowledgeDatasetsView from '../views/knowledge/KnowledgeDatasetsView.vue'
import KnowledgeImportConfirmView from '../views/knowledge/import/KnowledgeImportConfirmView.vue'
import KnowledgeImportFilesView from '../views/knowledge/import/KnowledgeImportFilesView.vue'
import KnowledgeImportParametersView from '../views/knowledge/import/KnowledgeImportParametersView.vue'
import KnowledgeImportPreviewView from '../views/knowledge/import/KnowledgeImportPreviewView.vue'
import KnowledgeImportWizardLayout from '../views/knowledge/import/KnowledgeImportWizardLayout.vue'
import KnowledgeListView from '../views/knowledge/KnowledgeListView.vue'
import KnowledgeSearchView from '../views/knowledge/KnowledgeSearchView.vue'
import KnowledgeSettingsView from '../views/knowledge/KnowledgeSettingsView.vue'
import NotFoundView from '../views/NotFoundView.vue'
import OpenPlatformView from '../views/account/OpenPlatformView.vue'
import ExternalServicesView from '../views/account/ExternalServicesView.vue'
import ArchiveOperationsView from '../views/account/operations/ArchiveOperationsView.vue'
import OperationsTasksView from '../views/account/operations/OperationsTasksView.vue'
import StorageGovernanceView from '../views/account/operations/StorageGovernanceView.vue'
import ProfileView from '../views/account/ProfileView.vue'
import UsageView from '../views/account/UsageView.vue'
import PortalChatView from '../views/portal/PortalChatView.vue'
import PortalHomeView from '../views/portal/PortalHomeView.vue'
import ModelConfigView from '../views/system/ModelConfigView.vue'
import AnalyticsView from '../views/operations/analytics/AnalyticsView.vue'
import CustomerServiceView from '../views/operations/customer-service/CustomerServiceView.vue'
import QualityOperationsView from '../views/operations/quality/QualityOperationsView.vue'
import AgentCreateView from '../views/workbench/AgentCreateView.vue'
import ChannelManagementView from '../views/workbench/ChannelManagementView.vue'
import ConversationAgentEditorView from '../views/workbench/ConversationAgentEditorView.vue'
import AgentDebugView from '../views/workbench/AgentDebugView.vue'
import AgentPublishView from '../views/workbench/AgentPublishView.vue'
import AgentSettingsView from '../views/workbench/AgentSettingsView.vue'
import AgentWorkflowView from '../views/workbench/AgentWorkflowView.vue'
import SkillManagementView from '../views/workbench/SkillManagementView.vue'
import ToolManagementView from '../views/workbench/ToolManagementView.vue'
import WorkbenchHomeView from '../views/workbench/WorkbenchHomeView.vue'

export type RouteArea = 'portal' | 'workbench' | 'knowledge' | 'operations' | 'account'

declare module 'vue-router' {
  interface RouteMeta {
    requiresAuth?: boolean
    area?: RouteArea
    title?: string
  }
}

/**
 * 校验资源路由参数为正整数。
 *
 * @param route 当前目标路由
 * @param parameterName 参数名称
 * @return 合法时继续，否则进入未找到页面
 */
function requirePositiveRouteParameter(
  route: RouteLocationNormalized,
  parameterName: string,
): true | {
  name: 'not-found'
  params: { pathMatch: string[] }
  query: RouteLocationNormalized['query']
  hash: string
  replace: true
} {
  const rawValue = route.params[parameterName]
  const textValue = Array.isArray(rawValue) ? rawValue[0] : rawValue
  const value = typeof textValue === 'string' && /^[1-9]\d*$/.test(textValue)
    ? Number(textValue)
    : Number.NaN
  if (Number.isSafeInteger(value)) {
    return true
  }
  return {
    name: 'not-found',
    params: { pathMatch: route.path.replace(/^\/+/, '').split('/') },
    query: route.query,
    hash: route.hash,
    replace: true,
  }
}

const routeRecords: RouteRecordRaw[] = [
  {
    path: '/login',
    name: 'login',
    component: LoginView,
    meta: { title: '登录' },
  },
  {
    path: '/chat/:agentId',
    name: 'public-chat',
    component: PublicChatView,
    props: route => ({ agentId: Number(route.params.agentId) }),
    beforeEnter: route => requirePositiveRouteParameter(route, 'agentId'),
    meta: { title: '公开聊天' },
  },
  {
    path: '/c/:channelKey',
    name: 'public-channel-chat',
    component: PublicChatView,
    props: route => ({ channelKey: String(route.params.channelKey) }),
    meta: { title: '公开咨询' },
  },
  {
    path: '/embed/:channelKey',
    name: 'public-embed-chat',
    component: PublicChatView,
    props: route => ({
      channelKey: String(route.params.channelKey),
      embed: true,
    }),
    meta: { title: '嵌入咨询' },
  },
  {
    path: '/',
    component: PlatformShell,
    meta: { requiresAuth: true },
    children: [
      {
        path: '',
        redirect: '/portal',
      },
      {
        path: 'portal',
        component: PortalLayout,
        meta: { area: 'portal', title: '门户' },
        children: [
          {
            path: '',
            name: 'portal',
            component: PortalHomeView,
            meta: { area: 'portal', title: '门户' },
          },
          {
            path: 'chats/:conversationId',
            name: 'portal-chat',
            component: PortalChatView,
            beforeEnter: route => requirePositiveRouteParameter(route, 'conversationId'),
            meta: { area: 'portal', title: '门户会话' },
          },
        ],
      },
      {
        path: 'workbench',
        name: 'workbench',
        component: WorkbenchHomeView,
        meta: { area: 'workbench', title: '工作台' },
      },
      {
        path: 'workbench/tools',
        name: 'workbench-tools',
        component: ToolManagementView,
        meta: { area: 'workbench', title: '工具管理' },
      },
      {
        path: 'workbench/tools/audit',
        name: 'workbench-tool-audit',
        component: ToolManagementView,
        meta: { area: 'workbench', title: '工具调用审计' },
      },
      {
        path: 'workbench/skills',
        name: 'workbench-skills',
        component: SkillManagementView,
        meta: { area: 'workbench', title: '技能管理' },
      },
      {
        path: 'workbench/agents/new',
        name: 'agent-create',
        component: AgentCreateView,
        meta: { area: 'workbench', title: '创建 Agent' },
      },
      {
        path: 'workbench/agents/:agentId',
        name: 'agent',
        component: AgentLayout,
        beforeEnter: route => requirePositiveRouteParameter(route, 'agentId'),
        meta: { area: 'workbench', title: 'Agent' },
        children: [
          {
            path: 'conversation',
            name: 'agent-conversation',
            component: ConversationAgentEditorView,
            meta: { area: 'workbench', title: '对话 Agent' },
          },
          {
            path: 'settings',
            name: 'agent-settings',
            component: AgentSettingsView,
            meta: { area: 'workbench', title: 'Agent 基础配置' },
          },
          {
            path: 'workflow',
            name: 'agent-workflow',
            component: AgentWorkflowView,
            meta: { area: 'workbench', title: 'Agent 工作流' },
          },
          {
            path: 'debug',
            name: 'agent-debug',
            component: AgentDebugView,
            meta: { area: 'workbench', title: 'Agent 调试' },
          },
          {
            path: 'publish',
            name: 'agent-publish',
            component: AgentPublishView,
            meta: { area: 'workbench', title: 'Agent 发布' },
          },
          {
            path: 'channels',
            name: 'agent-channels',
            component: ChannelManagementView,
            props: route => ({ agentId: Number(route.params.agentId) }),
            meta: { area: 'workbench', title: '渠道管理' },
          },
        ],
      },
      {
        path: 'knowledge',
        name: 'knowledge',
        component: KnowledgeListView,
        meta: { area: 'knowledge', title: '知识库' },
      },
      {
        path: 'knowledge/:knowledgeId/datasets/import',
        component: KnowledgeImportWizardLayout,
        beforeEnter: route => requirePositiveRouteParameter(route, 'knowledgeId'),
        meta: { area: 'knowledge', title: '导入知识数据' },
        children: [
          {
            path: '',
            name: 'knowledge-import-start',
            component: KnowledgeImportFilesView,
            meta: { area: 'knowledge', title: '上传知识文件' },
          },
          {
            path: ':batchId/files',
            name: 'knowledge-import-files',
            component: KnowledgeImportFilesView,
            beforeEnter: route => requirePositiveRouteParameter(route, 'batchId'),
            meta: { area: 'knowledge', title: '上传知识文件' },
          },
          {
            path: ':batchId/parameters',
            name: 'knowledge-import-parameters',
            component: KnowledgeImportParametersView,
            beforeEnter: route => requirePositiveRouteParameter(route, 'batchId'),
            meta: { area: 'knowledge', title: '设置知识处理参数' },
          },
          {
            path: ':batchId/preview',
            name: 'knowledge-import-preview',
            component: KnowledgeImportPreviewView,
            beforeEnter: route => requirePositiveRouteParameter(route, 'batchId'),
            meta: { area: 'knowledge', title: '预览知识数据' },
          },
          {
            path: ':batchId/confirm',
            name: 'knowledge-import-confirm',
            component: KnowledgeImportConfirmView,
            beforeEnter: route => requirePositiveRouteParameter(route, 'batchId'),
            meta: { area: 'knowledge', title: '确认知识导入' },
          },
        ],
      },
      {
        path: 'knowledge/:knowledgeId',
        component: KnowledgeLayout,
        beforeEnter: route => requirePositiveRouteParameter(route, 'knowledgeId'),
        meta: { area: 'knowledge', title: '知识库' },
        children: [
          {
            path: '',
            redirect: route => `/knowledge/${String(route.params.knowledgeId)}/datasets`,
          },
          {
            path: 'datasets',
            name: 'knowledge-datasets',
            component: KnowledgeDatasetsView,
            meta: { area: 'knowledge', title: '知识库数据集' },
          },
          {
            path: 'search',
            name: 'knowledge-search',
            component: KnowledgeSearchView,
            meta: { area: 'knowledge', title: '知识库检索测试' },
          },
          {
            path: 'settings',
            name: 'knowledge-settings',
            component: KnowledgeSettingsView,
            meta: { area: 'knowledge', title: '知识库设置' },
          },
        ],
      },
      {
        path: 'operations',
        component: OperationsLayout,
        meta: { area: 'operations', title: '运营中心' },
        children: [
          {
            path: '',
            redirect: '/operations/analytics',
          },
          {
            path: 'analytics',
            name: 'operations-analytics',
            component: AnalyticsView,
            meta: { area: 'operations', title: '问答统计' },
          },
          {
            path: 'quality/feedback',
            name: 'operations-quality-feedback',
            component: QualityOperationsView,
            props: { section: 'feedback' },
            meta: { area: 'operations', title: '反馈处理' },
          },
          {
            path: 'quality/datasets',
            name: 'operations-quality-datasets',
            component: QualityOperationsView,
            props: { section: 'datasets' },
            meta: { area: 'operations', title: '评测样本集' },
          },
          {
            path: 'quality/evaluations',
            name: 'operations-quality-evaluations',
            component: QualityOperationsView,
            props: { section: 'evaluations' },
            meta: { area: 'operations', title: '评测运行' },
          },
          {
            path: 'quality/tasks',
            name: 'operations-quality-tasks',
            component: QualityOperationsView,
            props: { section: 'tasks' },
            meta: { area: 'operations', title: '质量优化任务' },
          },
          {
            path: 'customer-service',
            name: 'operations-customer-service',
            component: CustomerServiceView,
            meta: { area: 'operations', title: '人工客服' },
          },
        ],
      },
      {
        path: 'account',
        component: AccountLayout,
        meta: { area: 'account', title: '个人信息' },
        children: [
          {
            path: '',
            redirect: '/account/profile',
          },
          {
            path: 'profile',
            name: 'account-profile',
            component: ProfileView,
            meta: { area: 'account', title: '个人信息' },
          },
          {
            path: 'models',
            name: 'account-models',
            component: ModelConfigView,
            meta: { area: 'account', title: '模型配置' },
          },
          {
            path: 'usage',
            name: 'account-usage',
            component: UsageView,
            meta: { area: 'account', title: '使用记录' },
          },
          {
            path: 'open-platform',
            name: 'account-open-platform',
            component: OpenPlatformView,
            meta: { area: 'account', title: '开放平台' },
          },
          {
            path: 'operations/external-services',
            name: 'account-external-services',
            component: ExternalServicesView,
            meta: { area: 'account', title: '外部服务' },
          },
          {
            path: 'operations/tasks',
            name: 'account-operations-tasks',
            component: OperationsTasksView,
            meta: { area: 'account', title: '运行任务' },
          },
          {
            path: 'operations/storage',
            name: 'account-storage-governance',
            component: StorageGovernanceView,
            meta: { area: 'account', title: '存储治理' },
          },
          {
            path: 'operations/archive',
            name: 'account-archive-operations',
            component: ArchiveOperationsView,
            meta: { area: 'account', title: '归档与恢复' },
          },
        ],
      },
    ],
  },
  {
    path: '/:pathMatch(.*)*',
    name: 'not-found',
    component: NotFoundView,
    meta: { title: '页面不存在' },
  },
]

/**
 * 创建 HaozGPT 页面路由。
 *
 * @param history 路由历史实现，测试可传入内存历史
 * @return 页面路由
 */
export function createAppRouter(
  history: RouterHistory = createWebHistory(),
): Router {
  return createRouter({
    history,
    routes: routeRecords,
    scrollBehavior: () => ({ top: 0 }),
  })
}

/**
 * 安装管理员认证守卫和全局 401 回跳。
 *
 * @param router 页面路由
 * @param pinia Pinia 实例
 */
export function installAuthenticationGuard(router: Router, pinia: Pinia): void {
  const sessionStore = useSessionStore(pinia)

  setUnauthorizedHandler(() => {
    const currentRoute = router.currentRoute.value
    sessionStore.clearSession()
    if (currentRoute.meta.requiresAuth) {
      void router.replace({
        name: 'login',
        query: { redirect: currentRoute.fullPath },
      })
    }
  })

  router.beforeEach(async route => {
    if (!route.meta.requiresAuth) {
      if (route.name === 'login' && sessionStore.status === 'authenticated') {
        return { name: 'portal' }
      }
      return true
    }
    if (sessionStore.status === 'checking') {
      await sessionStore.checkSession()
    }
    if (sessionStore.status === 'authenticated' || sessionStore.status === 'error') {
      return true
    }
    return {
      name: 'login',
      query: { redirect: route.fullPath },
    }
  })
}

/**
 * 解析登录成功后的站内受保护回跳地址。
 *
 * @param router 页面路由
 * @param redirect 查询参数
 * @return 安全的站内地址
 */
export function loginRedirect(router: Router, redirect: unknown): string {
  if (typeof redirect !== 'string' || !redirect.startsWith('/') || redirect.startsWith('//')) {
    return '/portal'
  }
  const resolved = router.resolve(redirect)
  return resolved.matched.some(record => record.meta.requiresAuth)
    ? resolved.fullPath
    : '/portal'
}
