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

import { Button, Typography } from '@openmetadata/ui-core-components';
import { ChevronCollapseVertical } from '@openmetadata/ui-core-components/icons';
import classNames from 'classnames';

interface ColumnSortHeaderProps {
  label: string;
  isActive: boolean;
  isDescending: boolean;
  testId: string;
  indicatorTestId: string;
  onClick: () => void;
}

const ColumnSortHeader = ({
  label,
  isActive,
  isDescending,
  testId,
  indicatorTestId,
  onClick,
}: ColumnSortHeaderProps) => (
  <Button
    className={classNames(isActive && 'tw:*:data-icon:text-utility-brand-600')}
    color="tertiary"
    data-testid={testId}
    iconTrailing={
      <ChevronCollapseVertical
        className={classNames(
          'tw:transition-transform',
          isDescending && 'tw:rotate-180'
        )}
        data-icon="trailing"
        data-testid={indicatorTestId}
      />
    }
    onClick={onClick}>
    <Typography className={isActive ? 'text-primary font-medium' : ''}>
      {label}
    </Typography>
  </Button>
);

export default ColumnSortHeader;
