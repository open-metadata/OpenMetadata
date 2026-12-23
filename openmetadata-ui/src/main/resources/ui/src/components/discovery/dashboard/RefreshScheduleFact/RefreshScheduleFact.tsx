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
import { Box, Tooltip, Typography } from '@openmetadata/ui-core-components';
import type { ReactNode } from 'react';

interface RefreshScheduleFactProps {
  dataTestId: string;
  label: ReactNode;
  value: string;
  /** What hovering the value shows, such as the exact time behind "3 hours ago". */
  tooltip?: string;
  /** What shows under the value, such as the days a schedule runs on. */
  children?: ReactNode;
}

/** One labelled row of the Refresh card, such as "Last successful refresh". */
export const RefreshScheduleFact = ({
  dataTestId,
  label,
  value,
  tooltip,
  children,
}: RefreshScheduleFactProps) => (
  <Box data-testid={dataTestId} direction="col">
    <Typography color="secondary" size="text-xs">
      {label}
    </Typography>
    {tooltip ? (
      <Tooltip
        excludeTriggerFromTabOrder
        title={tooltip}
        triggerClassName="tw:mt-0.5 tw:self-start">
        <Typography size="text-sm" weight="medium">
          {value}
        </Typography>
      </Tooltip>
    ) : (
      <Typography className="tw:mt-0.5" size="text-sm" weight="medium">
        {value}
      </Typography>
    )}
    {children}
  </Box>
);
