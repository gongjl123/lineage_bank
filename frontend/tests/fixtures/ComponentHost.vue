<script setup>
import { ref } from 'vue';
import { LineageImport, LineageTableViewer, LineageSummary } from '../../src/components/index.js';

const tableName = ref('FIRST'), visible = ref(true), opened = ref('');
</script>

<template>
  <div>
    <input id="host-table" v-model="tableName" aria-label="Host table" />
    <button id="host-toggle" @click="visible = !visible">Toggle components</button>
    <output id="host-opened">{{ opened }}</output>
    <section v-if="visible" id="host-import"><LineageImport /></section>
    <section v-if="visible" id="host-summary"><LineageSummary :table-name="tableName" belong-app="APP" schema="S" @open-lineage="opened = $event.table_name" /></section>
    <section v-if="visible" id="host-viewer"><LineageTableViewer :table-name="tableName" belong-app="APP" schema="S" height="600px" /></section>
    <section id="host-second"><LineageTableViewer table-name="SECOND" belong-app="APP" schema="S" height="600px" /></section>
  </div>
</template>
