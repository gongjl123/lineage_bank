<script setup>
import '@/assets/styles/lineage-components.scss';
import asset from '@/utils/lineage/services/asset-context.js';
defineProps({
  resolution: Object,
});
defineEmits(['choose', 'page']);
</script>

<template>
  <div v-if="resolution && resolution.status !== 'unique'">
    <h2>{{ resolution.status === 'not_found' ? '未找到对应的血缘表' : '请选择要查看的同名表' }}</h2>
    <p>
      {{
        resolution.status === 'not_found'
          ? '请核对英文表名和已填写的应用、schema；未填写的条件不会限制查询。'
          : '共匹配 ' + resolution.total + ' 张表，请按应用和 schema 选择。'
      }}
    </p>
    <button
      type="button"
      v-for="node in resolution.items"
      :key="node.id"
      class="asset-candidate"
      @click="$emit('choose', node)"
    >
      <strong>{{ asset.label(node) }}</strong
      ><span>应用：{{ node.application || '未记录' }}　schema：{{ node.schema || node.namespace || '未记录' }}</span>
    </button>
    <div v-if="resolution.status === 'ambiguous'" class="asset-pager">
      <button
        type="button"
        :disabled="resolution.offset === 0"
        @click="$emit('page', Math.max(0, resolution.offset - resolution.limit))"
      >
        上一页
      </button>
      <span
        >{{ Math.floor(resolution.offset / resolution.limit) + 1 }} /
        {{ Math.ceil(resolution.total / resolution.limit) }}</span
      >
      <button
        type="button"
        :disabled="resolution.offset + resolution.limit >= resolution.total"
        @click="$emit('page', resolution.offset + resolution.limit)"
      >
        下一页
      </button>
    </div>
  </div>
</template>
