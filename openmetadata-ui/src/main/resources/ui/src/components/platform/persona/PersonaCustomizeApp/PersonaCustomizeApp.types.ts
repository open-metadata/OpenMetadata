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

import type { ViewModePage } from '../../../../constants/platform/personaAppLayout.constants';
import type { DataProduct } from '../../../../generated/entity/domains/dataProduct';
import type { Domain } from '../../../../generated/entity/domains/domain';
import { PageType } from '../../../../generated/system/ui/page';

export interface PreviewRow {
  id: string;
  name: string;
  description?: string;
  /** Text by column id, for the columns a page adds to name and description. */
  cells?: Record<string, string>;
  /** Details page the row opens; a row without one opens nothing. */
  pageType?: PageType;
  /** What the grid view's card shows; pages with a view toggle have it. */
  entity?: Domain | DataProduct;
}

export interface PreviewColumn {
  id: string;
  labelKey: string;
}

interface PreviewPageBase {
  /** Route of the real page; a sidebar item with this path opens this one. */
  path: string;
}

/** A page of the visual customize mode, shown in place of the real one. */
export type PersonaPreviewPage =
  | (PreviewPageBase & { kind: 'home' })
  /** A page that is itself a customizable layout. */
  | (PreviewPageBase & { kind: 'layout'; pageType: PageType })
  | (PreviewPageBase & {
      kind: 'listing';
      titleKey: string;
      descriptionKey?: string;
      /** Rows are the sample entities of these types; the first is the default. */
      pageTypes?: PageType[];
      /** Columns between name and description. */
      columns?: PreviewColumn[];
      /** Rows for a page whose entities have no details layout. */
      rows?: PreviewRow[];
      /** Set for a page members can view as a table, grid or tree. */
      viewModePage?: ViewModePage;
    });

export type PreviewListing = Extract<PersonaPreviewPage, { kind: 'listing' }>;
