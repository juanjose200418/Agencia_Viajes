<template>
  <div class="user-management">
    <UserManager :can-delete-users="isSuperAdmin" :can-assign-super-admin="isSuperAdmin" />
  </div>
</template>

<script lang="ts" setup>
import { storeToRefs } from 'pinia';
import UserManager from '../components/admin/UserManager.vue';
import { useAuthStore } from '../stores/auth';

const { isSuperAdmin } = storeToRefs(useAuthStore());
</script>

<style scoped>
.user-management {
  max-width: 1280px;
  margin: 0 auto;
  padding: clamp(12px, 4vw, 20px);
}
</style>
