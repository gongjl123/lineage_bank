<script setup>
import LineageImport from '@/components/Lineage/lineageImport.vue';

defineProps({ showHistory: Boolean });
const emit = defineEmits(['submitted', 'finished', 'error']);
</script>

<template>
  <LineageImport
    initialize-on-open
    application-only
    :show-history="showHistory"
    button-text="＋ 新建导入"
    @submitted="emit('submitted', $event)"
    @finished="emit('finished', $event)"
    @error="emit('error', $event)"
  >
    <template v-if="$slots.trigger" #trigger="{ open }">
      <slot name="trigger" :open="open" />
    </template>
  </LineageImport>
</template>
