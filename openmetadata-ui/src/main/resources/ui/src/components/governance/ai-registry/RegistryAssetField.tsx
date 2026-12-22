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
  FieldProp,
  FieldTypes,
  getField,
} from '@openmetadata/ui-core-components';
import { AxiosError } from 'axios';
import { kebabCase } from 'lodash';
import { useEffect, useState } from 'react';
import { useTranslation } from 'react-i18next';
import { ENTITY_NAME_REGEX } from '../../../constants/regex.constants';
import { searchRegistryReferences } from '../../../rest/aiRegistryAPI';
import { showErrorToast } from '../../../utils/ToastUtils';
import type { RegistryField, RegistryOption } from './RegistryAssetForm.types';
import { referenceOption, registryFieldName } from './RegistryAssetForm.utils';

const MAX_INTEGER = 2_147_483_647;

export default function RegistryAssetField({
  field,
  disabled = false,
  onChoiceChange,
}: {
  field: RegistryField;
  disabled?: boolean;
  onChoiceChange?: (key: string) => void;
}) {
  const { t } = useTranslation();
  const [query, setQuery] = useState<string>();
  const [options, setOptions] = useState<RegistryOption[]>([]);
  const [loading, setLoading] = useState(false);
  const { indices } = field;
  useEffect(() => {
    if (!indices || query === undefined || disabled) {
      return;
    }
    const controller = new AbortController();
    setLoading(true);
    setOptions([]);
    const timer = window.setTimeout(async () => {
      try {
        const refs = await searchRegistryReferences(
          indices,
          query,
          controller.signal
        );
        if (!controller.signal.aborted) {
          setOptions(refs.map(referenceOption));
        }
      } catch (error) {
        if (!controller.signal.aborted) {
          showErrorToast(AxiosError.from(error));
        }
      } finally {
        if (!controller.signal.aborted) {
          setLoading(false);
        }
      }
    }, 200);

    return () => {
      controller.abort();
      window.clearTimeout(timer);
    };
  }, [indices, query, disabled]);
  const name = registryFieldName(field);
  const label = t(`label.${field.label}`);
  const requiredMessage = t('label.field-required', { field: label });
  const config: FieldProp = {
    name,
    id: `registry-${name}`,
    type: FieldTypes.TEXT,
    label,
    required: field.required,
    rules: {
      required: field.required ? requiredMessage : undefined,
      validate: (value) =>
        !field.required ||
        typeof value !== 'string' ||
        Boolean(value.trim()) ||
        requiredMessage,
    },
    props: { isDisabled: disabled },
  };
  if (field.path === 'description') {
    config.placeholder = t('label.enter-entity-description', {
      entity: t('label.asset'),
    });
  }
  if (field.path === 'name') {
    config.placeholder = t('label.enter-entity-name', {
      entity: t('label.asset'),
    });
    config.rules = {
      required: requiredMessage,
      pattern: {
        value: ENTITY_NAME_REGEX,
        message: t('message.entity-name-validation'),
      },
      maxLength: {
        value: 256,
        message: t('message.entity-size-in-between', {
          entity: label,
          min: 1,
          max: 256,
        }),
      },
    };
  }
  const lookupEmptyLabel = t(
    loading ? 'label.loading' : 'label.no-results-found'
  );
  const selectOptions = field.choices?.map((id) => ({
    id,
    label: field.kind === 'flags' ? t(`label.eu-risk-${kebabCase(id)}`) : id,
  }));
  const selectionType =
    field.kind === 'choice' ? FieldTypes.SELECT : FieldTypes.AUTOCOMPLETE;
  const minInteger =
    field.path === 'scopeAndDeployment.affectedUserCount' ? 0 : 1;
  const selectionChange =
    onChoiceChange &&
    ((key: string | number | null) => onChoiceChange(String(key)));
  const renderInput = () => {
    switch (field.kind) {
      case 'reference':
      case 'references':
        config.type = FieldTypes.AUTOCOMPLETE;
        config.props = {
          ...config.props,
          options,
          multiple: field.kind === 'references',
          emptyStateLabel: lookupEmptyLabel,
          filterOption: () => true,
          onFocus: () => setQuery((current) => current ?? ''),
          onSearchChange: setQuery,
        };

        break;
      case 'flags':
      case 'choices':
      case 'choice':
        config.type = selectionType;
        config.props = {
          ...config.props,
          multiple: field.kind !== 'choice',
          options: selectOptions,
          onSelectionChange: selectionChange,
        };

        break;
      case 'integer':
        config.type = FieldTypes.NUMBER;
        config.rules = {
          ...config.rules,
          validate: (value) => {
            if (value == null || value === '') {
              return true;
            }
            const number = Number(value);
            const valid =
              Number.isInteger(number) &&
              number >= minInteger &&
              number <= MAX_INTEGER;

            return (
              valid ||
              t('message.integer-value-out-of-range', {
                min: minInteger,
                max: MAX_INTEGER,
              })
            );
          },
        };

        break;
      case 'boolean':
        config.type = FieldTypes.SWITCH;

        break;
      case 'lines':
      case 'paragraph':
        config.type = FieldTypes.TEXTAREA;

        break;
    }

    return getField(config);
  };

  return renderInput();
}
