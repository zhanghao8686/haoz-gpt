import { createApp } from 'vue'
import { createPinia } from 'pinia'
import '@vue-flow/core/dist/style.css'
import '@vue-flow/core/dist/theme-default.css'
import './styles/base.css'
import App from './App.vue'
import { createAppRouter, installAuthenticationGuard } from './router'

const pinia = createPinia()
const router = createAppRouter()

installAuthenticationGuard(router, pinia)

createApp(App)
  .use(pinia)
  .use(router)
  .mount('#app')
