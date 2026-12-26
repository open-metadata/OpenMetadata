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

import { DataProduct } from '../../../../generated/entity/domains/dataProduct';
import { Domain } from '../../../../generated/entity/domains/domain';
import { PageType } from '../../../../generated/system/ui/page';
import { useDomainCardTemplates } from '../../../common/atoms/domain/ui/useDomainCardTemplates';
import EntityCardView from '../../../common/EntityCardView/EntityCardView.component';
import { PreviewRow } from './PersonaCustomizeApp.types';

interface PreviewListingGridProps {
  rows: PreviewRow[];
  onOpen: (row: PreviewRow) => void;
}

/** The cards of the real Domains and Data products pages, with sample entities. */
const PreviewListingGrid = ({ rows, onOpen }: PreviewListingGridProps) => {
  const { renderDomainCard, renderDataProductCard } = useDomainCardTemplates();

  return (
    <EntityCardView
      className="tw:grid-cols-[repeat(auto-fill,minmax(380px,1fr))]"
      entities={rows}
      loading={false}
      renderCard={({ entity, pageType }) =>
        pageType === PageType.DataProduct
          ? renderDataProductCard(entity as DataProduct)
          : renderDomainCard(entity as Domain)
      }
      onEntityClick={onOpen}
    />
  );
};

export default PreviewListingGrid;
