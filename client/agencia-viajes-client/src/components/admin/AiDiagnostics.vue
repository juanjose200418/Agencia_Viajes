<template>
  <v-card rounded="xl">
    <v-card-title class="d-flex align-center justify-space-between">
      Diagnóstico OpenAI + MCP
      <v-btn icon="mdi-refresh" variant="text" :loading="loading" aria-label="Actualizar diagnósticos" @click="load" />
    </v-card-title>
    <v-alert v-if="error" type="error" variant="tonal" class="ma-4">{{ error }}</v-alert>
    <v-table v-else density="comfortable">
      <thead><tr><th>Fecha</th><th>Resultado</th><th>Modelo</th><th>Herramientas MCP</th><th>Tokens</th><th>Coste estimado</th><th>Tiempo</th></tr></thead>
      <tbody>
        <tr v-for="entry in entries" :key="entry.diagnosticId">
          <td>{{ new Date(entry.recordedAt).toLocaleString('es-ES') }}</td>
          <td><v-chip :color="entry.outcome === 'SUCCESS' ? 'success' : 'error'" size="small">{{ entry.outcome }}</v-chip></td>
          <td>{{ entry.provider }} / {{ entry.model }}<div class="text-caption">{{ entry.providerRequestIds.join(', ') || 'ID no facilitado' }}</div></td>
          <td>{{ entry.tools.join(', ') || 'Ninguna' }}</td>
          <td>{{ entry.totalTokens }} ({{ entry.promptTokens }} + {{ entry.completionTokens }})</td>
          <td>{{ entry.estimatedCostUsd == null ? 'No disponible' : `$${entry.estimatedCostUsd.toFixed(6)}` }}</td>
          <td>{{ entry.executionTimeMillis }} ms</td>
        </tr>
        <tr v-if="!entries.length"><td colspan="7" class="text-center pa-6">Todavía no hay ejecuciones registradas.</td></tr>
      </tbody>
    </v-table>
  </v-card>
</template>

<script lang="ts" setup>
import { onMounted, ref } from 'vue';
import api from '../../services/api';

interface AiDiagnostic {
  diagnosticId: string; recordedAt: string; outcome: string; provider: string; model: string;
  providerRequestIds: string[]; tools: string[]; promptTokens: number; completionTokens: number;
  totalTokens: number; estimatedCostUsd?: number; executionTimeMillis: number;
}
const entries = ref<AiDiagnostic[]>([]);
const loading = ref(false);
const error = ref('');
async function load() {
  loading.value = true; error.value = '';
  try { entries.value = (await api.get<AiDiagnostic[]>('/admin/ai/diagnostics')).data; }
  catch { error.value = 'No se pudieron cargar los diagnósticos de IA.'; }
  finally { loading.value = false; }
}
onMounted(load);
</script>
