<template>
  <div class="list-hotel-page">
    <h1 class="page-title mb-2">Buscar hoteles por destino</h1>
    <p class="text-subtitle-1 mb-6 text-medium-emphasis">
      Selecciona un destino, fechas y huéspedes para consultar alojamientos.
    </p>

    <v-select
      v-model="selectedDestinationId"
      :items="destinations"
      item-title="name"
      item-value="id"
      label="Selecciona un destino"
      clearable
      density="comfortable"
      variant="outlined"
      class="mb-4"
      @update:model-value="clearResults"
    />

    <v-card v-if="selectedDestinationId" rounded="xl" variant="tonal" class="mb-4">
      <v-card-text>
        <v-row>
          <v-col cols="12" sm="6" md="3">
            <v-text-field v-model="checkIn" label="Entrada" type="date" :min="today" variant="outlined" hide-details />
          </v-col>
          <v-col cols="12" sm="6" md="3">
            <v-text-field v-model="checkOut" label="Salida" type="date" :min="checkIn" variant="outlined" hide-details />
          </v-col>
          <v-col cols="6" md="2">
            <v-text-field v-model.number="adults" label="Adultos" type="number" min="1" max="30" variant="outlined" hide-details />
          </v-col>
          <v-col cols="6" md="2">
            <v-text-field v-model.number="rooms" label="Habitaciones" type="number" min="1" max="10" variant="outlined" hide-details />
          </v-col>
          <v-col cols="12" md="2">
            <v-select v-model="childrenCount" :items="[0, 1, 2, 3, 4]" label="Niños" variant="outlined" hide-details />
          </v-col>
          <v-col v-for="(_, index) in childrenAges" :key="index" cols="6" sm="3" md="2">
            <v-select v-model="childrenAges[index]" :items="childAgeOptions" :label="`Edad niño ${index + 1}`" variant="outlined" hide-details />
          </v-col>
          <v-col cols="12">
            <v-btn color="primary" size="large" prepend-icon="mdi-magnify" :loading="loading" @click="searchHotels">
              Buscar disponibilidad
            </v-btn>
          </v-col>
        </v-row>
      </v-card-text>
    </v-card>

    <v-alert v-if="response" :type="response.mode === 'LIVE' ? 'success' : 'warning'" variant="tonal" class="mb-4">
      <strong>{{ modeLabel }}</strong>
      <div v-for="limitation in response.limitations" :key="limitation" class="text-body-2">{{ limitation }}</div>
      <div v-if="response.unavailableProviders.length" class="text-body-2">
        Proveedores no disponibles: {{ response.unavailableProviders.join(', ') }}
      </div>
    </v-alert>

    <v-card v-if="response" rounded="xl" variant="tonal" class="mb-4">
      <v-card-text>
        <v-row>
          <v-col cols="12" md="5">
            <v-text-field v-model="hotelSearch" label="Buscar por nombre o ubicación" prepend-inner-icon="mdi-magnify" variant="outlined" clearable hide-details />
          </v-col>
          <v-col cols="6" md="3">
            <v-text-field v-model.number="maxPrice" label="Precio máximo por noche" type="number" variant="outlined" clearable hide-details />
          </v-col>
          <v-col cols="6" md="2">
            <v-text-field v-model.number="minRating" label="Puntuación mínima" type="number" min="0" max="10" step="0.1" variant="outlined" clearable hide-details />
          </v-col>
          <v-col cols="12" md="2">
            <v-select v-model="serviceFilter" :items="serviceOptions" label="Servicio" variant="outlined" hide-details />
          </v-col>
        </v-row>
        <div class="mt-3 text-caption text-medium-emphasis">{{ filteredHotels.length }} hoteles encontrados</div>
      </v-card-text>
    </v-card>

    <v-alert v-if="error" type="error" class="mb-4">{{ error }}</v-alert>

    <v-row v-if="filteredHotels.length">
      <v-col v-for="result in filteredHotels" :key="result.item.id" cols="12" sm="6" md="4">
        <HotelCard :hotel="result.hotel" :offer="result.item.offers[0]" />
      </v-col>
    </v-row>

    <template v-if="response">
      <p v-if="filteredHotels.length === 0 && !error" class="mt-4">No hay hoteles que coincidan con los filtros.</p>
      <div class="mt-4">
        <v-btn color="primary" append-icon="mdi-arrow-right" @click="goToDetail">
          Ver hoteles y vuelos de este destino
        </v-btn>
      </div>
    </template>

    <p v-if="destinations.length === 0 && !error">No hay destinos disponibles.</p>
  </div>
</template>

<script lang="ts" setup>
import { ref, computed, onMounted, watch } from 'vue';
import { useRouter } from 'vue-router';
import HotelService from '../services/HotelService';
import CachedDataService from '../services/CachedDataService';
import { Hotel } from '../models/Hotel';
import { Destination } from '../models/Destination';
import type { HotelSearchItem, HotelSearchResponse } from '../models/HotelSearch';
import HotelCard from '../components/cards/HotelCard.vue';

const router = useRouter();

const destinations = ref<Destination[]>([]);
const selectedDestinationId = ref<number | null>(null);
const response = ref<HotelSearchResponse | null>(null);
const error = ref<string | null>(null);
const loading = ref(false);
const hotelSearch = ref('');
const maxPrice = ref<number | undefined>();
const minRating = ref<number | undefined>();
const serviceFilter = ref('all');
const serviceOptions = [
  { title: 'Todos los servicios', value: 'all' },
  { title: 'WiFi', value: 'freeWifi' },
  { title: 'Desayuno', value: 'breakfastIncluded' },
  { title: 'Piscina', value: 'pool' },
  { title: 'Parking', value: 'parking' },
  { title: 'Gimnasio', value: 'gym' },
  { title: 'Spa', value: 'spa' },
];
const today = formatLocalDate(0);
const checkIn = ref(formatLocalDate(1));
const checkOut = ref(formatLocalDate(4));
const adults = ref(2);
const rooms = ref(1);
const childrenCount = ref(0);
const childrenAges = ref<number[]>([]);
const childAgeOptions = Array.from({ length: 18 }, (_, age) => age);

const selectedDestination = computed(() =>
  destinations.value.find((d) => d.id === selectedDestinationId.value),
);
const modeLabel = computed(() => ({
  DEMO: 'Modo demostración',
  LIVE: 'Consulta en tiempo real',
  PARTIAL: 'Comparación parcial',
})[response.value?.mode ?? 'DEMO']);
let searchSequence = 0;

const filteredHotels = computed(() => {
  const term = hotelSearch.value.trim().toLowerCase();
  return (response.value?.hotels ?? []).map((item) => ({ item, hotel: toHotel(item) })).filter(({ item, hotel }) => {
    const offer = item.offers[0];
    const matchesSearch = !term || [hotel.name, hotel.location, hotel.description]
      .filter(Boolean)
      .join(' ')
      .toLowerCase()
      .includes(term);
    const matchesPrice = maxPrice.value == null || (offer?.pricePerNight?.amount ?? Number.MAX_SAFE_INTEGER) <= maxPrice.value;
    const matchesRating = minRating.value == null || (hotel.rating ?? 0) >= minRating.value;
    const matchesService = serviceFilter.value === 'all' || item.amenities.includes(serviceLabel(serviceFilter.value));
    return matchesSearch && matchesPrice && matchesRating && matchesService;
  });
});

watch(childrenCount, (count) => {
  childrenAges.value = Array.from({ length: count }, (_, index) => childrenAges.value[index] ?? 8);
});

onMounted(async () => {
  try {
    destinations.value = await CachedDataService.getDestinations();
  } catch (err) {
    error.value = err instanceof Error ? err.message : 'Error al cargar destinos';
  }
});

const searchHotels = async () => {
  const destinationId = selectedDestinationId.value;
  if (!destinationId) {
    return;
  }
  if (!checkIn.value || !checkOut.value) {
    error.value = 'Selecciona las fechas de entrada y salida.';
    return;
  }
  error.value = null;
  loading.value = true;
  const sequence = ++searchSequence;
  try {
    const result = await HotelService.search({
      destinationId,
      checkIn: checkIn.value,
      checkOut: checkOut.value,
      adults: adults.value,
      childrenAges: childrenAges.value,
      rooms: rooms.value,
      currency: 'EUR',
    });
    if (sequence === searchSequence) response.value = result;
  } catch (err) {
    if (sequence !== searchSequence) return;
    error.value = err instanceof Error ? err.message : 'Error al cargar hoteles';
    response.value = null;
  } finally {
    if (sequence === searchSequence) loading.value = false;
  }
};

const clearResults = () => {
  searchSequence++;
  response.value = null;
  error.value = null;
  loading.value = false;
};

function toHotel(item: HotelSearchItem): Hotel {
  const amenities = new Set(item.amenities);
  return Object.assign(new Hotel(), {
    id: item.localHotelId,
    name: item.name,
    address: item.address,
    location: item.location,
    description: item.description,
    rating: item.rating,
    imageUrl: item.photos[0],
    externalUrl: item.offers[0]?.redirectUrl,
    pricePerNight: item.offers[0]?.pricePerNight?.amount,
    cancellationPolicy: item.offers[0]?.cancellationPolicy,
    freeWifi: amenities.has('WiFi'),
    breakfastIncluded: amenities.has('Desayuno'),
    pool: amenities.has('Piscina'),
    parking: amenities.has('Parking'),
    gym: amenities.has('Gimnasio'),
    spa: amenities.has('Spa'),
  });
}

function serviceLabel(value: string): string {
  return ({
    freeWifi: 'WiFi',
    breakfastIncluded: 'Desayuno',
    pool: 'Piscina',
    parking: 'Parking',
    gym: 'Gimnasio',
    spa: 'Spa',
  } as Record<string, string>)[value] ?? value;
}

function formatLocalDate(daysFromToday: number): string {
  const date = new Date();
  date.setDate(date.getDate() + daysFromToday);
  const year = date.getFullYear();
  const month = String(date.getMonth() + 1).padStart(2, '0');
  const day = String(date.getDate()).padStart(2, '0');
  return `${year}-${month}-${day}`;
}

const goToDetail = () => {
  const slug = selectedDestination.value?.slug;
  if (slug) {
    router.push(`/destinos/${slug}/hoteles`);
  }
};

</script>

<style scoped>
.list-hotel-page {
  max-width: 1200px;
  margin: 0 auto;
  padding: clamp(12px, 4vw, 20px);
}

.page-title {
  font-size: clamp(1.8rem, 8vw, 2.5rem);
  line-height: 1.1;
}

.hotel-card {
  height: 100%;
  display: flex;
  flex-direction: column;
  transition: transform 0.2s ease, box-shadow 0.2s ease;
}

.hotel-card:hover {
  transform: translateY(-4px);
  box-shadow: 0 12px 28px rgba(0, 0, 0, 0.25) !important;
}

.card-img {
  border-radius: 16px 16px 0 0;
  position: relative;
  height: clamp(190px, 48vw, 220px);
}

.hotel-card :deep(.v-card-text) {
  flex: 1;
}

.access-btn {
  width: 100%;
  min-height: 44px;
}

.img-overlay {
  position: absolute;
  inset: 0;
  background: linear-gradient(to top, rgba(0, 0, 0, 0.25), transparent);
}

@media (min-width: 768px) {
  .card-img {
    height: 190px;
  }

  .access-btn {
    width: auto;
    min-width: 132px;
    margin-left: auto;
  }
}
</style>
