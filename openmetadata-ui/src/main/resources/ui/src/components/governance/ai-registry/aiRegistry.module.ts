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

import {
  CpuChip01,
  LayoutGrid01,
  MessageTextSquare01,
  MlModel,
  Server01,
  Sparkle,
  Stars01,
} from '@openmetadata/ui-core-components/icons';
import { ROUTES } from '../../../constants/constants';
import { EntityType } from '../../../enums/entity.enum';
import {
  AppModule,
  IconComponent,
  SubNavItem,
} from '../../../interface/app-module.interface';

const typeFilterItem = (
  type: string,
  labelKey: string,
  icon: IconComponent,
  activePaths?: string[]
): SubNavItem => ({
  key: type,
  icon,
  labelKey,
  path: `${ROUTES.AI_REGISTRY}?type=${type}`,
  activePaths,
});

// A detail URL names its entity type, so it keeps that type's item active.
// Agents and plain applications share `aiApplication` detail URLs, so those
// fall back to "All assets" rather than guessing the subtype.
const typeItem = (type: EntityType, labelKey: string, icon: IconComponent) =>
  typeFilterItem(type, labelKey, icon, [`${ROUTES.AI_REGISTRY}/${type}`]);

/**
 * AI Registry module. Its routes are served by the shell's page-table
 * fallback; the sub-nav browses the registry through the same `type` query
 * filter the registry page reads and writes.
 */
export const aiRegistryModule: AppModule = {
  id: 'ai-registry',
  // After Context Center (80): ADR:2026-12-21-context-center-stays-in-collates-visible-ai-mode-sidebar
  navOrder: 82,
  labelKey: 'label.ai-registry',
  icon: CpuChip01,
  prefix: ROUTES.AI_REGISTRY,
  defaultPath: ROUTES.AI_REGISTRY,
  routes: [],
  subNav: {
    key: 'ai-registry',
    titleKey: 'label.ai-registry',
    rootPath: ROUTES.AI_REGISTRY,
    resolveHref(path, pathname, search) {
      if (pathname.replace(/\/$/, '') !== ROUTES.AI_REGISTRY) {
        return path;
      }

      const params = new URLSearchParams(search);
      const type = new URLSearchParams(path.split('?')[1]).get('type');
      if (type) {
        params.set('type', type);
      } else {
        params.delete('type');
      }
      params.delete('page');

      const query = params.toString();

      return query ? `${ROUTES.AI_REGISTRY}?${query}` : ROUTES.AI_REGISTRY;
    },
    sections: [
      {
        items: [
          {
            key: 'all',
            icon: LayoutGrid01,
            labelKey: 'label.all-asset-plural',
            path: ROUTES.AI_REGISTRY,
          },
          typeFilterItem('agent', 'label.ai-agent-plural', Sparkle),
          typeFilterItem(
            EntityType.AI_APPLICATION,
            'label.ai-application-plural',
            CpuChip01
          ),
          typeItem(EntityType.LLM_MODEL, 'label.llm-model-plural', MlModel),
          typeItem(EntityType.MCP_SERVER, 'label.mcp-server-plural', Server01),
          typeItem(
            EntityType.PROMPT_TEMPLATE,
            'label.prompt-template-plural',
            MessageTextSquare01
          ),
          typeItem(EntityType.AI_SKILL, 'label.ai-skill-plural', Stars01),
        ],
      },
    ],
  },
};

export const getRegistryBrowseLabel = (type?: string) =>
  aiRegistryModule.subNav?.sections[0].items.find((item) => item.key === type)
    ?.labelKey ?? 'label.all-asset-plural';
