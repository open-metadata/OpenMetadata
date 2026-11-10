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
import { useTranslation } from 'react-i18next';
import CreatePlaceholder from '../../../../components/common/EmptyPlaceholder/CreatePlaceholder';
import NoDataPlaceholder from '../../../../components/common/EmptyPlaceholder/NoDataPlaceholder';
import NoFilteredResultsPlaceholder from '../../../../components/common/EmptyPlaceholder/NoFilteredResultsPlaceholder';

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

  const placeholder = () => {
    if (!isFirstRun) {
      return (
        <NoFilteredResultsPlaceholder
          description={t('message.business-process-no-match-description')}
          title={t('message.business-process-no-match-title')}
          onClearFilters={onClearFilters}
        />
      );
    }
    // Not an access error: the viewer can read the list, and it is empty.
    if (!canCreate) {
      return (
        <NoDataPlaceholder title={t('message.business-process-empty-title')} />
      );
    }

    return (
      <CreatePlaceholder
        actions={[
          {
            key: 'import',
            label: t('label.import-bpmn'),
            color: 'secondary',
            size: 'md',
            onPress: onImport,
          },
          {
            key: 'create',
            label: t('label.new-business-process'),
            color: 'primary',
            size: 'md',
            onPress: onCreate,
          },
        ]}
        description={t('message.business-process-empty-description')}
        title={t('message.business-process-empty-title')}
      />
    );
  };

  return (
    <div
      className="tw:relative tw:min-h-70 tw:flex-1"
      data-testid={
        isFirstRun ? 'business-process-empty' : 'business-process-no-results'
      }>
      {placeholder()}
    </div>
  );
};

export default BusinessProcessListEmpty;
