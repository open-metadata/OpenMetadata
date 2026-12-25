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

import { ChevronDown } from '@openmetadata/ui-core-components/icons';
import { FC, useState } from 'react';
import { useTranslation } from 'react-i18next';
import { SearchIndex } from '../../../../enums/search.enum';
import DataAssetAsyncSelectList from '../../../DataAssets/DataAssetAsyncSelectList/DataAssetAsyncSelectList';
import {
  ARTICLE_STYLES,
  CATALOG_CARD,
} from '../../../discovery/context-center/ArticlePage/ArticlePage.styles';
import { CatalogKind } from './catalogItem.types';

interface CatalogItemPickerProps {
  kind: CatalogKind;
  onPick: (id: string) => void;
}

const INDEX: Record<CatalogKind, SearchIndex> = {
  table: SearchIndex.TABLE,
  metric: SearchIndex.METRIC,
  term: SearchIndex.GLOSSARY_TERM,
  lineage: SearchIndex.TABLE,
  quality: SearchIndex.TABLE,
};

/** Chooses what a block shows. A catalog is too long for a list, so pressing it starts a search. */
const CatalogItemPicker: FC<CatalogItemPickerProps> = ({ kind, onPick }) => {
  const { t } = useTranslation();
  const [isSearching, setIsSearching] = useState(false);
  const label = t('label.pick-from-the-catalog');

  return isSearching ? (
    <div className={CATALOG_CARD.search}>
      <DataAssetAsyncSelectList
        // eslint-disable-next-line jsx-a11y/no-autofocus -- it takes the place of the button that was pressed
        autoFocus
        multiple={false}
        placeholder={label}
        searchIndex={INDEX[kind]}
        onChange={(option) => {
          const id = Array.isArray(option)
            ? option[0]?.reference.id
            : option?.reference.id;
          if (id) {
            onPick(id);
          }
        }}
      />
    </div>
  ) : (
    <button
      className={`${ARTICLE_STYLES.select} ${ARTICLE_STYLES.picker}`}
      type="button"
      onClick={() => setIsSearching(true)}>
      {label}
      <ChevronDown size={14} />
    </button>
  );
};

export default CatalogItemPicker;
