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
  Alert,
  Badge,
  Box,
  ButtonGroup,
  ButtonGroupItem,
  FileUploadDropZone,
  FormItemLabel,
  Grid,
  Typography,
} from '@openmetadata/ui-core-components';
import {
  Edit01,
  GitBranch01,
  UploadCloud01,
} from '@openmetadata/ui-core-components/icons';
import { useEffect, useRef, useState } from 'react';
import type { UseFormReturn } from 'react-hook-form';
import { useTranslation } from 'react-i18next';
import RegistryAssetField from './RegistryAssetField';
import { SKILL_GIT_FIELDS } from './RegistryAssetForm.constants';
import type { RegistryValues } from './RegistryAssetForm.types';
import {
  readSkillPackage,
  SkillPackageError,
} from './RegistrySkillPackage.utils';

export default function RegistrySkillSource({
  disabled,
  editing,
  form: { control, watch, setValue },
}: {
  disabled: boolean;
  editing: boolean;
  form: UseFormReturn<RegistryValues>;
}) {
  const { t } = useTranslation();
  const [error, setError] = useState('');
  const [loading, setLoading] = useState(false);
  const active = useRef<AbortController>();
  useEffect(() => () => active.current?.abort(), []);
  const uploaded = watch('uploadedPackageName');
  const source = watch('uploadMode')
    ? 'Upload'
    : watch('source_type')?.id ?? 'Managed';
  const files = watch('files');
  const options = [
    { id: 'Managed', label: t('label.skill-source-managed'), Icon: Edit01 },
    { id: 'Git', label: t('label.skill-source-git'), Icon: GitBranch01 },
    {
      id: 'Upload',
      label: t('label.skill-source-upload'),
      Icon: UploadCloud01,
    },
  ];

  const selectSource = (id: string) => {
    active.current?.abort();
    setError('');
    setLoading(false);
    setValue('uploadMode', id === 'Upload');
    const type = id === 'Git' ? 'Git' : 'Managed';
    setValue('source_type', { id: type, label: type });
    setValue('uploadedPackageName', '');
  };

  const applyPackage = ({
    instructions,
    files: imported,
    metadata,
  }: Awaited<ReturnType<typeof readSkillPackage>>) => {
    setValue('instructions', instructions);
    setValue('files', imported);
    setValue('source_repo', '');
    setValue('source_path', '');
    setValue('source_ref', '');
    setValue('source_license', metadata.license ?? '');
    setValue('trigger', metadata.trigger ?? '');
    setValue('runtime', metadata.runtime ?? '');
    setValue(
      'allowedTools',
      (metadata.allowedTools ?? []).map((id) => ({ id, label: id }))
    );
    const displayName = metadata.displayName || metadata.name;
    if (displayName && !(editing && metadata.name)) {
      setValue('displayName', displayName);
    }
    if (metadata.description) {
      setValue('description', metadata.description);
    }
  };

  const importFile = async (file: File | Promise<File> | undefined) => {
    if (disabled) {
      return;
    }
    active.current?.abort();
    const controller = new AbortController();
    active.current = controller;
    setValue('uploadedPackageName', '');
    setError('');
    setLoading(Boolean(file));
    if (!file) {
      setError(t('message.skill-package-one'));

      return;
    }
    try {
      const selected = await file;
      const imported = await readSkillPackage(selected, controller.signal);
      if (controller.signal.aborted) {
        return;
      }
      applyPackage(imported);
      setValue('uploadedPackageName', selected.name);
    } catch (cause) {
      if (!controller.signal.aborted) {
        setError(
          cause instanceof SkillPackageError
            ? t(cause.key, cause.values)
            : t('message.invalid-file')
        );
      }
    } finally {
      if (!controller.signal.aborted) {
        setLoading(false);
      }
    }
  };

  const renderUpload = () => (
    <Box direction="col" gap={3}>
      <FileUploadDropZone
        accept=".zip,.skill"
        clickToUploadLabel={t('label.choose-file')}
        hint={t('message.skill-package-hint')}
        input-data-testid="skill-package-input"
        isDisabled={disabled}
        isInvalid={Boolean(error)}
        orDragAndDropLabel={t('message.skill-package-drop')}
        onDropFiles={(selected) =>
          importFile(selected.length === 1 ? selected[0] : undefined)
        }
      />
      {loading && (
        <Typography aria-live="polite" size="text-sm">
          {t('label.loading')}
        </Typography>
      )}
      {error && (
        <Typography color="danger" role="alert" size="text-sm">
          {error}
        </Typography>
      )}
      {uploaded && (
        <Box direction="col" gap={2}>
          <Typography aria-live="polite" size="text-sm" weight="semibold">
            {uploaded}
          </Typography>
          <Box gap={2} wrap="wrap">
            {['SKILL.md', ...(files ?? []).map((file) => file.path)].map(
              (path) => (
                <Badge color="gray" key={path} size="sm" type="modern">
                  {path}
                </Badge>
              )
            )}
          </Box>
        </Box>
      )}
    </Box>
  );

  return (
    <Box direction="col" gap={4}>
      <Box className="tw:gap-1.5" direction="col">
        <FormItemLabel label={t('label.where-is-the-skill')} />
        <ButtonGroup
          aria-label={t('label.where-is-the-skill')}
          className="tw:w-full"
          isDisabled={disabled}
          selectedKeys={[source]}
          onSelectionChange={(keys) => {
            const [key] = [...keys];
            if (key && key !== source) {
              selectSource(String(key));
            }
          }}>
          {options.map(({ id, label, Icon }) => (
            <ButtonGroupItem
              className="tw:flex-1 tw:justify-center"
              iconLeading={Icon}
              id={id}
              key={id}>
              {label}
            </ButtonGroupItem>
          ))}
        </ButtonGroup>
      </Box>
      {source === 'Git' && (
        <Grid colGap="4" rowGap="4">
          {SKILL_GIT_FIELDS.map((field) => (
            <Grid.Item key={field.path} span={field.half ? 12 : 24}>
              <RegistryAssetField
                control={control}
                disabled={disabled}
                field={field}
                type="aiSkill"
              />
            </Grid.Item>
          ))}
        </Grid>
      )}
      {source === 'Git' && (
        <Alert title={t('message.registry-git-source')} variant="brand" />
      )}
      {source === 'Upload' && renderUpload()}
    </Box>
  );
}
