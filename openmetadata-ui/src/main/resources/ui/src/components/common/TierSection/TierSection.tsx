/*
 *  Copyright 2025 Collate.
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
import {
  Box,
  ButtonUtility,
  ClassificationTag,
  Typography,
} from '@openmetadata/ui-core-components';
import { Edit01 } from '@openmetadata/ui-core-components/icons';
import React, { useCallback, useMemo } from 'react';
import { useTranslation } from 'react-i18next';
import { NO_DATA_PLACEHOLDER_CLASS_NAME } from '../../../constants/EntitySummaryPanelUtils.constant';
import { Tag } from '../../../generated/entity/classification/tag';
import { TagLabel, TagSource } from '../../../generated/type/tagLabel';
import { useEditableSection } from '../../../hooks/useEditableSection';
import { updateEntityField } from '../../../utils/EntityUpdateUtils';
import { getTagName, getTagRedirectLink } from '../../../utils/TagsPureUtils';
import Loader from '../Loader/Loader';
import TierCard from '../TierCard/TierCard';
import { TierSectionProps } from './TierSection.interface';

const TierSection: React.FC<TierSectionProps> = ({
  tier,
  tags = [],
  showEditButton = true,
  hasPermission = false,
  entityId,
  entityType,
  onTierUpdate,
}) => {
  const { t } = useTranslation();

  const {
    isLoading,
    popoverOpen,
    displayData: displayTier,
    setDisplayData: setDisplayTier,
    setIsLoading,
    startEditing,
    completeEditing,
    cancelEditing,
  } = useEditableSection<TagLabel | undefined>(tier);

  const handleSaveWithTier = useCallback(
    async (selectedTier?: Tag) => {
      setIsLoading(true);

      const updatedTags = tags.filter((tag) => !tag.tagFQN.startsWith('Tier.'));

      if (selectedTier) {
        updatedTags.push({
          tagFQN: selectedTier.fullyQualifiedName ?? '',
          name: selectedTier.name,
          description: selectedTier.description,
          source: TagSource.Classification,
          labelType: 'Manual',
          state: 'Confirmed',
        } as TagLabel);
      }

      const result = await updateEntityField({
        entityId,
        entityType,
        fieldName: 'tags',
        currentValue: tags,
        newValue: updatedTags,
        entityLabel: t('label.tier'),
        onSuccess: (updatedTagsList) => {
          const newTier = updatedTagsList.find((tag) =>
            tag.tagFQN.startsWith('Tier.')
          );
          setDisplayTier(newTier);

          onTierUpdate?.(newTier);
          completeEditing();
        },
        t,
      });

      if (result.success && result.data === tags) {
        const newTier = result.data.find((tag) =>
          tag.tagFQN.startsWith('Tier.')
        );
        setDisplayTier(newTier);
        onTierUpdate?.(newTier);
        completeEditing();
      } else if (!result.success) {
        setIsLoading(false);
      }
    },
    [
      entityId,
      entityType,
      tags,
      onTierUpdate,
      t,
      setDisplayTier,
      setIsLoading,
      completeEditing,
    ]
  );

  // The picker owns the toggle; a button onClick would reopen it after a close.
  const handlePopoverOpenChange = (open: boolean) =>
    open ? startEditing() : cancelEditing();

  const handleTierSelection = async (selectedTier?: Tag) => {
    await handleSaveWithTier(selectedTier);
  };

  const loadingState = useMemo(
    () => (
      <Box
        align="center"
        className="tier-loading-container tw:min-h-10"
        justify="center">
        <Loader size="small" />
      </Box>
    ),
    []
  );

  const tierDisplay = useMemo(
    () => (
      <div className="tier-display">
        {displayTier ? (
          <div className="d-flex flex-col gap-2">
            <ClassificationTag
              color={displayTier.style?.color}
              data-testid="Tier"
              href={getTagRedirectLink(displayTier)}
              icon={displayTier.style?.iconURL}
              label={getTagName(displayTier)}
              maxWidth={200}
              size="sm"
              tooltip={getTagName(displayTier)}
            />
          </div>
        ) : (
          <Typography className={NO_DATA_PLACEHOLDER_CLASS_NAME}>
            {t('label.no-entity-assigned', {
              entity: t('label.tier'),
            })}
          </Typography>
        )}
      </div>
    ),
    [displayTier, t]
  );

  const tierContent = useMemo(() => {
    if (isLoading) {
      return loadingState;
    }

    return tierDisplay;
  }, [isLoading, loadingState, tierDisplay]);

  const canShowEditButton = showEditButton && hasPermission && !isLoading;

  return (
    <Box
      className="tier-section tw:gap-2.5 tw:border-b-[0.6px] tw:border-subtle tw:px-3.5 tw:pb-4"
      direction="col">
      <Box align="center" className="tier-header" gap={2}>
        <Typography size="text-xs" weight="semibold">
          {t('label.tier')}
        </Typography>
        {canShowEditButton && (
          <TierCard
            currentTier={displayTier?.tagFQN}
            open={popoverOpen}
            updateTier={handleTierSelection}
            onOpenChange={handlePopoverOpenChange}>
            <ButtonUtility
              data-testid="edit-icon-tier"
              icon={Edit01}
              tooltip={t('label.edit-entity', {
                entity: t('label.tier'),
              })}
            />
          </TierCard>
        )}
      </Box>
      <div className="tier-content">{tierContent}</div>
    </Box>
  );
};

export default TierSection;
