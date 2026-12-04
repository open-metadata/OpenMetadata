/*
 *  Copyright 2022 Collate.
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
import {
  CheckCircle02,
  Edit01,
  XCircle,
} from '@openmetadata/ui-core-components/icons';
import { FC } from 'react';
import { useTranslation } from 'react-i18next';

interface AppliedFilterTextProps {
  filterText: string;
  onEdit: () => void;
  onClear: () => void;
}

const AppliedFilterText: FC<AppliedFilterTextProps> = ({
  filterText,
  onEdit,
  onClear,
}) => {
  const { t } = useTranslation();

  return (
    <Box
      align="center"
      className="tw:ml-2"
      colGap={2}
      data-testid="advance-search-filter-container">
      <Typography className="tw:text-tertiary">
        {t('label.advanced-search')}
      </Typography>
      <div className="advanced-filter-text tw:flex tw:flex-1 tw:items-center tw:justify-between tw:rounded-sm tw:bg-secondary tw:px-2 tw:py-1">
        <Box className="w-full" colGap={2}>
          <span
            aria-label="success-badge"
            className="align-middle m-l-xs tw:inline-flex tw:items-center tw:leading-none"
            role="img">
            <CheckCircle02 className="tw:text-utility-green-500" size={16} />
          </span>
          <span
            className="tw:text-sm tw:text-primary"
            data-testid="advance-search-filter-text">
            {filterText}
          </span>
        </Box>
        <Box>
          <ButtonUtility
            data-testid="advance-search-filter-btn"
            icon={Edit01}
            size="sm"
            tooltip={t('label.edit')}
            onClick={onEdit}
          />
          <ButtonUtility
            data-testid="advance-search-clear-btn"
            icon={XCircle}
            size="sm"
            tooltip={t('label.clear')}
            onClick={onClear}
          />
        </Box>
      </div>
    </Box>
  );
};

export default AppliedFilterText;
