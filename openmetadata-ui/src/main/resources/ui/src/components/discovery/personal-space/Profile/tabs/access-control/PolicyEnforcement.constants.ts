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
  Brackets,
  Ontology,
  Search,
} from '@openmetadata/ui-core-components/icons';
import { FC } from 'react';
import type { PolicyEnforcementSurface } from '../../../../../../rest/rbacPreferencesAPI';

export interface PolicyEnforcementRow {
  descriptionKey: string;
  icon: FC<{ className?: string }>;
  scope: string[];
  surface: PolicyEnforcementSurface;
  titleKey: string;
}

/** The surfaces of `/v1/rbac/preferences`, in the order Access Control lists them. */
export const POLICY_ENFORCEMENT_ROWS: PolicyEnforcementRow[] = [
  {
    surface: 'search',
    icon: Search,
    titleKey: 'label.search',
    descriptionKey: 'message.policy-enforcement-search-description',
    scope: ['/api/v1/search/query', '/api/v1/search/suggest'],
  },
  {
    surface: 'knowledgeGraph',
    icon: Ontology,
    titleKey: 'label.knowledge-graph',
    descriptionKey: 'message.policy-enforcement-knowledge-graph-description',
    scope: ['POST /api/v1/rdf/sparql/agent', 'MCP sparql_query'],
  },
  {
    surface: 'listApis',
    icon: Brackets,
    titleKey: 'label.list-api-plural',
    descriptionKey: 'message.policy-enforcement-list-apis-description',
    scope: ['GET /api/v1/tables', '/dashboards', '/topics', '…'],
  },
];
