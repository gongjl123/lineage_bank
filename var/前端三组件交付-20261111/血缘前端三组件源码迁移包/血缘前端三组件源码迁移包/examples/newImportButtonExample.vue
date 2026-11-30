<script setup>
import { ref } from 'vue';
import NewImportButton from '@/components/Lineage/newImportButton.vue';

const submittedJob = ref('');
const finishedJob = ref('');
</script>

<template>
  <section aria-label="新建导入接入示例">
    <NewImportButton @submitted="submittedJob = $event" @finished="finishedJob = $event">
      <template #trigger="{ open }">
        <button type="button" class="primary" @click="open">新建导入</button>
      </template>
    </NewImportButton>
    <p v-if="submittedJob">已提交任务：{{ submittedJob }}</p>
    <p v-if="finishedJob && finishedJob === submittedJob">任务已结束：{{ finishedJob }}</p>
  </section>
</template>
