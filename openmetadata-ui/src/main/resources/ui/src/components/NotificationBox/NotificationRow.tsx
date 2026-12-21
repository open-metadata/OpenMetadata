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
import { ReactNode } from 'react';
import {
  formatDateTime,
  getRelativeTime,
} from '../../utils/date-time/DateTimeUtils';
import ProfilePicture from '../common/ProfilePicture/ProfilePicture';

interface NotificationRowProps {
  actorName: string;
  timestamp?: number;
  children: ReactNode;
  testId?: string;
}

export const NotificationRow = ({
  actorName,
  timestamp,
  children,
  testId,
}: NotificationRowProps) => (
  <Box align="start" gap={4}>
    <ProfilePicture name={actorName} width="32" />
    <Box data-testid={testId} direction="col" gap={2}>
      <Typography size="text-sm">{children}</Typography>
      <Typography
        color="secondary"
        size="text-xs"
        title={formatDateTime(timestamp)}>
        {getRelativeTime(timestamp)}
      </Typography>
    </Box>
  </Box>
);
