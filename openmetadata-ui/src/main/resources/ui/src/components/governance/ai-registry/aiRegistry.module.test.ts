/*
 *  Copyright 2026 Collate.
 *  Licensed under the Apache License, Version 2.0 (the "License");
 *  you may not use this file except in compliance with the License.
 *  You may obtain a copy of the License at
 *  http://www.apache.org/licenses/LICENSE-2.0
 *  Unless required by applicable law or agreed to in writing, software
 *  distributed under the License is distributed on an "AS IS" BASIS,
 *  WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 *  See the License for the specific language governing permissions and
 *  limitations under the License.
 */

import { readRegistryFilters } from '../../../pages/governance/ai-registry/RegistryBrowse.utils';
import { resolveActiveSubNavKey } from '../../platform/ai-shell/Sidebar/navConfig';
import { matchModuleByPathname } from '../../platform/ai-shell/state/useActiveModule';
import { aiRegistryModule } from './aiRegistry.module';

const sections = aiRegistryModule.subNav?.sections ?? [];
const items = sections.flatMap((section) => section.items);

const activeKey = (url: string) => {
  const [pathname, search = ''] = url.split('?');

  return resolveActiveSubNavKey(sections, pathname, undefined, `?${search}`);
};

describe('aiRegistryModule', () => {
  it('owns the registry namespace so entering it opens its sub-nav', () => {
    expect(matchModuleByPathname('/ai-registry', [aiRegistryModule])).toBe(
      'ai-registry'
    );
    expect(
      matchModuleByPathname('/ai-registry/llmModel/gpt', [aiRegistryModule])
    ).toBe('ai-registry');
    expect(aiRegistryModule.subNav?.titleKey).toBe('label.ai-registry');
  });

  it('links every type item to a filter the registry page applies', () => {
    const types = items
      .filter((item) => item.key !== 'all')
      .map((item) => {
        const [, query] = (item.path ?? '').split('?');

        return readRegistryFilters(new URLSearchParams(query)).type;
      });

    expect(types).toEqual([
      'agent',
      'aiApplication',
      'llmModel',
      'mcpServer',
      'promptTemplate',
      'aiSkill',
    ]);
    expect(items.every((item) => item.icon && !item.intent)).toBe(true);
  });

  it('marks the item that matches the current type filter', () => {
    expect(activeKey('/ai-registry')).toBe('all');
    expect(activeKey('/ai-registry?domain=Finance')).toBe('all');
    expect(activeKey('/ai-registry?type=agent&view=cards')).toBe('agent');
    expect(activeKey('/ai-registry?type=aiApplication')).toBe('aiApplication');
    expect(activeKey('/ai-registry?type=llmModel&page=2')).toBe('llmModel');
  });

  it('keeps a detail page on its type, falling back to all for applications', () => {
    expect(activeKey('/ai-registry/mcpServer/github')).toBe('mcpServer');
    expect(activeKey('/ai-registry/aiSkill/review/versions')).toBe('aiSkill');
    expect(activeKey('/ai-registry/aiApplication/support-bot')).toBe('all');
  });
});
