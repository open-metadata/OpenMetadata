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
import { useState } from 'react';
import { useTranslation } from 'react-i18next';
import { EntityType } from '../../../../enums/entity.enum';
import CustomPropertyQuickFilter from '../../../discovery/explore/CustomPropertyQuickFilter/CustomPropertyQuickFilter';
import { getCustomPropertyFilterText } from '../../../discovery/explore/CustomPropertyQuickFilter/CustomPropertyQuickFilter.utils';
import {
  AdvanceSearchProvider,
  useAdvanceSearch,
} from '../../../Explore/AdvanceSearchProvider/AdvanceSearchProvider.component';
import AppliedFilterText from '../../../Explore/AppliedFilterText/AppliedFilterText';

interface ListingCustomPropertyFilterContentProps {
  entityType: EntityType;
  value: string;
  onApply: (value: string) => void;
}

const FilterWithAppliedText = ({
  entityType,
  value,
  onApply,
}: ListingCustomPropertyFilterContentProps) => {
  const { t } = useTranslation();
  const { config } = useAdvanceSearch();
  const [isOpen, setIsOpen] = useState(false);
  const filterText = getCustomPropertyFilterText(value, config);

  return (
    <>
      <CustomPropertyQuickFilter
        entityType={entityType}
        isOpen={isOpen}
        value={value}
        onApply={onApply}
        onOpenChange={setIsOpen}
      />
      {filterText && (
        <div className="tw:order-last tw:basis-full">
          <AppliedFilterText
            filterText={filterText}
            label={t('label.custom-property-plural')}
            testIdPrefix="custom-property"
            onClear={() => onApply('')}
            onEdit={() => setIsOpen(true)}
          />
        </div>
      )}
    </>
  );
};

/** The provider only supplies the entity type's custom property fields. */
const ListingCustomPropertyFilterContent = (
  props: ListingCustomPropertyFilterContentProps
) => (
  <AdvanceSearchProvider
    entityType={props.entityType}
    isExplorePage={false}
    loadingFallback={null}
    updateURL={false}>
    <FilterWithAppliedText {...props} />
  </AdvanceSearchProvider>
);

export default ListingCustomPropertyFilterContent;
