<script setup>
import '@/assets/styles/lineage-components.scss';
import { ref, provide, onMounted, onBeforeUnmount } from 'vue';
import { createImportState, importKey } from '@/utils/lineage/import-state.js';
import { LineageImportController } from '@/utils/lineage/controllers/import.js';
import ImportDialog from '@/components/Lineage/importDialog.vue';
const props = defineProps({
  standalone: Boolean,
  initializeOnOpen: Boolean,
  applicationOnly: Boolean,
  showHistory: Boolean,
  initialData: {
    type: Object,
    default: null,
  },
  defaultApplication: {
    type: String,
    default: '',
  },
  buttonText: {
    type: String,
    default: '＋ 导入 JSON',
  },
});
const emit = defineEmits(['error', 'submitted', 'finished']);
const root = ref(null);
const context = createImportState();
provide(importKey, context);
let controller;
let initialization;
function initialize() {
  if (controller && !initialization) {
    initialization = controller.init(props.initialData);
  }
  return initialization;
}
function run(action) {
  return async (...args) => {
    try {
      return await action(...args);
    } catch (error) {
      controller?.showError(error);
      emit('error', error);
    }
  };
}
const close = () => {
  if (!props.standalone) {
    root.value?.querySelector('#import-dialog')?.close();
  }
};
const open = run(async () => {
  await initialize();
  if (!root.value || !controller) {
    return;
  }
  if (!controller.applicationMode && props.defaultApplication && !controller.session && !controller.busy) {
    root.value.querySelector('#import-line').value = props.defaultApplication;
  }
  if (!props.standalone) {
    root.value.querySelector('#import-dialog').showModal();
  }
});
Object.assign(context.actions, {
  close,
  chooseFiles: run((event) => controller.choose(event)),
  importFiles: run(() => controller.start(false)),
});
onMounted(() => {
  controller = new LineageImportController(root.value, props.applicationOnly);
  controller.onSubmitted = (id) => emit('submitted', id);
  controller.onFinished = (id) => emit('finished', id);
  if (props.standalone || !props.initializeOnOpen) {
    initialize();
  }
});
onBeforeUnmount(() => {
  controller?.dispose();
  close();
});
defineExpose({
  open,
  close,
  ready: async () => initialize(),
  isBusy: () => Boolean(controller?.busy),
});
</script>

<template>
  <div ref="root" class="lineage-feature" :class="standalone ? 'import-page' : 'lineage-import-control'">
    <slot v-if="!standalone" name="trigger" :open="open">
      <button type="button" id="import-open" class="primary" @click="open">{{ buttonText }}</button>
    </slot>
    <ImportDialog :standalone="standalone" :show-history="showHistory" />
  </div>
</template>
