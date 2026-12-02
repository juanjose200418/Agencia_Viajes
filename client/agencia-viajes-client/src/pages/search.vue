<template>
  <div class="search-page">
    <section class="search-heading mb-6">
      <div>
        <div class="eyebrow mb-2">Explora el catálogo real</div>
        <h1 class="page-title mb-2">Recomendaciones personalizadas</h1>
        <p class="text-subtitle-1 mb-0 text-medium-emphasis">
          Describe el viaje que buscas. Analizamos ubicación, entorno, presupuesto e intereses sin inventar disponibilidad ni precios.
        </p>
      </div>
      <v-icon icon="mdi-compass-outline" class="heading-icon" aria-hidden="true" />
    </section>

    <div ref="searchBox" class="search-box mb-6">
    <form class="search-bar" @submit.prevent="submitSearch">
      <v-text-field
        v-model="query"
        :loading="loading"
        placeholder="Ej: joven de 22 años, costa europea en verano y buen precio"
        variant="outlined"
        hide-details
        rounded="lg"
        clearable
        density="comfortable"
        class="search-field"
        @focus="historyOpen = true"
      >
        <template v-slot:prepend-inner>
          <v-icon icon="mdi-magnify" />
        </template>
      </v-text-field>
      <v-btn
        type="submit"
        color="primary"
        size="large"
        rounded="lg"
        :loading="loading"
        :disabled="!query?.trim() || loading"
      >
        <v-icon icon="mdi-tune-variant" class="me-1" />
        Buscar recomendaciones
      </v-btn>
    </form>
      <v-card v-if="historyOpen && searchStore.history.length" class="history-menu" elevation="8" rounded="lg">
        <div class="history-header"><strong>Búsquedas recientes</strong><v-btn size="small" variant="text" @click="searchStore.clear()">Borrar todo</v-btn></div>
        <v-list density="compact"><v-list-item v-for="entry in searchStore.history" :key="entry.query" @click="reuseSearch(entry.query)"><template #prepend><v-icon icon="mdi-history" /></template><v-list-item-title>{{ entry.query }}</v-list-item-title><template #append><v-btn icon="mdi-close" size="x-small" variant="text" aria-label="Eliminar búsqueda" @click.stop="searchStore.remove(entry.query)" /></template></v-list-item></v-list>
      </v-card>
    </div>

    <div v-if="loading" class="loading-state" aria-live="polite">
      <v-progress-circular indeterminate color="primary" size="42" />
      <div>
        <div class="font-weight-bold">Analizando tu búsqueda</div>
        <div class="text-body-2 text-medium-emphasis">Contrastamos tus preferencias con los destinos disponibles.</div>
      </div>
    </div>

    <v-alert v-else-if="hasSearched && error && query?.trim()" type="error" class="mb-5" rounded="lg">
      <div class="d-flex flex-wrap align-center justify-space-between ga-3"><span>{{ error }}</span><v-btn variant="outlined" @click="performSearch(query)">Reintentar</v-btn></div>
    </v-alert>

    <template v-else>
      <v-card v-if="explanation" class="recommendation-summary mb-5" rounded="xl" variant="flat">
        <v-card-text>
          <div class="summary-topline mb-3">
            <div class="d-flex align-center ga-2">
              <v-icon icon="mdi-robot-outline" color="primary" />
              <span class="text-subtitle-1 font-weight-bold">{{ modeLabel }}</span>
            </div>
            <v-chip color="primary" size="small" variant="tonal">
              OpenAI + MCP verificados
            </v-chip>
          </div>
          <p class="text-body-1 mb-0">{{ explanation }}</p>
        </v-card-text>
      </v-card>

      <section v-if="detectedFilters.length" class="filters-panel mb-5" aria-label="Filtros detectados">
        <div class="text-overline font-weight-bold mb-2">Filtros detectados</div>
        <div class="d-flex flex-wrap ga-2">
          <v-chip v-for="filter in detectedFilters" :key="filter" size="small" color="primary" variant="outlined">
            {{ filter }}
          </v-chip>
        </div>
      </section>

      <v-alert v-if="limitations.length" type="info" variant="tonal" class="mb-5" rounded="lg">
        <div v-for="limitation in limitations" :key="limitation">{{ limitation }}</div>
      </v-alert>
      <v-alert v-if="comparison" type="info" variant="tonal" class="mb-5" rounded="lg" icon="mdi-compare"><strong>Comparación</strong><br>{{ comparison.summary }}</v-alert>

      <template v-if="showDestinations && results.length">
        <div class="results-heading mb-3">
          <h2 class="text-h5">{{ resultsTitle }}</h2>
          <span class="text-body-2 text-medium-emphasis">{{ results.length }} resultados</span>
        </div>
        <v-row>
          <v-col v-for="dest in results" :key="dest.id ?? dest.slug" cols="12" sm="6" lg="4">
            <div class="recommendation-item">
              <DestinationCard :destination="dest" @select="goToDestination" />
              <div v-if="reasonFor(dest)" class="recommendation-reason">
                <v-icon icon="mdi-check-decagram-outline" color="primary" size="small" />
                <span>{{ reasonFor(dest) }}</span>
              </div>
            </div>
          </v-col>
        </v-row>
      </template>

      <template v-if="showHotels && hotelResults.length">
        <div class="results-heading mt-7 mb-3"><h2 class="text-h5">Hoteles recomendados</h2><span class="text-body-2 text-medium-emphasis">{{ hotelResults.length }} resultados</span></div>
        <v-row><v-col v-for="item in hotelResults" :key="item.id" cols="12" sm="6" lg="4"><div class="recommendation-item"><HotelCard :hotel="toHotel(item)" :offer="item.offers[0]" @select="goToHotel(item)" /><div v-if="reasonsByHotel[item.id]" class="recommendation-reason"><v-icon icon="mdi-check-decagram-outline" color="primary" size="small" /><span>{{ reasonsByHotel[item.id] }}</span></div></div></v-col></v-row>
      </template>

      <v-alert v-if="hasSearched && !visibleResultCount" type="info" variant="tonal" rounded="lg">
        {{ explanation || `No hay resultados verificables para "${query}". Prueba a quitar algún filtro.` }}
      </v-alert>
    </template>
  </div>
</template>

<script lang="ts" setup>
import { computed, nextTick, onBeforeUnmount, onMounted, ref, watch } from 'vue';
import { onBeforeRouteLeave, useRoute, useRouter } from 'vue-router';
import RecommendationService from '../services/RecommendationService';
import { Destination } from '../models/Destination';
import type { RecommendationMode, RecommendationSearchResponse, SearchIntent, TravelComparison } from '../models/Recommendation';
import type { HotelSearchItem } from '../models/HotelSearch';
import { Hotel } from '../models/Hotel';
import DestinationCard from '../components/cards/DestinationCard.vue';
import HotelCard from '../components/cards/HotelCard.vue';
import { useTravelSearchStore } from '../stores/travelSearch';

const route = useRoute();
const router = useRouter();
const searchStore = useTravelSearchStore();
const searchBox = ref<HTMLElement | null>(null);
const historyOpen = ref(false);

const query = ref('');
const results = ref<Destination[]>([]);
const explanation = ref('');
const mode = ref<RecommendationMode>('AI');
const detectedFilters = ref<string[]>([]);
const reasonsByDestination = ref<Record<string, string>>({});
const limitations = ref<string[]>([]);
const intent = ref<SearchIntent>('DESTINATIONS');
const hotelResults = ref<HotelSearchItem[]>([]);
const reasonsByHotel = ref<Record<string, string>>({});
const comparison = ref<TravelComparison>();
const loading = ref(false);
const hasSearched = ref(false);
const error = ref<string | null>(null);
let requestSequence = 0;

const modeLabel = computed(() => 'Asistente IA');
const resultsTitle = computed(() => query.value.trim() ? 'Destinos recomendados' : 'Catálogo de destinos');
const showDestinations = computed(() => intent.value !== 'HOTELS');
const showHotels = computed(() => intent.value !== 'DESTINATIONS');
const visibleResultCount = computed(() => (showDestinations.value ? results.value.length : 0) + (showHotels.value ? hotelResults.value.length : 0));

onMounted(() => { searchStore.load(); document.addEventListener('click', closeHistoryOutside); });
onBeforeUnmount(() => document.removeEventListener('click', closeHistoryOutside));
onBeforeRouteLeave(() => searchStore.saveScroll(query.value, window.scrollY));

watch(
  () => route.query.q,
  (routeQuery) => {
    query.value = typeof routeQuery === 'string' ? routeQuery : '';
    void performSearch(query.value);
  },
  { immediate: true },
);

watch(query, (value) => {
  if (!value?.trim()) resetSearchState();
});

const submitSearch = async () => {
  const normalizedQuery = query.value?.trim() ?? '';
  if (route.query.q === normalizedQuery || (!route.query.q && !normalizedQuery)) {
    await performSearch(normalizedQuery);
    return;
  }
  await router.replace({ query: normalizedQuery ? { q: normalizedQuery } : {} });
};

async function performSearch(searchQuery: string) {
  const requestId = ++requestSequence;

  if (!searchQuery?.trim()) {
    resetSearchState();
    return;
  }

  loading.value = true;
  hasSearched.value = true;
  error.value = null;
  explanation.value = '';
  results.value = [];
  detectedFilters.value = [];
  reasonsByDestination.value = {};
  limitations.value = [];

  const saved = searchStore.cached(searchQuery);
  if (saved) {
    applyResponse(saved.response); loading.value = false;
    await nextTick(); window.scrollTo({ top: saved.scrollY }); return;
  }
  try {
    const response = await RecommendationService.search(searchQuery.trim());
    if (requestId !== requestSequence) return;
    applyResponse(response);
    searchStore.remember(searchQuery, response);
  } catch (requestError) {
    if (requestId !== requestSequence) return;
    error.value = requestError instanceof Error
      ? requestError.message
      : 'No se pudo consultar el catálogo. Inténtalo de nuevo en unos instantes.';
  } finally {
    if (requestId === requestSequence) loading.value = false;
  }
}

function resetSearchState() {
  requestSequence++;
  loading.value = false;
  hasSearched.value = false;
  error.value = null;
  explanation.value = '';
  results.value = [];
  hotelResults.value = [];
  detectedFilters.value = [];
  reasonsByDestination.value = {};
  reasonsByHotel.value = {};
  limitations.value = [];
  comparison.value = undefined;
}

function applyResponse(response: RecommendationSearchResponse) {
  explanation.value = response.explanation; results.value = response.destinations ?? []; mode.value = response.mode;
  detectedFilters.value = response.detectedFilters ?? []; reasonsByDestination.value = response.reasonsByDestination ?? {};
  limitations.value = response.limitations ?? []; intent.value = response.intent ?? 'DESTINATIONS'; hotelResults.value = response.hotels ?? [];
  reasonsByHotel.value = response.reasonsByHotel ?? {}; comparison.value = response.comparison;
}

function reasonFor(destination: Destination): string {
  const key = destination.id?.toString() || destination.slug || destination.name?.toLowerCase() || '';
  return reasonsByDestination.value[key] ?? '';
}

const goToDestination = (destination: Destination) => {
  if (destination.slug) router.push({ path: `/destinos/${destination.slug}/hoteles`, query: { from: route.fullPath } });
};

function toHotel(item: HotelSearchItem): Hotel {
  const amenities = new Set(item.amenities);
  return Object.assign(new Hotel(), { id: item.localHotelId, name: item.name, address: item.address, location: item.location, description: item.description, rating: item.rating, imageUrl: item.photos[0], externalUrl: item.offers[0]?.redirectUrl, pricePerNight: item.offers[0]?.pricePerNight?.amount, freeWifi: amenities.has('WiFi'), breakfastIncluded: amenities.has('Desayuno'), pool: amenities.has('Piscina'), parking: amenities.has('Parking'), gym: amenities.has('Gimnasio'), spa: amenities.has('Spa') });
}
function goToHotel(item: HotelSearchItem) {
  const destination = results.value.find((candidate) => candidate.id === item.destinationId);
  if (item.localHotelId != null && destination?.slug) router.push({ path: `/destinos/${destination.slug}/hoteles/${item.localHotelId}`, query: { from: route.fullPath } });
  else if (item.offers[0]?.redirectUrl) window.open(item.offers[0].redirectUrl, '_blank', 'noopener,noreferrer');
}
function reuseSearch(value: string) { query.value = value; historyOpen.value = false; void submitSearch(); }
function closeHistoryOutside(event: MouseEvent) { if (!searchBox.value?.contains(event.target as Node)) historyOpen.value = false; }
</script>

<style scoped>
.search-page {
  max-width: 1200px;
  margin: 0 auto;
  padding: clamp(12px, 4vw, 24px);
}

.search-heading {
  display: flex;
  align-items: flex-end;
  justify-content: space-between;
  gap: 24px;
}

.eyebrow {
  color: rgb(var(--v-theme-primary));
  font-size: 0.78rem;
  font-weight: 800;
  letter-spacing: 0.14em;
  text-transform: uppercase;
}

.page-title {
  font-size: clamp(2rem, 8vw, 3.4rem);
  line-height: 1;
  max-width: 760px;
}

.heading-icon {
  color: rgb(var(--v-theme-primary));
  font-size: clamp(3rem, 10vw, 6rem);
  opacity: 0.16;
}

.search-bar {
  display: flex;
  gap: 12px;
  align-items: center;
  padding: 10px;
  border: 1px solid rgba(var(--v-border-color), var(--v-border-opacity));
  border-radius: 18px;
  background: rgb(var(--v-theme-surface));
  box-shadow: 0 12px 32px rgba(25, 38, 58, 0.08);
}
.search-box { position: relative; }
.history-menu { position: absolute; z-index: 20; top: calc(100% + 6px); left: 0; right: 0; max-height: 360px; overflow-y: auto; }
.history-header { display: flex; align-items: center; justify-content: space-between; padding: 10px 16px 2px; }

.search-field {
  min-width: 0;
  flex: 1;
}

.loading-state {
  display: flex;
  align-items: center;
  gap: 18px;
  min-height: 140px;
  padding: 24px;
  border-radius: 18px;
  background: rgba(var(--v-theme-primary), 0.06);
}

.recommendation-summary {
  border: 1px solid rgba(var(--v-theme-primary), 0.22);
  background: linear-gradient(135deg, rgba(var(--v-theme-primary), 0.1), rgba(var(--v-theme-surface), 0.96));
}

.summary-topline,
.results-heading {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 12px;
}

.filters-panel {
  padding: 16px 18px;
  border-radius: 16px;
  background: rgba(var(--v-theme-surface-variant), 0.45);
}

.recommendation-item {
  display: flex;
  height: 100%;
  flex-direction: column;
}

.recommendation-reason {
  display: flex;
  flex: 1;
  gap: 9px;
  margin: -14px 12px 0;
  padding: 24px 14px 14px;
  border: 1px solid rgba(var(--v-theme-primary), 0.15);
  border-top: 0;
  border-radius: 0 0 16px 16px;
  background: rgb(var(--v-theme-surface));
  color: rgba(var(--v-theme-on-surface), 0.78);
  font-size: 0.88rem;
  line-height: 1.45;
}

@media (max-width: 767px) {
  .heading-icon {
    display: none;
  }

  .search-bar {
    flex-direction: column;
    align-items: stretch;
  }

  .search-bar :deep(.v-btn) {
    width: 100%;
    min-height: 48px;
  }

  .summary-topline,
  .results-heading {
    align-items: flex-start;
    flex-direction: column;
  }
}
</style>
