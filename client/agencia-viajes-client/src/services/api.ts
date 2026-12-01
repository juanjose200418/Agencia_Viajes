import axios from 'axios';
import { API_URL } from '../config/Config';
import { useAuthStore } from '../stores/auth';

const api = axios.create({
  baseURL: API_URL,
});

function isPublicAuthRequest(url?: string): boolean {
  const path = url?.split('?')[0];
  return path === '/auth/login' || path === '/auth/register';
}

api.interceptors.request.use((config) => {
  if (!isPublicAuthRequest(config.url)) {
    const token = useAuthStore().token;
    if (token) config.headers.Authorization = `Bearer ${token}`;
  }
  return config;
});

api.interceptors.response.use(
  (response) => response,
  async (error) => {
    const status = error.response?.status;
    const sentAuthorization = error.config?.headers?.Authorization;
    if (status === 401 && sentAuthorization && !isPublicAuthRequest(error.config?.url)) {
      const auth = useAuthStore();
      if (sentAuthorization === `Bearer ${auth.token}`) {
        auth.clearSession();
        sessionStorage.setItem('authMessage', 'Tu sesión ha caducado. Inicia sesión de nuevo.');
        const { default: router } = await import('../router');
        if (router.currentRoute.value.path !== '/login') await router.replace('/login');
      }
    }
    return Promise.reject(error);
  },
);

export default api;
