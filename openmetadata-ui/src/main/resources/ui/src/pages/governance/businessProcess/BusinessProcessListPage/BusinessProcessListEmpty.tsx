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
import { Button } from '@openmetadata/ui-core-components';
import { useTranslation } from 'react-i18next';

interface BusinessProcessListEmptyProps {
  /** nothing exists yet, as opposed to nothing matching the tab and search */
  isFirstRun: boolean;
  canCreate: boolean;
  onImport: () => void;
  onCreate: () => void;
  onClearFilters: () => void;
}

const BusinessProcessListEmpty = ({
  isFirstRun,
  canCreate,
  onImport,
  onCreate,
  onClearFilters,
}: BusinessProcessListEmptyProps) => {
  const { t } = useTranslation();
  // Not an access error: a viewer can read the list, and it is empty. The hint names create actions they lack.
  const showHint = !isFirstRun || canCreate;

  return (
    <div
      className="tw:flex tw:flex-col tw:items-center tw:gap-1.5 tw:px-5 tw:py-12 tw:text-center"
      data-testid={
        isFirstRun ? 'business-process-empty' : 'business-process-no-results'
      }>
      <div className="tw:text-md tw:font-semibold tw:text-primary">
        {isFirstRun
          ? t('message.business-process-empty-title')
          : t('message.business-process-no-matching-title')}
      </div>
      {showHint && (
        <div className="tw:max-w-90 tw:text-sm tw:text-tertiary">
          {isFirstRun
            ? t('message.business-process-empty-hint')
            : t('message.business-process-no-matching-hint')}
        </div>
      )}
      {!isFirstRun && (
        <Button
          className="tw:mt-3"
          color="secondary"
          size="md"
          onPress={onClearFilters}>
          {t('label.clear-filter-plural')}
        </Button>
      )}
      {isFirstRun && canCreate && (
        <div className="tw:mt-3 tw:flex tw:gap-2">
          <Button color="secondary" size="md" onPress={onImport}>
            {t('label.import-bpmn')}
          </Button>
          <Button color="primary" size="md" onPress={onCreate}>
            {t('label.new-business-process')}
          </Button>
        </div>
      )}
    </div>
  );
};

export default BusinessProcessListEmpty;
