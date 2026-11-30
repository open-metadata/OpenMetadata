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
  ButtonUtility,
  Typography,
} from '@openmetadata/ui-core-components';
import { Edit01, Plus } from '@openmetadata/ui-core-components/icons';
import { Button as AriaButton } from 'react-aria-components';
import { useTranslation } from 'react-i18next';
import { NO_DATA_PLACEHOLDER } from '../../../constants/constants';
import { HeaderProperty } from './EntityHeaderProperties.types';

const CELL_CLASS_NAME =
  'tw:flex tw:min-w-0 tw:flex-col tw:items-start tw:gap-1 tw:rounded-lg tw:px-2.5 tw:py-1.5';

const ADD_TRIGGER_CLASS_NAME = [
  CELL_CLASS_NAME,
  'tw:group tw:cursor-pointer tw:text-left tw:outline-none',
  'tw:before:absolute tw:before:inset-0 tw:before:-z-10 tw:before:rounded-lg tw:before:outline-focus-ring tw:before:transition-colors',
  'tw:data-hovered:before:bg-secondary_hover tw:focus-visible:before:outline-2',
].join(' ');

const ADD_VALUE_CLASS_NAME = [
  'tw:inline-flex tw:h-6 tw:items-center tw:gap-1 tw:rounded-md tw:px-2 tw:text-xs tw:font-medium tw:whitespace-nowrap',
  'tw:border tw:border-dashed tw:border-primary tw:text-tertiary tw:transition-colors',
  'tw:group-data-hovered:border-brand-subtle tw:group-data-hovered:bg-surface tw:group-data-hovered:text-brand-tertiary',
].join(' ');

const HeaderPropertyField = ({ property }: { property: HeaderProperty }) => {
  const { t } = useTranslation();
  const { label, isEmpty, content, renderEditor, editorTestId, testId } =
    property;

  const labelRow = (
    <Box align="center" className="tw:min-h-5" gap={1}>
      <Typography
        as="span"
        className="tw:whitespace-nowrap"
        color="quaternary"
        size="text-xs"
        weight="medium">
        {label}
      </Typography>
      {renderEditor &&
        !isEmpty &&
        renderEditor(
          <ButtonUtility
            data-testid={editorTestId}
            icon={Edit01}
            size="xs"
            tooltip={t('label.edit-entity', { entity: label })}
          />
        )}
    </Box>
  );

  const renderCell = () => {
    if (isEmpty && renderEditor) {
      return renderEditor(
        <AriaButton
          aria-label={t('label.add-entity', { entity: label })}
          className={ADD_TRIGGER_CLASS_NAME}
          data-testid={editorTestId}>
          {labelRow}
          <span className={ADD_VALUE_CLASS_NAME}>
            <Plus aria-hidden size={14} />
            {t('label.add')}
          </span>
        </AriaButton>
      );
    }

    return (
      <div className={CELL_CLASS_NAME}>
        {labelRow}
        <Box
          align="center"
          className="tw:min-h-6 tw:max-w-60 tw:min-w-0 tw:text-sm tw:font-medium tw:text-primary">
          {isEmpty ? NO_DATA_PLACEHOLDER : content}
        </Box>
      </div>
    );
  };

  return (
    <Box
      className="tw:relative tw:isolate tw:min-w-0"
      data-testid={testId}
      direction="col">
      {renderCell()}
    </Box>
  );
};

export default HeaderPropertyField;
