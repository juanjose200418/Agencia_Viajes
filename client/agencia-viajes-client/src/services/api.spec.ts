// @vitest-environment jsdom

import MockAdapter from 'axios-mock-adapter';
import { createPinia, setActivePinia } from 'pinia';
import { afterEach, beforeEach, describe, expect, it } from 'vitest';
import { Role } from '../models/Role';
import { useAuthStore } from '../stores/auth';
import api from './api';

describe('authentication interceptors', () => {
  let mock: MockAdapter;

  beforeEach(() => {
    localStorage.clear();
    setActivePinia(createPinia());
    mock = new MockAdapter(api);
  });

  afterEach(() => mock.restore());

  it('does not send an old bearer token to login', async () => {
    useAuthStore().setSession('old-token', {
      id: 1,
      firstname: 'User',
      email: 'user@test.local',
      role: Role.USER,
    });
    mock.onPost('/auth/login').reply(200, {});

    await api.post('/auth/login', { email: 'user@test.local', password: 'password' });

    expect(mock.history.post[0].headers?.Authorization).toBeUndefined();
  });

  it('keeps the session when an authenticated request is forbidden', async () => {
    const auth = useAuthStore();
    auth.setSession('valid-token', {
      id: 1,
      firstname: 'User',
      email: 'user@test.local',
      role: Role.USER,
    });
    mock.onGet('/users').reply(403, { message: 'Forbidden' });

    await expect(api.get('/users')).rejects.toMatchObject({ response: { status: 403 } });

    expect(mock.history.get[0].headers?.Authorization).toBe('Bearer valid-token');
    expect(auth.isAuthenticated).toBe(true);
    expect(localStorage.getItem('authToken')).toBe('valid-token');
  });
});
