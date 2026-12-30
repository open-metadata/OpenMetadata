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

import { Box, Typography } from '@openmetadata/ui-core-components';

import classNames from 'classnames';
import React from 'react';
import { TestIndicatorProps } from '../../Database/Profiler/TableProfiler/TableProfiler.interface';
import { TEST_INDICATOR_TYPE_CLASSES } from './TestIndicator.constants';

const TestIndicator: React.FC<TestIndicatorProps> = ({ value, type }) => {
  return (
    <Box
      inline
      align="center"
      className={`layout-space layout-space-horizontal ${classNames(
        'test-indicator justify-center tw:size-6 tw:rounded-full',
        type.toLowerCase(),
        TEST_INDICATOR_TYPE_CLASSES[type.toLowerCase()]
      )}`}
      data-testid="test-status"
      gap={2}
      itemClassName="layout-space-item">
      <Typography
        as="div"
        className="test-value"
        color="quaternary"
        data-testid="test-value"
        size="text-xs">
        {value}
      </Typography>
    </Box>
  );
};

export default TestIndicator;
