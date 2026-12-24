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
  Autocomplete,
  Grid,
  Typography,
} from '@openmetadata/ui-core-components';
import { FieldProps } from '@rjsf/utils';
import { AxiosError } from 'axios';
import classNames from 'classnames';
import { debounce, startCase } from 'lodash';
import { Key, useCallback, useEffect, useMemo, useRef, useState } from 'react';
import { useTranslation } from 'react-i18next';
import { searchRoles } from '../../../rest/rolesAPIV1';
import { showErrorToast } from '../../../utils/ToastUtils';
import './sso-configuration-form-array-field-template.less';

const SsoRolesSelectField = (props: FieldProps) => {
  const { t } = useTranslation();

  const [roleOptions, setRoleOptions] = useState<
    { label: string; value: string }[]
  >([]);
  const id = props.fieldPathId.$id;
  const value: string[] = props.formData ?? [];
  const hasError = props.rawErrors && props.rawErrors.length > 0;

  const placeholder =
    props.uiSchema?.['ui:placeholder'] ?? t('label.select-field');
  const searchStateRef = useRef({
    roleOptions: [] as { label: string; value: string }[],
    value: [] as string[],
  });

  searchStateRef.current = { roleOptions, value };

  useEffect(() => {
    searchRoles('')
      .then((roles) => {
        setRoleOptions(
          (roles ?? []).map((role) => ({
            label: role.displayName || role.name,
            value: role.name,
          }))
        );
      })
      .catch((error: AxiosError) => showErrorToast(error));
  }, []);

  const debouncedSearchRoles = useMemo(
    () =>
      debounce(async (searchText: string) => {
        try {
          const results = await searchRoles(searchText);
          const searchOpts = (results ?? []).map((role) => ({
            label: role.displayName || role.name,
            value: role.name,
          }));
          const { roleOptions, value } = searchStateRef.current;
          const selectedSet = new Set(value);
          const kept = roleOptions.filter((option) =>
            selectedSet.has(option.value)
          );

          setRoleOptions([
            ...kept,
            ...searchOpts.filter((option) => !selectedSet.has(option.value)),
          ]);
        } catch (err) {
          showErrorToast(err as AxiosError);
        }
      }, 300),
    []
  );

  useEffect(() => {
    return () => {
      debouncedSearchRoles.cancel();
    };
  }, [debouncedSearchRoles]);

  const handleChange = useCallback(
    (newValue: string[]) => {
      props.onChange(newValue, props.fieldPathId.path);
      if (props.registry.formContext?.clearFieldError) {
        props.registry.formContext.clearFieldError(props.fieldPathId.$id);
      }
    },
    [props.onChange, props.registry.formContext, props.fieldPathId]
  );

  const handleBlur = useCallback(() => {
    props.onBlur(id, value);
  }, [value, props.onBlur, id]);

  const handleFocus = () => {
    props.registry.formContext?.handleFocus?.(id);
  };

  return (
    <Grid
      className={`layout-row layout-grid ${classNames('field-error', {
        'has-error': hasError,
      })}`}>
      <Grid.Item className="layout-column" span={24}>
        <Typography
          as="article"
          className={`array-field-label ${
            props.required ? 'required-field' : ''
          }`}>
          {startCase(props.name)}
        </Typography>
      </Grid.Item>
      <Grid.Item className="layout-column tw:mt-1" span={24}>
        <Autocomplete
          multiple
          aria-label={startCase(props.name)}
          data-testid={`sso-configuration-form-array-field-template-${props.name}`}
          filterOption={() => true}
          id={id}
          isDisabled={props.disabled}
          isInvalid={hasError}
          items={roleOptions.map((option) => ({
            id: option.value,
            label: option.label,
          }))}
          placeholder={placeholder}
          selectedItems={value.map((roleName) => ({
            id: roleName,
            label:
              roleOptions.find((option) => option.value === roleName)?.label ??
              roleName,
          }))}
          onBlur={handleBlur}
          onFocus={handleFocus}
          onItemCleared={(key: Key) =>
            handleChange(value.filter((roleName) => roleName !== key))
          }
          onItemInserted={(key: Key) => handleChange([...value, String(key)])}
          onSearchChange={debouncedSearchRoles}>
          {(item) => <Autocomplete.Item id={item.id} label={item.label} />}
        </Autocomplete>
      </Grid.Item>
    </Grid>
  );
};

export default SsoRolesSelectField;
