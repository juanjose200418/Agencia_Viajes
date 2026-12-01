import { computed, ref } from 'vue';
import { defineStore } from 'pinia';
import type { RecommendationSearchResponse } from '../models/Recommendation';
import { useAuthStore } from './auth';

export interface SearchHistoryEntry {
  query: string;
  searchedAt: string;
}

interface CachedSearch {
  response: RecommendationSearchResponse;
  scrollY: number;
}

export const useTravelSearchStore = defineStore('travelSearch', () => {
  const history = ref<SearchHistoryEntry[]>([]);
  const cache = ref<Record<string, CachedSearch>>({});
  const loadedUserId = ref<number | null>(null);
  const auth = useAuthStore();

  const storageKey = computed(() => auth.user?.id == null ? null : `travel-search-v2:${auth.user.id}`);

  function load() {
    if (loadedUserId.value === auth.user?.id) return;
    loadedUserId.value = auth.user?.id ?? null;
    history.value = [];
    cache.value = {};
    const key = storageKey.value;
    if (!key) return;
    try {
      const saved = JSON.parse(localStorage.getItem(key) ?? '{}');
      history.value = Array.isArray(saved.history) ? saved.history.slice(0, 10) : [];
      cache.value = saved.cache && typeof saved.cache === 'object' ? saved.cache : {};
    } catch {
      localStorage.removeItem(key);
    }
  }

  function remember(query: string, response: RecommendationSearchResponse) {
    load();
    const normalized = normalize(query);
    if (!normalized) return;
    history.value = [{ query: query.trim(), searchedAt: new Date().toISOString() }, ...history.value.filter((entry) => normalize(entry.query) !== normalized)].slice(0, 10);
    cache.value[normalized] = { response, scrollY: 0 };
    const retainedQueries = new Set(history.value.map((entry) => normalize(entry.query)));
    Object.keys(cache.value).filter((key) => !retainedQueries.has(key)).forEach((key) => delete cache.value[key]);
    persist();
  }

  function cached(query: string) {
    load();
    const entry = cache.value[normalize(query)];
    return entry?.response.mode === 'AI' ? entry : undefined;
  }

  function saveScroll(query: string, scrollY: number) {
    const entry = cached(query);
    if (!entry) return;
    entry.scrollY = scrollY;
    persist();
  }

  function remove(query: string) {
    load();
    const normalized = normalize(query);
    history.value = history.value.filter((entry) => normalize(entry.query) !== normalized);
    delete cache.value[normalized];
    persist();
  }

  function clear() {
    load();
    history.value = [];
    cache.value = {};
    persist();
  }

  function persist() {
    const key = storageKey.value;
    if (key) localStorage.setItem(key, JSON.stringify({ history: history.value, cache: cache.value }));
  }

  return { history, load, remember, cached, saveScroll, remove, clear };
});

const normalize = (query: string) => query.trim().toLocaleLowerCase();
