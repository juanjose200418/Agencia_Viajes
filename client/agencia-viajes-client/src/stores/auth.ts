import axios from 'axios';
import { computed, ref } from 'vue';
import { defineStore } from 'pinia';
import { API_URL } from '../config/Config';
import { Role } from '../models/Role';
import type { User } from '../models/User';

const TOKEN_KEY = 'authToken';
const USER_KEY = 'user';
const validRoles = new Set<string>(Object.values(Role));

export const useAuthStore = defineStore('auth', () => {
  const token = ref<string | null>(null);
  const user = ref<User | null>(null);
  const initialized = ref(false);
  let initializing: Promise<void> | null = null;
  let storageListenerInstalled = false;

  const isAuthenticated = computed(() => Boolean(token.value && user.value));
  const role = computed<Role | null>(() => user.value?.role ?? null);
  const isAdmin = computed(() => role.value === Role.ADMIN || role.value === Role.SUPER_ADMIN);
  const isSuperAdmin = computed(() => role.value === Role.SUPER_ADMIN);

  function setSession(nextToken: string, nextUser: User) {
    if (!nextToken?.trim() || !isValidUser(nextUser)) {
      clearSession();
      throw new Error('La respuesta de autenticación no contiene una sesión válida');
    }
    localStorage.setItem(USER_KEY, JSON.stringify(nextUser));
    localStorage.setItem(TOKEN_KEY, nextToken);
    token.value = nextToken;
    user.value = nextUser;
  }

  function clearSession() {
    localStorage.removeItem(TOKEN_KEY);
    localStorage.removeItem(USER_KEY);
    token.value = null;
    user.value = null;
  }

  function hydrateStoredSession(): boolean {
    const storedToken = localStorage.getItem(TOKEN_KEY);
    const rawUser = localStorage.getItem(USER_KEY);
    if (!storedToken || !rawUser) {
      clearSession();
      return false;
    }
    try {
      const storedUser = JSON.parse(rawUser) as User;
      if (!isValidUser(storedUser)) throw new Error('Invalid stored user');
      token.value = storedToken;
      user.value = storedUser;
      return true;
    } catch {
      clearSession();
      return false;
    }
  }

  async function initialize() {
    if (initialized.value) return;
    if (initializing) return initializing;
    initializing = (async () => {
      const hasStoredSession = hydrateStoredSession();
      installStorageListener();
      if (hasStoredSession && token.value) {
        try {
          const response = await axios.get<User>(`${API_URL}/auth/me`, {
            headers: { Authorization: `Bearer ${token.value}` },
          });
          setSession(token.value, response.data);
        } catch (error) {
          if (axios.isAxiosError(error) && error.response) clearSession();
        }
      }
      initialized.value = true;
    })().finally(() => {
      initializing = null;
    });
    return initializing;
  }

  function installStorageListener() {
    if (storageListenerInstalled || typeof window === 'undefined') return;
    window.addEventListener('storage', (event) => {
      if (event.key === TOKEN_KEY || event.key === USER_KEY || event.key === null) {
        hydrateStoredSession();
      }
    });
    storageListenerInstalled = true;
  }

  return {
    token,
    user,
    initialized,
    isAuthenticated,
    role,
    isAdmin,
    isSuperAdmin,
    setSession,
    clearSession,
    initialize,
  };
});

function isValidUser(user: User | null | undefined): user is User {
  return Boolean(
    user &&
    typeof user.id === 'number' &&
    typeof user.email === 'string' &&
    user.email.trim() &&
    typeof user.role === 'string' &&
    validRoles.has(user.role),
  );
}
