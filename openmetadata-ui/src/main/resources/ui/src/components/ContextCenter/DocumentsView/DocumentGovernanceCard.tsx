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

import { Box, Card, Owner, Typography } from '@openmetadata/ui-core-components';
import { AxiosError } from 'axios';
import classNames from 'classnames';
import { compare } from 'fast-json-patch';
import { differenceBy } from 'lodash';
import { FC, useCallback, useMemo } from 'react';
import { useTranslation } from 'react-i18next';
import { DOCUMENT_LINKABLE_ASSET_QUERY_FILTER } from '../../../constants/ContextCenter.constants';
import {
  SUMMARY_SECTION_CLASS_NAME,
  SUMMARY_SECTION_HEADER_CLASS_NAME,
} from '../../../constants/EntitySummaryPanelUtils.constant';
import { EntityType } from '../../../enums/entity.enum';
import { ResourceEntity } from '../../../enums/permissions.enum';
import { ContextFile } from '../../../generated/entity/data/contextFile';
import { EntityReference } from '../../../generated/entity/type';
import { TagLabel } from '../../../generated/type/tagLabel';
import { useEntityPermissions } from '../../../hooks/useEntityPermissions/useEntityPermissions';
import { useEntityRules } from '../../../hooks/useEntityRules';
import {
  addContextFileRelatedEntities,
  getContextFileById,
  removeContextFileRelatedEntities,
  updateContextFile,
} from '../../../rest/assetAPI';
import { getTierTags } from '../../../utils/TablePureUtils';
import { showErrorToast, showSuccessToast } from '../../../utils/ToastUtils';
import DataProductsSection from '../../common/DataProductsSection/DataProductsSection';
import DomainsSection from '../../common/DomainsSection/DomainsSection';
import GlossaryTermsSection from '../../common/GlossaryTermsSection/GlossaryTermsSection';
import Loader from '../../common/Loader/Loader';
import TagsSection from '../../common/TagsSection/TagsSection';
import TierSection from '../../common/TierSection/TierSection';
import { UserTeamSelectableList } from '../../common/UserTeamSelectableList/UserTeamSelectableList.component';
import RelatedDataAssets from '../../KnowledgeCenter/RelatedDataAssets/RelatedDataAssets';
import { DocumentGovernanceCardProps } from './DocumentsView.interface';

/**
 * Owners, domains, data products, tier, glossary terms, tags and linked data assets of a document,
 * as on every other entity.
 */
const DocumentGovernanceCard: FC<DocumentGovernanceCardProps> = ({
  file,
  onFileUpdated,
  onFileRefreshed,
  isDetailLoaded = true,
}) => {
  const { t } = useTranslation();
  const { entityRules } = useEntityRules(EntityType.CONTEXT_FILE);
  const {
    canEditAll,
    canEditOwners,
    canEditDomains,
    canEditTier,
    canEditTags,
    canEditGlossaryTerms,
  } = useEntityPermissions(
    ResourceEntity.CONTEXT_FILE,
    { id: file.id },
    { deleted: file.deleted }
  );

  const tier = useMemo(() => getTierTags(file.tags ?? []), [file.tags]);

  const patchFile = useCallback(
    async <K extends 'owners' | 'tags'>(
      field: K,
      value: ContextFile[K],
      entityLabel: string
    ) => {
      try {
        // An unset field must diff as a whole-field add: a replace of a missing path is rejected.
        const current =
          file[field] === undefined ? {} : { [field]: file[field] };
        const updated = await updateContextFile(
          file.id,
          compare(current, { [field]: value })
        );
        onFileUpdated?.(updated);
        showSuccessToast(
          t('server.update-entity-success', { entity: entityLabel })
        );

        return updated;
      } catch (error) {
        showErrorToast(error as AxiosError);

        throw error;
      }
    },
    [file, onFileUpdated, t]
  );

  const handleTagsUpdate = useCallback(
    async (tags: TagLabel[]) =>
      (await patchFile('tags', tags, t('label.tag-plural'))).tags,
    [patchFile, t]
  );

  const handleGlossaryTermsUpdate = useCallback(
    async (tags: TagLabel[]) =>
      (await patchFile('tags', tags, t('label.glossary-term-plural'))).tags,
    [patchFile, t]
  );

  const handleOwnersUpdate = useCallback(
    // The owner picker does not await this, so a rethrow would surface as an unhandled rejection;
    // patchFile has already shown the error.
    async (owners?: EntityReference[]) => {
      await patchFile('owners', owners ?? [], t('label.owner-plural')).catch(
        () => undefined
      );
    },
    [patchFile, t]
  );

  // Link and unlink by id, not by list index: the panel's list can be stale (e.g. another user
  // linked an asset since it loaded). Run in turn so the last response carries both changes, and
  // hand up whichever call was saved even if the next one fails; no rethrow, as RelatedDataAssets
  // would toast the error again.
  const handleRelatedEntitiesUpdate = useCallback(
    async (relatedEntities: EntityReference[] = []) => {
      const current = file.relatedEntities ?? [];
      const removed = differenceBy(current, relatedEntities, 'id');
      const added = differenceBy(relatedEntities, current, 'id');
      let updated: ContextFile | undefined;
      try {
        if (removed.length > 0) {
          updated = await removeContextFileRelatedEntities(file.id, removed);
        }
        if (added.length > 0) {
          updated = await addContextFileRelatedEntities(file.id, added);
        }
        if (updated) {
          showSuccessToast(
            t('server.update-entity-success', {
              entity: t('label.data-asset-plural'),
            })
          );
        }
      } catch (error) {
        showErrorToast(error as AxiosError);
      } finally {
        if (updated) {
          onFileUpdated?.(updated);
        }
      }
    },
    [file.id, file.relatedEntities, onFileUpdated, t]
  );

  // TierSection, DomainsSection and DataProductsSection save on their own and hand up only the
  // field, so re-read the file to keep its version, updatedAt and updatedBy in step with the server.
  const reloadFile = useCallback(async () => {
    try {
      onFileRefreshed?.(await getContextFileById(file.id));
    } catch (error) {
      showErrorToast(error as AxiosError);
    }
  }, [file.id, onFileRefreshed]);

  if (!isDetailLoaded) {
    return (
      <Card className="tw:shrink-0" data-testid="document-governance-loading">
        <Loader size="small" />
      </Card>
    );
  }

  return (
    <>
      <Card className="tw:shrink-0" data-testid="document-governance-card">
        <Box className="tw:py-4" direction="col" gap={4}>
          <div
            className={classNames(
              'owners-section',
              SUMMARY_SECTION_CLASS_NAME
            )}>
            <div
              className={classNames(
                'owners-header',
                SUMMARY_SECTION_HEADER_CLASS_NAME
              )}>
              <Typography size="text-xs" weight="semibold">
                {t('label.owner-plural')}
              </Typography>
              {canEditOwners && (
                <UserTeamSelectableList
                  hasPermission={canEditOwners}
                  multiple={{
                    team: entityRules.canAddMultipleTeamOwner,
                    user: entityRules.canAddMultipleUserOwners,
                  }}
                  owner={file.owners}
                  triggerDataTestId="edit-owners"
                  onUpdate={handleOwnersUpdate}
                />
              )}
            </div>
            <div className="owners-content tw:px-3.5">
              <Owner
                hasPermission={canEditOwners}
                isCompactView={false}
                owners={file.owners}
                showLabel={false}
              />
            </div>
          </div>
          <DomainsSection
            domains={file.domains}
            entityFqn={file.fullyQualifiedName}
            entityId={file.id}
            entityType={EntityType.CONTEXT_FILE}
            hasPermission={canEditDomains}
            key={`domains-${file.id}-${file.domains?.length ?? 0}`}
            onDomainUpdate={reloadFile}
          />
          <TierSection
            entityId={file.id}
            entityType={EntityType.CONTEXT_FILE}
            hasPermission={canEditTier}
            key={`tier-${file.id}-${tier?.tagFQN ?? 'no-tier'}`}
            tags={file.tags}
            tier={tier}
            onTierUpdate={reloadFile}
          />
          <GlossaryTermsSection
            entityId={file.id}
            entityType={EntityType.CONTEXT_FILE}
            hasPermission={canEditGlossaryTerms}
            key={`glossary-terms-${file.id}-${file.tags?.length ?? 0}`}
            tags={file.tags}
            onGlossaryTermsUpdate={handleGlossaryTermsUpdate}
          />
          <TagsSection
            entityId={file.id}
            entityType={EntityType.CONTEXT_FILE}
            hasPermission={canEditTags}
            key={`tags-${file.id}-${file.tags?.length ?? 0}`}
            tags={file.tags}
            onTagsUpdate={handleTagsUpdate}
          />
          <DataProductsSection
            activeDomains={file.domains}
            dataProducts={file.dataProducts}
            entityId={file.id}
            entityType={EntityType.CONTEXT_FILE}
            hasPermission={canEditAll}
            key={`data-products-${file.id}-${file.dataProducts?.length ?? 0}`}
            onDataProductsUpdate={reloadFile}
          />
        </Box>
      </Card>
      {/* The panel body is a scrolling flex column; without this the card shrinks to nothing. */}
      <div className="tw:shrink-0">
        {/* Keyed by file, as an open form otherwise saves one document's picks onto the next. */}
        <RelatedDataAssets
          hasPermission={canEditAll}
          key={`related-data-assets-${file.id}`}
          queryFilter={DOCUMENT_LINKABLE_ASSET_QUERY_FILTER}
          relatedDataAssets={file.relatedEntities}
          onRelatedDataAssetsUpdate={handleRelatedEntitiesUpdate}
        />
      </div>
    </>
  );
};

export default DocumentGovernanceCard;
