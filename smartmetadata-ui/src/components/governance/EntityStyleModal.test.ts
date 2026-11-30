import { mount, flushPromises } from '@vue/test-utils';
import { describe, expect, it, vi } from 'vitest';
import { createI18n } from 'vue-i18n';
import { nextTick, ref } from 'vue';
import EntityStyleModal from './EntityStyleModal.vue';

function mountModal() {
  const open = ref(true);
  const i18n = createI18n({
    legacy: false,
    locale: 'en-US',
    messages: {
      'en-US': {
        label: {
          'edit-entity': 'Edit {entity}',
          style: 'Style',
          save: 'Save',
          color: 'Color',
          'icon-url': 'Icon URL',
        },
      },
    },
  });
  const onSave = vi.fn();
  const wrapper = mount(EntityStyleModal, {
    props: {
      open: open.value,
      style: { color: '#005587', iconURL: 'https://example.com/icon.svg' },
      'onUpdate:open': (value: boolean) => {
        open.value = value;
      },
      onSave,
    },
    global: { plugins: [i18n] },
  });
  return { wrapper, onSave, open };
}

describe('EntityStyleModal', () => {
  it('saves official color and iconURL fields', async () => {
    const { wrapper, onSave } = mountModal();
    await flushPromises();
    const color = wrapper.find('[data-testid="style-color-input"]');
    const icon = wrapper.find('[data-testid="style-icon-url-input"]');
    expect((color.element as HTMLInputElement).value).toBe('#005587');
    await color.setValue('#111111');
    await icon.setValue('https://example.com/next.svg');
    await wrapper.find('.ant-modal-footer .ant-btn-primary').trigger('click');
    await nextTick();
    expect(onSave).toHaveBeenCalledWith({
      color: '#111111',
      iconURL: 'https://example.com/next.svg',
    });
    wrapper.unmount();
  });
});
