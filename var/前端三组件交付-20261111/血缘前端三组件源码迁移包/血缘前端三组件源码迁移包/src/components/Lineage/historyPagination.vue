<script setup>
import { computed, ref, watch } from 'vue';

const props = defineProps({
  page: { type: Number, required: true },
  pageSize: { type: Number, required: true },
  total: { type: Number, required: true },
  label: { type: String, required: true },
});
const emit = defineEmits(['update:page', 'update:pageSize']);
const sizes = [10, 20, 30, 40, 50, 100];
const last = computed(() => Math.max(1, Math.ceil(props.total / props.pageSize)));
const jump = ref(String(props.page));
const pages = computed(() => {
  if (last.value <= 7) {
    return Array.from({ length: last.value }, (_, index) => index + 1);
  }
  const start = Math.min(Math.max(2, props.page - 2), last.value - 5);
  const visible = [1];
  if (start > 2) {
    visible.push('before');
  }
  for (let number = start; number < start + 5; number++) {
    visible.push(number);
  }
  if (start + 5 < last.value) {
    visible.push('after');
  }
  visible.push(last.value);
  return visible;
});
watch(() => props.page, (value) => {
  jump.value = String(value);
});
function goToPage() {
  const numeric = Number(jump.value);
  let next = props.page;
  if (String(jump.value).trim() && Number.isSafeInteger(numeric)) {
    next = Math.max(1, Math.min(numeric, last.value));
  }
  jump.value = String(next);
  emit('update:page', next);
}
function resize(event) {
  emit('update:pageSize', Number(event.target.value));
  emit('update:page', 1);
}
</script>

<template>
  <nav class="history-pagination" :aria-label="label">
    <span>共 {{ total }} 条</span>
    <select :value="pageSize" aria-label="每页条数" @change="resize">
      <option v-for="size in sizes" :key="size" :value="size">{{ size }}条/页</option>
    </select>
    <div class="history-pages">
      <button type="button" aria-label="上一页" :disabled="page <= 1" @click="emit('update:page', page - 1)">‹</button>
      <template v-for="number in pages" :key="number">
        <button v-if="typeof number === 'number'" type="button" :aria-label="'第 ' + number + ' 页'"
          :aria-current="number === page ? 'page' : undefined" @click="emit('update:page', number)">{{ number }}</button>
        <span v-else aria-hidden="true">…</span>
      </template>
      <button type="button" aria-label="下一页" :disabled="page >= last" @click="emit('update:page', page + 1)">›</button>
    </div>
    <form @submit.prevent="goToPage"><label>前往 <input v-model="jump" aria-label="跳转页码" inputmode="numeric" @change="goToPage" /> 页</label></form>
  </nav>
</template>
