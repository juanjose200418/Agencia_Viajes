import { createRouter, createWebHistory } from 'vue-router/auto';
import { routes } from 'vue-router/auto-routes';
import { Role } from '../models/Role';
import { useAuthStore } from '../stores/auth';
import { installSeo } from '../utils/seo';
import { decideRouteAccess } from './access';

const router = createRouter({
  history: createWebHistory(import.meta.env.BASE_URL),
  routes,
});

const accessRules: Record<string, { roles?: Role[] }> = {
  '/hotels': {},
  '/listHotel': {},
  '/destinations': {},
  '/destinations/:id': {},
  '/search': {},
  '/users': { roles: [Role.ADMIN, Role.SUPER_ADMIN] },
  '/admin': { roles: [Role.ADMIN, Role.SUPER_ADMIN] },
  '/superadmin': { roles: [Role.SUPER_ADMIN] },
};

router.getRoutes().forEach((route) => {
  const rule = accessRules[route.path];
  if (rule) {
    route.meta.requiresAuth = true;
    route.meta.roles = rule.roles;
  }
});

router.beforeEach(async (to) => {
  const auth = useAuthStore();
  await auth.initialize();
  const requiresAuth = to.matched.some((route) => route.meta.requiresAuth === true) || to.path.startsWith('/destinos');
  const allowedRoles = to.matched.flatMap((route) => (route.meta.roles as Role[] | undefined) ?? []);

  const decision = decideRouteAccess(requiresAuth, allowedRoles, auth.isAuthenticated, auth.role);
  if (decision === 'login') return { path: '/login', query: { redirect: to.fullPath } };
  if (decision === 'forbidden') return '/';
  return true;
});

router.onError((err, to) => {
  if (err?.message?.includes?.('Failed to fetch dynamically imported module')) {
    if (!localStorage.getItem('vuetify:dynamic-reload')) {
      localStorage.setItem('vuetify:dynamic-reload', 'true');
      location.assign(to.fullPath);
    } else {
      console.error('Dynamic import error, reloading page did not fix it', err);
    }
  } else {
    console.error(err);
  }
});

router.isReady().then(() => localStorage.removeItem('vuetify:dynamic-reload'));
installSeo(router);

export default router;
