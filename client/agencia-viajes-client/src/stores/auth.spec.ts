// @vitest-environment jsdom

import axios from 'axios';
import { createPinia, setActivePinia } from 'pinia';
import { beforeEach, describe, expect, it, vi } from 'vitest';
import { Role } from '../models/Role';
import type { User } from '../models/User';
import { decideRouteAccess } from '../router/access';
import { useAuthStore } from './auth';

describe('auth session', () => {
  beforeEach(() => {
    localStorage.clear();
    vi.restoreAllMocks();
    setActivePinia(createPinia());
  });

  it.each([Role.USER, Role.ADMIN, Role.SUPER_ADMIN])('stores and exposes the %s role', (role) => {
    const auth = useAuthStore();
    auth.setSession('valid-token', user(role));

    expect(auth.isAuthenticated).toBe(true);
    expect(auth.role).toBe(role);
    expect(auth.isAdmin).toBe(role !== Role.USER);
    expect(auth.isSuperAdmin).toBe(role === Role.SUPER_ADMIN);
  });

  it('restores and refreshes the session after a reload', async () => {
    localStorage.setItem('authToken', 'persisted-token');
    localStorage.setItem('user', JSON.stringify(user(Role.ADMIN)));
    vi.spyOn(axios, 'get').mockResolvedValue({ data: user(Role.SUPER_ADMIN) });

    const auth = useAuthStore();
    await auth.initialize();

    expect(auth.isAuthenticated).toBe(true);
    expect(auth.role).toBe(Role.SUPER_ADMIN);
    expect(JSON.parse(localStorage.getItem('user') ?? '{}').role).toBe(Role.SUPER_ADMIN);
  });

  it('clears partial or malformed persisted sessions', async () => {
    localStorage.setItem('authToken', 'orphan-token');
    localStorage.setItem('user', '{invalid');

    const auth = useAuthStore();
    await auth.initialize();

    expect(auth.isAuthenticated).toBe(false);
    expect(localStorage.getItem('authToken')).toBeNull();
    expect(localStorage.getItem('user')).toBeNull();
  });

  it('clears reactive and persisted state on logout', () => {
    const auth = useAuthStore();
    auth.setSession('valid-token', user(Role.USER));

    auth.clearSession();

    expect(auth.isAuthenticated).toBe(false);
    expect(auth.user).toBeNull();
    expect(localStorage.length).toBe(0);
  });
});

describe('route authorization', () => {
  it('allows only the intended role matrix', () => {
    expect(decideRouteAccess(true, [], false, null)).toBe('login');
    expect(decideRouteAccess(true, [Role.ADMIN, Role.SUPER_ADMIN], true, Role.USER)).toBe('forbidden');
    expect(decideRouteAccess(true, [Role.ADMIN, Role.SUPER_ADMIN], true, Role.ADMIN)).toBe('allow');
    expect(decideRouteAccess(true, [Role.ADMIN, Role.SUPER_ADMIN], true, Role.SUPER_ADMIN)).toBe('allow');
    expect(decideRouteAccess(true, [Role.SUPER_ADMIN], true, Role.ADMIN)).toBe('forbidden');
    expect(decideRouteAccess(true, [Role.SUPER_ADMIN], true, Role.SUPER_ADMIN)).toBe('allow');
  });
});

function user(role: Role): User {
  return {
    id: role === Role.USER ? 1 : role === Role.ADMIN ? 2 : 3,
    firstname: role,
    email: `${role.toLowerCase()}@test.local`,
    role,
  };
}
