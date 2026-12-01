// @vitest-environment jsdom

import { createPinia, setActivePinia } from 'pinia';
import { beforeEach, describe, expect, it } from 'vitest';
import { Role } from '../models/Role';
import type { RecommendationSearchResponse } from '../models/Recommendation';
import { safeInternalOrigin } from '../utils/navigation';
import { useAuthStore } from './auth';
import { useTravelSearchStore } from './travelSearch';

describe('travel search persistence', () => {
  beforeEach(() => { localStorage.clear(); setActivePinia(createPinia()); });

  it('keeps ten unique searches newest first and supports deletion', () => {
    useAuthStore().setSession('token', { id: 1, firstname: 'A', email: 'a@test.local', role: Role.USER });
    const store = useTravelSearchStore();
    for (let index = 0; index < 12; index++) store.remember(`Query ${index}`, response());
    store.remember('query 5', response());
    expect(store.history).toHaveLength(10);
    expect(store.history[0].query).toBe('query 5');
    expect(store.history.filter((entry) => entry.query.toLowerCase() === 'query 5')).toHaveLength(1);
    store.remove('Query 5');
    expect(store.history.some((entry) => entry.query.toLowerCase() === 'query 5')).toBe(false);
  });

  it('separates users and restores response and scroll without a request', () => {
    const auth = useAuthStore(); auth.setSession('token', { id: 1, firstname: 'A', email: 'a@test.local', role: Role.USER });
    let store = useTravelSearchStore(); store.remember('Madrid', response()); store.saveScroll('Madrid', 420);
    setActivePinia(createPinia());
    useAuthStore().setSession('token-2', { id: 2, firstname: 'B', email: 'b@test.local', role: Role.USER });
    store = useTravelSearchStore(); store.load(); expect(store.cached('Madrid')).toBeUndefined();
    setActivePinia(createPinia());
    useAuthStore().setSession('token', { id: 1, firstname: 'A', email: 'a@test.local', role: Role.USER });
    store = useTravelSearchStore(); expect(store.cached('madrid')?.scrollY).toBe(420);
  });
});

describe('navigation origin', () => {
  it('accepts only internal application paths', () => {
    expect(safeInternalOrigin('/search?q=rome')).toBe('/search?q=rome');
    expect(safeInternalOrigin('//evil.test')).toBeNull();
    expect(safeInternalOrigin('https://evil.test')).toBeNull();
  });
});

function response(): RecommendationSearchResponse {
  return { destinations: [], hotels: [], explanation: 'Saved', mode: 'AI', intent: 'HOTELS', detectedFilters: [], reasonsByDestination: {}, reasonsByHotel: {}, limitations: [] } as RecommendationSearchResponse;
}
