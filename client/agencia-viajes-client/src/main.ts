/**
 * main.ts
 *
 * Bootstraps Vuetify and other plugins then mounts the App
 */


import { registerPlugins } from '@/plugins'

import App from './App.vue'

import { createApp } from 'vue'

import { createPinia } from 'pinia'
import { useAuthStore } from './stores/auth'

const app = createApp(App);

const pinia = createPinia();

async function bootstrap() {
  app.use(pinia);
  await useAuthStore(pinia).initialize();
  registerPlugins(app);
  app.mount('#app');
}

void bootstrap();
