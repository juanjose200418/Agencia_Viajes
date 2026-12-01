import type { Role } from '../models/Role';

export type AccessDecision = 'allow' | 'login' | 'forbidden';

export function decideRouteAccess(
  requiresAuth: boolean,
  allowedRoles: Role[],
  isAuthenticated: boolean,
  role: Role | null,
): AccessDecision {
  if (requiresAuth && !isAuthenticated) return 'login';
  if (allowedRoles.length > 0 && (!role || !allowedRoles.includes(role))) return 'forbidden';
  return 'allow';
}
