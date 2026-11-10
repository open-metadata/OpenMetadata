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
import { BusinessProcess } from '@openmetadata/ui-core-components/icons';
import { useTranslation } from 'react-i18next';

interface BusinessProcessListEmptyProps {
  /** nothing exists yet, as opposed to nothing matching the tab and search */
  isFirstRun: boolean;
  canCreate: boolean;
  onImport: () => void;
  onCreate: () => void;
}

const BusinessProcessListEmpty = ({
  isFirstRun,
  canCreate,
  onImport,
  onCreate,
}: BusinessProcessListEmptyProps) => {
  const { t } = useTranslation();
  const kind = isFirstRun ? 'empty' : 'no-match';

  return (
    <Box
      align="center"
      className="tw:min-h-70 tw:py-12"
      data-testid={
        isFirstRun ? 'business-process-empty' : 'business-process-no-results'
      }
      direction="col"
      gap={2}
      justify="center">
      <BusinessProcess className="tw:size-8 tw:text-quaternary" />
      <Typography size="text-md" weight="semibold">
        {t(`message.business-process-${kind}-title`)}
      </Typography>
      <Typography color="secondary" size="text-sm">
        {t(`message.business-process-${kind}-description`)}
      </Typography>
      {isFirstRun && canCreate && (
        <Box className="tw:mt-3" gap={3}>
          <Button color="secondary" size="md" onPress={onImport}>
            {t('label.import-bpmn')}
          </Button>
          <Button color="primary" size="md" onPress={onCreate}>
            {t('label.new-business-process')}
          </Button>
        </Box>
      )}
    </Box>
  );
};

export default BusinessProcessListEmpty;
