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

import { Box, Button, Typography } from '@openmetadata/ui-core-components';
import type { UseQueryResult } from '@tanstack/react-query';
import { useTranslation } from 'react-i18next';

export function DebuggerStatus({
  query,
}: {
  query: Pick<UseQueryResult, 'isError' | 'isFetching' | 'refetch'>;
}) {
  const { t } = useTranslation();
  if (query.isFetching) {
    return <output>{t('label.loading')}</output>;
  }

  return query.isError ? (
    <Box align="center" gap={2}>
      <Typography role="alert">{t('label.error')}</Typography>
      <Button color="link-color" onPress={() => void query.refetch()}>
        {t('label.retry')}
      </Button>
    </Box>
  ) : null;
}
