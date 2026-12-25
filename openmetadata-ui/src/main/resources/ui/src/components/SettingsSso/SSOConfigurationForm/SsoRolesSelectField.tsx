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

import { Grid, Typography } from '@openmetadata/ui-core-components';
import { FieldProps } from '@rjsf/utils';
import classNames from 'classnames';
import { startCase } from 'lodash';
import { useCallback } from 'react';
import { useTranslation } from 'react-i18next';
import RoleNameSelect from '../../platform/settings/RoleNameSelect/RoleNameSelect';
import './sso-configuration-form-array-field-template.less';

const SsoRolesSelectField = (props: FieldProps) => {
  const { t } = useTranslation();

  const id = props.idSchema.$id;
  const value: string[] = props.formData ?? [];
  const hasError = props.rawErrors && props.rawErrors.length > 0;

  const placeholder =
    props.uiSchema?.['ui:placeholder'] ?? t('label.select-field');
  const handleChange = useCallback(
    (newValue: string[]) => {
      props.onChange(newValue);
      if (props.formContext?.clearFieldError) {
        props.formContext.clearFieldError(props.idSchema.$id);
      }
    },
    [props.onChange, props.formContext, props.idSchema.$id]
  );

  const handleBlur = useCallback(() => {
    props.onBlur(id, value);
  }, [value, props.onBlur, id]);

  const handleFocus = () => {
    props.formContext?.handleFocus?.(id);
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
        <RoleNameSelect
          aria-label={startCase(props.name)}
          data-testid={`sso-configuration-form-array-field-template-${props.name}`}
          id={id}
          isDisabled={props.disabled}
          isInvalid={hasError}
          placeholder={placeholder}
          value={value}
          onBlur={handleBlur}
          onChange={handleChange}
          onFocus={handleFocus}
        />
      </Grid.Item>
    </Grid>
  );
};

export default SsoRolesSelectField;
