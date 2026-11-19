import { shallowReactive } from 'vue';
export const importKey = Symbol('lineage-import');
export function createImportState() {
  return {
    actions: shallowReactive({}),
  };
}
