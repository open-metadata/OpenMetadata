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
import { Autocomplete } from '@openmetadata/ui-core-components';
import { Key, useMemo } from 'react';
import { useTranslation } from 'react-i18next';
import { ENTITY_REFERENCE_OPTIONS } from '../../../../constants/CustomProperty.constants';
import { GlossaryTermPropertyError } from '../../../../utils/governance/glossary/GlossaryTermProperties.types';

interface GlossaryTermPropertyEntityTypesFieldProps {
  value: string[];
  error?: GlossaryTermPropertyError;
  testId?: string;
  onChange: (entityTypes: string[]) => void;
}

const ITEMS = ENTITY_REFERENCE_OPTIONS.map((option) => ({
  id: option.value,
  label: option.label,
}));

const GlossaryTermPropertyEntityTypesField = ({
  value,
  error,
  testId = 'property-entity-types-input',
  onChange,
}: GlossaryTermPropertyEntityTypesFieldProps) => {
  const { t } = useTranslation();
  const selectedItems = useMemo(
    () =>
      value.map((id) => ({
        id,
        label: ITEMS.find((item) => item.id === id)?.label ?? id,
      })),
    [value]
  );

  return (
    <Autocomplete
      multiple
      data-testid={testId}
      hint={error ? t(error.key, error.values) : undefined}
      isInvalid={Boolean(error)}
      items={ITEMS}
      label={t('label.entity-reference-types')}
      placeholder={t('label.select-field', { field: t('label.type') })}
      selectedItems={selectedItems}
      // Both pickers sit low in the Add property modal, whose body scrolls them into view.
      shouldCloseOnScroll={false}
      onItemCleared={(key: Key) =>
        onChange(value.filter((id) => id !== String(key)))
      }
      onItemInserted={(key: Key) => onChange([...value, String(key)])}>
      {(item) => <Autocomplete.Item id={item.id} label={item.label} />}
    </Autocomplete>
  );
};

export default GlossaryTermPropertyEntityTypesField;
