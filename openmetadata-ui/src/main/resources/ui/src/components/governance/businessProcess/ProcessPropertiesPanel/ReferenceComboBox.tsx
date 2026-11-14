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

import { Select, SelectItemType } from '@openmetadata/ui-core-components';
import { useEffect, useMemo, useState } from 'react';
import { EntityReference } from '../../../../generated/entity/type';
import { getEntityName } from '../../../../utils/EntityNameUtils';
import { EntityReferencePicker } from '../../../Glossary/hooks/useEntityReferenceOptions';
import { ReadOnlyValue } from './PanelFields';

interface ReferenceComboBoxProps {
  label: string;
  /** the choice that clears the reference */
  noneLabel: string;
  picker: EntityReferencePicker;
  selected?: EntityReference;
  canEdit: boolean;
  hint?: string;
  testId: string;
  onChange: (reference?: EntityReference) => void;
}

const NONE = '';

/** A server-searched picker for one entity reference that reads as a select. */
const ReferenceComboBox = ({
  label,
  noneLabel,
  picker,
  selected,
  canEdit,
  hint,
  testId,
  onChange,
}: ReferenceComboBoxProps) => {
  const { options, onFocus, onSearchChange } = picker;
  const selectedLabel = selected ? getEntityName(selected) : noneLabel;
  const [inputValue, setInputValue] = useState(selectedLabel);

  useEffect(() => setInputValue(selectedLabel), [selectedLabel]);

  const references = useMemo(
    () => [
      ...(selected ? [selected] : []),
      ...options.map(({ value }) => value),
    ],
    [selected, options]
  );
  const items = useMemo<SelectItemType[]>(
    () => [
      { id: NONE, label: noneLabel },
      ...references
        .filter(
          ({ id }, index, all) => all.findIndex((r) => r.id === id) === index
        )
        .map((reference) => ({
          id: reference.id,
          label: getEntityName(reference),
        })),
    ],
    [noneLabel, references]
  );

  return !canEdit ? (
    <ReadOnlyValue
      hint={hint}
      label={label}
      testId={testId}
      value={selected ? selectedLabel : undefined}
    />
  ) : (
    <Select.ComboBox
      allowsEmptyCollection
      data-testid={testId}
      defaultFilter={() => true}
      fontSize="sm"
      hint={hint}
      inputValue={inputValue}
      items={items}
      label={label}
      selectedKey={selected?.id ?? NONE}
      shortcut={false}
      showSearchIcon={false}
      onFocus={onFocus}
      onInputChange={(value) => {
        setInputValue(value);
        onSearchChange(value === selectedLabel ? '' : value);
      }}
      onSelectionChange={(key) => {
        if (key === null) {
          return;
        }
        onChange(references.find(({ id }) => id === key));
      }}>
      {(item) => (
        <Select.Item id={item.id} key={item.id}>
          {item.label}
        </Select.Item>
      )}
    </Select.ComboBox>
  );
};

export default ReferenceComboBox;
