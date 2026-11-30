/**
 * Copyright 2026 SmartMetadata authors.
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *     http://www.apache.org/licenses/LICENSE-2.0
 */
import { type Ref, ref, watch } from 'vue';
import { useRoute, useRouter } from 'vue-router';
import {
  isOfficialGlossaryRouteName,
  officialTabFromParam,
} from '@/composables/glossaryTabs';

/**
 * Keeps a glossary or term tab in sync with official
 * `/glossary/:fqn/:tab` (and subtab) URL segments. Product id routes
 * without a tab param keep the tab in component state only.
 */
export function useOfficialGlossaryTab(
  defaultTab: string,
  aliases: Record<string, string>,
): { activeTab: Ref<string> } {
  const route = useRoute();
  const router = useRouter();
  const activeTab = ref(officialTabFromParam(route.params.tab, aliases, defaultTab));

  watch(
    () => [route.params.tab, route.params.fqn, route.name] as const,
    () => {
      if (!isOfficialGlossaryRouteName(route.name)) {
        return;
      }
      const next = officialTabFromParam(route.params.tab, aliases, defaultTab);
      if (next !== activeTab.value) {
        activeTab.value = next;
      }
    },
  );

  watch(activeTab, (tab) => {
    if (!isOfficialGlossaryRouteName(route.name)) {
      return;
    }
    const fqn = route.params.fqn;
    if (typeof fqn !== 'string' || !fqn) {
      return;
    }
    const current = officialTabFromParam(route.params.tab, aliases, defaultTab);
    if (current === tab) {
      return;
    }
    void router.replace({
      name: 'glossary-official-tab',
      params: { fqn, tab },
    });
  });

  return { activeTab };
}
