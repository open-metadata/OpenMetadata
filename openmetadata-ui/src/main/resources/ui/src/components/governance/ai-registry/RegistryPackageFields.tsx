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
  Box,
  Button,
  Card,
  FieldTypes,
  getField,
  Typography,
} from '@openmetadata/ui-core-components';
import { Plus, Trash01 } from '@openmetadata/ui-core-components/icons';
import { kebabCase } from 'lodash';
import { Control, useFieldArray } from 'react-hook-form';
import { useTranslation } from 'react-i18next';
import type { RegistryValues } from './RegistryAssetForm.types';

export default function RegistryPackageFields({
  disabled,
  name,
  control,
}: {
  disabled: boolean;
  control: Control<RegistryValues>;
  name: 'tools' | 'files';
}) {
  const { fields, append, remove } = useFieldArray({ control, name });
  const { t } = useTranslation();
  const files = name === 'files';
  const title = t(files ? 'label.supporting-files' : 'label.tool-plural');
  const firstLabel = t(files ? 'label.file-path' : 'label.tool-name');

  return (
    <Box direction="col" gap={3}>
      <Typography weight="semibold">{title}</Typography>
      {fields.map((item, index) => (
        <Card key={item.id} variant="muted">
          <Card.Content>
            <Box direction="col" gap={3}>
              {getField({
                name: `${name}.${index}.${files ? 'path' : 'name'}`,
                type: FieldTypes.TEXT,
                label: firstLabel,
                required: true,
                rules: {
                  required: t('label.field-required', { field: firstLabel }),
                },
                props: { isDisabled: disabled },
              })}
              {files &&
                getField({
                  name: `files.${index}.kind`,
                  type: FieldTypes.TEXT,
                  label: t('label.file-kind'),
                  required: true,
                  rules: {
                    required: t('label.field-required', {
                      field: t('label.file-kind'),
                    }),
                  },
                  props: { isDisabled: disabled },
                })}
              {getField({
                name: `${name}.${index}.${files ? 'content' : 'description'}`,
                type: FieldTypes.TEXTAREA,
                label: t(files ? 'label.content' : 'label.description'),
                props: { isDisabled: disabled },
              })}
              {!files &&
                getField({
                  name: `tools.${index}.sideEffects`,
                  type: FieldTypes.SWITCH,
                  label: t('label.has-side-effects'),
                  props: { isDisabled: disabled },
                })}
              {!files &&
                ['readsData', 'writesData', 'deletesData'].map((key) => (
                  <Box key={key}>
                    {getField({
                      name: `tools.${index}.dataAccess.${key}`,
                      type: FieldTypes.SWITCH,
                      label: t(`label.${kebabCase(key)}`),
                      props: { isDisabled: disabled },
                    })}
                  </Box>
                ))}
              <Button
                color="tertiary-destructive"
                iconLeading={Trash01}
                isDisabled={disabled}
                size="sm"
                onPress={() => remove(index)}>
                {t('label.remove')}
              </Button>
            </Box>
          </Card.Content>
        </Card>
      ))}
      <Button
        className="tw:self-start"
        color="secondary"
        iconLeading={Plus}
        isDisabled={disabled || (files && fields.length >= 32)}
        size="sm"
        onPress={() =>
          append(
            files
              ? { path: '', kind: 'Reference', content: '' }
              : { name: '', description: '', sideEffects: false }
          )
        }>
        {t('label.add-entity', {
          entity: t(files ? 'label.file' : 'label.tool'),
        })}
      </Button>
    </Box>
  );
}
