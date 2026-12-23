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
  Badge,
  Box,
  ButtonUtility,
  Card,
  Typography,
} from '@openmetadata/ui-core-components';
import {
  BookOpen01,
  Edit01,
  File02,
  File06,
  FileCode01,
} from '@openmetadata/ui-core-components/icons';
import { useState } from 'react';
import { useTranslation } from 'react-i18next';
import NoDataPlaceholder from '../../../components/common/EmptyPlaceholder/NoDataPlaceholder';
import { AISkill } from '../../../generated/entity/ai/aiSkill';
import { getSkillFiles } from './RegistryDetail.utils';
import { useRegistryEditor } from './RegistryDetailEditor';
import RegistrySplitView from './RegistrySplitView';

const KIND_STYLES = {
  instructions: {
    icon: File02,
    tile: 'tw:bg-utility-indigo-50 tw:text-utility-indigo-700',
  },
  reference: {
    icon: BookOpen01,
    tile: 'tw:bg-utility-blue-50 tw:text-utility-blue-700',
  },
  script: {
    icon: FileCode01,
    tile: 'tw:bg-utility-yellow-50 tw:text-utility-yellow-700',
  },
  other: { icon: File06, tile: 'tw:bg-tertiary tw:text-fg-tertiary' },
};

function kindStyle(path: string, kind: string) {
  const key = kind.toLowerCase();
  if (path === 'SKILL.md') {
    return KIND_STYLES.instructions;
  }

  return KIND_STYLES[key as keyof typeof KIND_STYLES] ?? KIND_STYLES.other;
}

function splitPath(path: string) {
  const at = path.lastIndexOf('/') + 1;

  return { folder: path.slice(0, at), name: path.slice(at) };
}

// A trailing newline is not a line of its own.
const countLines = (content = '') =>
  content === '' ? 0 : content.replace(/\r?\n$/, '').split('\n').length;

export default function RegistrySkillFiles({ asset }: { asset: AISkill }) {
  const { t } = useTranslation();
  const { editField } = useRegistryEditor();
  const files = getSkillFiles(asset);
  const [selectedPath, setSelectedPath] = useState<string>();
  const edit = asset.source?.type === 'Git' ? undefined : editField('files');
  const editButton = edit && (
    <ButtonUtility
      className="tw:ms-auto"
      color="tertiary"
      icon={Edit01}
      size="sm"
      tooltip={t('label.edit-entity', { entity: t('label.file-plural') })}
      onClick={edit}
    />
  );

  if (!files.length) {
    return (
      <Box className="tw:relative tw:min-h-60">
        <NoDataPlaceholder title={t('message.no-files-yet')} />
        {editButton}
      </Box>
    );
  }
  const file = files.find((item) => item.path === selectedPath) ?? files[0];
  const root = asset.name;

  return (
    <RegistrySplitView
      header={
        <>
          <Typography
            as="h2"
            className="not-prose tw:m-0"
            size="text-sm"
            weight="semibold">
            {t('label.file-plural')}
          </Typography>
          <Badge color="gray" size="sm" type="color">
            {files.length}
          </Badge>
          {editButton}
        </>
      }
      items={files.map((item) => {
        const { folder, name } = splitPath(item.path);

        return {
          id: item.path,
          group: root,
          title: name,
          subtitle:
            item.path === 'SKILL.md' ? t('label.instructions') : item.kind,
          end: t('label.line-count', { count: countLines(item.content) }),
          endNote: folder || undefined,
          ...kindStyle(item.path, item.kind),
        };
      })}
      label={t('label.file-plural')}
      nextLabel={t('label.next-file')}
      previousLabel={t('label.previous-file')}
      selectedId={file.path}
      subtitle={`${root}/${file.path}`}
      title={splitPath(file.path).name}
      onSelect={setSelectedPath}>
      <Typography
        as="h3"
        className="not-prose tw:m-0"
        size="text-sm"
        weight="semibold">
        {t('label.content')}
      </Typography>
      <Card className="tw:mt-3" color="secondary" size="sm">
        <Card.Content>
          <pre className="tw:m-0 tw:font-mono tw:text-sm tw:break-words tw:whitespace-pre-wrap tw:text-secondary">
            {file.content || '—'}
          </pre>
        </Card.Content>
      </Card>
    </RegistrySplitView>
  );
}
