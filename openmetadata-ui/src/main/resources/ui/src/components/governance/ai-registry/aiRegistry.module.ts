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

import { CpuChip01 } from '@openmetadata/ui-core-components/icons';
import { ROUTES } from '../../../constants/constants';
import { AppModule } from '../../../interface/app-module.interface';

/**
 * AI Registry module. Its routes are served by the shell's page-table
 * fallback. It has no sub-nav: the registry page's type filter already
 * browses by asset type.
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
};
