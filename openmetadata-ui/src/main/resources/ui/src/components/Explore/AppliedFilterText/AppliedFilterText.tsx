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
  Card,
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
  /** Defaults to "Advanced Search". */
  label?: string;
  testIdPrefix?: string;
  onEdit: () => void;
  onClear: () => void;
}

const AppliedFilterText: FC<AppliedFilterTextProps> = ({
  filterText,
  label,
  testIdPrefix = 'advance-search',
  onEdit,
  onClear,
}) => {
  const { t } = useTranslation();

  return (
    <Box
      align="center"
      className="tw:ml-2"
      colGap={2}
      data-testid={`${testIdPrefix}-filter-container`}>
      <Typography className="tw:text-tertiary">
        {label ?? t('label.advanced-search')}
      </Typography>
      <Card
        className="advanced-filter-text tw:flex-1"
        size="sm"
        variant="muted">
        <Card.Content>
          <Box align="center" justify="between">
            <Box className="w-full" colGap={2}>
              <span
                aria-label="success-badge"
                className="align-middle m-l-xs tw:inline-flex tw:items-center tw:leading-none"
                role="img">
                <CheckCircle02
                  className="tw:text-utility-green-500"
                  size={16}
                />
              </span>
              <Typography
                // Typography has no primary colour option, and the inherited body
                // colour does not flip in dark mode.
                className="tw:text-primary"
                data-testid={`${testIdPrefix}-filter-text`}
                size="text-sm">
                {filterText}
              </Typography>
            </Box>
            <Box>
              <ButtonUtility
                data-testid={`${testIdPrefix}-filter-btn`}
                icon={Edit01}
                size="sm"
                tooltip={t('label.edit')}
                onClick={onEdit}
              />
              <ButtonUtility
                data-testid={`${testIdPrefix}-clear-btn`}
                icon={XCircle}
                size="sm"
                tooltip={t('label.clear')}
                onClick={onClear}
              />
            </Box>
          </Box>
        </Card.Content>
      </Card>
    </Box>
  );
};

export default AppliedFilterText;
