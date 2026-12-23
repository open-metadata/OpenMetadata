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
import { Box, Typography } from '@openmetadata/ui-core-components';
import type { RefreshFact } from '../RefreshScheduleCard/RefreshScheduleCard.utils';

interface RefreshScheduleFactProps extends RefreshFact {
  dataTestId: string;
  label: string;
}

/** One labelled section of the Refresh card, such as "Next refresh". */
export const RefreshScheduleFact = ({
  dataTestId,
  label,
  value,
  hint,
}: RefreshScheduleFactProps) => (
  <Box data-testid={dataTestId} direction="col" gap={1}>
    <Typography color="secondary" size="text-sm">
      {label}
    </Typography>
    <Typography size="text-sm" weight="medium">
      {value}
    </Typography>
    {hint && (
      <Typography color="secondary" size="text-sm">
        {hint}
      </Typography>
    )}
  </Box>
);
