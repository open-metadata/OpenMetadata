/*
 *  Copyright 2025 Collate.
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
  ButtonUtility,
  Input,
  Typography,
} from '@openmetadata/ui-core-components';
import { Edit01 } from '@openmetadata/ui-core-components/icons';
import { clamp } from 'lodash';
import { useEffect, useRef, useState } from 'react';
import { useTranslation } from 'react-i18next';
import InlineEdit from '../../common/InlineEdit/InlineEdit.component';

interface GlobalSettingItemProps {
  label: string;
  value: number;
  min?: number;
  max?: number;
  step?: number;
  onUpdate: (value: number) => Promise<void>;
}

export const GlobalSettingItem = ({
  label,
  value,
  min,
  max,
  step,
  onUpdate,
}: GlobalSettingItemProps) => {
  const { t } = useTranslation();
  const [isEditing, setIsEditing] = useState<boolean>(false);
  const [updatedValue, setUpdatedValue] = useState<number>(value);
  const [isUpdating, setIsUpdating] = useState<boolean>(false);
  const valueContainerRef = useRef<HTMLDivElement>(null);
  const editorRef = useRef<HTMLDivElement>(null);
  const inputRef = useRef<HTMLInputElement>(null);
  const restoreFocusRef = useRef(false);

  // Opening the editor removes the focused edit button and closing it removes
  // the focused input: move focus to the control that replaces each, instead
  // of letting it fall to <body>.
  const closeEditor = () => {
    const focused = document.activeElement;
    // Restore only if focus is still in this editor, or was dropped to <body>
    // (the input disables while saving). A slow save must not pull focus back
    // from an edit the user has started elsewhere in the meantime.
    restoreFocusRef.current =
      !focused ||
      focused === document.body ||
      Boolean(editorRef.current?.contains(focused));
    setIsEditing(false);
  };

  useEffect(() => {
    if (isEditing) {
      inputRef.current?.focus();
    } else if (restoreFocusRef.current) {
      restoreFocusRef.current = false;
      valueContainerRef.current
        ?.querySelector<HTMLButtonElement>('button')
        ?.focus();
    }
  }, [isEditing]);

  const handleCancel = () => {
    setUpdatedValue(value);
    closeEditor();
  };

  const handleSave = async () => {
    // A cleared input parses to NaN; treat it as a cancelled edit.
    if (Number.isNaN(updatedValue)) {
      handleCancel();

      return;
    }

    try {
      setIsUpdating(true);
      // The core Input has no min/max, so the bounds are applied on save.
      await onUpdate(clamp(updatedValue, min ?? -Infinity, max ?? Infinity));
    } catch (error) {
      setUpdatedValue(value);

      throw error;
    } finally {
      setIsUpdating(false);
      closeEditor();
    }
  };

  return (
    <div className="d-flex items-center justify-between p-y-xs global-settings-item tw:min-w-0 tw:flex-1 tw:text-(length:--tw-text-sm) tw:font-medium">
      <Typography data-testid="global-setting-label">{label}</Typography>

      {isEditing ? (
        <div
          className="m-l-md d-flex justify-end flex-wrap inline-edit-container tw:w-12.5 tw:min-w-36.25"
          ref={editorRef}>
          <InlineEdit
            className="tw:w-12.5 tw:min-w-36.25"
            isLoading={isUpdating}
            onCancel={handleCancel}
            onSave={handleSave}>
            <Input
              aria-label={label}
              id="value"
              inputDataTestId="value-input"
              isDisabled={isUpdating}
              placeholder={t('label.value')}
              ref={inputRef}
              step={step}
              type="number"
              value={Number.isNaN(updatedValue) ? '' : String(updatedValue)}
              onChange={(value) =>
                setUpdatedValue(
                  step ? Number.parseFloat(value) : Number.parseInt(value)
                )
              }
            />
          </InlineEdit>
        </div>
      ) : (
        <div
          className="d-flex items-center justify-end tw:shrink-0"
          ref={valueContainerRef}>
          <span
            className="m-l-md font-semibold p-x-xss global-settings-item-value tw:rounded-sm tw:bg-utility-brand-50 tw:text-utility-brand-700"
            data-testid={`global-setting-value-${label}`}>
            {value}
          </span>
          <ButtonUtility
            className="tw:ml-1"
            data-testid={`global-setting-edit-icon-${label}`}
            icon={Edit01}
            size="sm"
            tooltip={t('label.edit-entity', { entity: label })}
            onClick={() => setIsEditing(true)}
          />
        </div>
      )}
    </div>
  );
};
