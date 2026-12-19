/*
 *  Copyright 2023 Collate.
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

import { Button as CoreButton } from '@openmetadata/ui-core-components';
import { File02, Plus } from '@openmetadata/ui-core-components/icons';
import { EntityStatus } from '../../../generated/entity/data/glossaryTerm';
import NoDataPlaceholder from '../../common/EmptyPlaceholder/NoDataPlaceholder';
import { GlossaryTermEmptyPlaceholderProps } from './GlossaryTermTab.interface';

// A top-level glossary always allows adding terms; for a glossary term,
// sub-terms can only be added once the parent term is approved.
const canCreateGlossaryTerm = (
  canCreate: boolean,
  isGlossary: boolean,
  glossaryTermStatus: EntityStatus | null
) => canCreate && (isGlossary || glossaryTermStatus === EntityStatus.Approved);

const GlossaryTermEmptyPlaceholder = ({
  canCreate,
  isGlossary,
  glossaryTermStatus,
  containerRef,
  onAddGlossaryTermClick,
  t,
}: GlossaryTermEmptyPlaceholderProps) => {
  const canCreateTerm = canCreateGlossaryTerm(
    canCreate,
    isGlossary,
    glossaryTermStatus
  );

  return (
    <div
      className="tw:relative tw:flex tw:items-center tw:justify-center glossary-terms-empty-container tw:min-h-90 tw:flex-1 tw:overflow-auto"
      ref={containerRef}>
      <NoDataPlaceholder
        data-testid={`create-error-placeholder-${t('label.glossary-term')}`}
        description={t('message.glossary-term-empty-description')}
        footer={
          canCreateTerm ? (
            <CoreButton
              color="primary"
              data-testid="add-placeholder-button"
              iconLeading={Plus}
              size="sm"
              onPress={onAddGlossaryTermClick}>
              {t('label.new-term')}
            </CoreButton>
          ) : undefined
        }
        icon={<File02 className="tw:text-fg-warning-primary" />}
        title={t('message.add-the-first-term')}
      />
    </div>
  );
};

export default GlossaryTermEmptyPlaceholder;
