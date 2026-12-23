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

import type { PersonaPreviewPage } from '../../components/platform/persona/PersonaCustomizeApp/PersonaCustomizeApp.types';
import { PageType } from '../../generated/system/ui/page';
import { ROUTES } from '../constants';
import { VIEW_MODE_PAGE } from './personaAppLayout.constants';

/** Pages the visual customize mode can open, by the route of the real page. */
export const PERSONA_PREVIEW_PAGES: PersonaPreviewPage[] = [
  { kind: 'home', path: ROUTES.HOME },
  {
    kind: 'layout',
    path: ROUTES.DATA_MARKETPLACE,
    pageType: PageType.DataMarketplace,
  },
  {
    kind: 'listing',
    path: ROUTES.DOMAIN,
    titleKey: 'label.domain-plural',
    descriptionKey: 'message.domain-description',
    pageTypes: [PageType.Domain],
    viewModePage: VIEW_MODE_PAGE.Domains,
    columns: [{ id: 'domainType', labelKey: 'label.domain-type' }],
  },
  {
    kind: 'listing',
    path: ROUTES.DATA_PRODUCT,
    titleKey: 'label.data-product-plural',
    descriptionKey: 'message.data-product-description',
    pageTypes: [PageType.DataProduct],
    viewModePage: VIEW_MODE_PAGE.DataProducts,
  },
  {
    kind: 'listing',
    path: ROUTES.GLOSSARY,
    titleKey: 'label.glossary-plural',
    pageTypes: [PageType.Glossary, PageType.GlossaryTerm],
    columns: [{ id: 'type', labelKey: 'label.type' }],
  },
  {
    kind: 'listing',
    path: ROUTES.METRICS,
    titleKey: 'label.metric-plural',
    descriptionKey: 'message.metric-description',
    pageTypes: [PageType.Metric],
  },
  {
    kind: 'listing',
    path: ROUTES.EXPLORE,
    titleKey: 'label.explore',
    pageTypes: [
      PageType.Table,
      PageType.Dashboard,
      PageType.DashboardDataModel,
      PageType.Chart,
      PageType.Topic,
      PageType.Pipeline,
      PageType.MlModel,
      PageType.Container,
      PageType.Database,
      PageType.DatabaseSchema,
      PageType.StoredProcedure,
      PageType.SearchIndex,
      PageType.APICollection,
      PageType.APIEndpoint,
      PageType.Directory,
      PageType.File,
      PageType.Spreadsheet,
      PageType.Worksheet,
    ],
    columns: [{ id: 'type', labelKey: 'label.type' }],
  },
];
