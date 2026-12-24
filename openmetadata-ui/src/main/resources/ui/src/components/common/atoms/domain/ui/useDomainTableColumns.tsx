/*
 *  Copyright 2024 Collate.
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

import { ReactNode, useCallback, useMemo } from 'react';
import { useTranslation } from 'react-i18next';
import { Domain } from '../../../../../generated/entity/domains/domain';
import domainClassBase from '../../../../../utils/Domain/DomainClassBase';
import { getVisibleStatusColumns } from '../../../../../utils/EntityStatusUtils';
import { ColumnDef } from '../../../EntityListingTable/EntityListingTable.interface';
import {
  renderDomainClassificationTagsCell,
  renderDomainGlossaryTagsCell,
  renderDomainNameCell,
  renderDomainOwnersCell,
  renderDomainTypeCell,
} from './domainFieldRenderers';

interface UseDomainTableColumnsOptions {
  nameLabelKey?: string;
  entities?: Domain[];
  onEntityClick?: (entity: Domain) => void;
}

export const useDomainTableColumns = ({
  nameLabelKey = 'label.domain',
  entities = [],
  onEntityClick,
}: UseDomainTableColumnsOptions = {}) => {
  const { t } = useTranslation();
  const extraColumns = useMemo(
    () => domainClassBase.getListingExtraColumns(),
    []
  );

  const allColumns: ColumnDef[] = useMemo(
    () => [
      { id: 'name', label: t(nameLabelKey) },
      { id: 'owners', label: t('label.owner-plural') },
      { id: 'glossaryTerms', label: t('label.glossary-term-plural') },
      { id: 'domainType', label: t('label.domain-type') },
      { id: 'tags', label: t('label.tag-plural') },
      ...extraColumns.map(({ id, labelKey }) => ({ id, label: t(labelKey) })),
    ],
    [t, nameLabelKey, extraColumns]
  );
  const columns = useMemo(
    () => getVisibleStatusColumns(allColumns, entities),
    [allColumns, entities]
  );

  const renderCell = useCallback(
    (entity: Domain, columnId: string): ReactNode => {
      switch (columnId) {
        case 'name':
          return renderDomainNameCell(
            entity,
            onEntityClick ? () => onEntityClick(entity) : undefined
          );
        case 'domainType':
          return renderDomainTypeCell(entity);
        case 'owners':
          return renderDomainOwnersCell(entity, {
            showDashPlaceholder: true,
          });
        case 'glossaryTerms':
          return renderDomainGlossaryTagsCell(entity);
        case 'tags':
          return renderDomainClassificationTagsCell(entity);
        default:
          return (
            extraColumns
              .find((column) => column.id === columnId)
              ?.render(entity) ?? null
          );
      }
    },
    [onEntityClick, extraColumns]
  );

  return { columns, allColumns, renderCell };
};
