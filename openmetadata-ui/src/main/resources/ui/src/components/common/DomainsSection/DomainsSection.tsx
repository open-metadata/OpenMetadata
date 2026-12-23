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
import { Typography } from '@openmetadata/ui-core-components';
import { AxiosError } from 'axios';
import classNames from 'classnames';
import { compare } from 'fast-json-patch';
import { get, isEmpty } from 'lodash';
import React, { useCallback, useEffect, useMemo, useState } from 'react';
import { useTranslation } from 'react-i18next';
import {
  NO_DATA_PLACEHOLDER_CLASS_NAME,
  SUMMARY_SECTION_CLASS_NAME,
  SUMMARY_SECTION_HEADER_CLASS_NAME,
} from '../../../constants/EntitySummaryPanelUtils.constant';
import { EntityType } from '../../../enums/entity.enum';
import { EntityReference } from '../../../generated/entity/type';
import { useEntityRules } from '../../../hooks/useEntityRules';
import {
  getAPIfromSource,
  getEntityAPIfromSource,
} from '../../../utils/Assets/AssetsUtils';
import { getDomainsContentKey } from '../../../utils/DomainSyncUtils';
import { showErrorToast, showSuccessToast } from '../../../utils/ToastUtils';
import { AssetsUnion } from '../../DataAssets/AssetsSelectionModal/AssetSelectionModal.interface';
import DomainSelectableList from '../DomainSelectableList/DomainSelectableList.component';
import DomainTags from '../DomainTags/DomainTags';
import Loader from '../Loader/Loader';

const DOMAINS_SECTION_CLASS = classNames(
  'domains-section',
  SUMMARY_SECTION_CLASS_NAME
);
const DOMAINS_HEADER_CLASS = classNames(
  'domains-header',
  SUMMARY_SECTION_HEADER_CLASS_NAME
);
const DOMAINS_CONTENT_CLASS = 'domains-content tw:px-3.5';

interface DomainsSectionProps {
  domains?: EntityReference[];
  showEditButton?: boolean;
  entityType: EntityType;
  entityFqn?: string;
  entityId?: string;
  hasPermission?: boolean;
  onDomainUpdate?: (updatedDomains: EntityReference[]) => void;
  maxVisibleDomains?: number;
}

const DomainsSection: React.FC<DomainsSectionProps> = ({
  domains,
  showEditButton = true,
  entityType,
  entityFqn,
  entityId,
  hasPermission = false,
  onDomainUpdate,
  maxVisibleDomains = 3,
}) => {
  const { t } = useTranslation();
  const [isLoading, setIsLoading] = useState(false);
  const [activeDomains, setActiveDomains] = useState<EntityReference[]>([]);
  const { entityRules } = useEntityRules(entityType);

  // Sync activeDomains with domains prop, similar to DomainLabel
  useEffect(() => {
    let nextActiveDomains: EntityReference[] = [];

    if (domains) {
      if (Array.isArray(domains)) {
        nextActiveDomains = domains;
      } else {
        nextActiveDomains = [domains];
      }
    }

    // Shared content key, so this cannot drift from the other domain surfaces.
    setActiveDomains((prev) =>
      getDomainsContentKey(prev) === getDomainsContentKey(nextActiveDomains)
        ? prev
        : nextActiveDomains
    );
  }, [domains]);

  const updateActiveDomains = (
    entityDomains:
      | EntityReference
      | EntityReference[]
      | Record<string, never>
      | undefined
  ) => {
    if (!entityDomains) {
      setActiveDomains([]);

      return;
    }

    if (Array.isArray(entityDomains)) {
      setActiveDomains(entityDomains);

      return;
    }

    const newActiveDomains = isEmpty(entityDomains)
      ? []
      : [entityDomains as EntityReference];
    setActiveDomains(newActiveDomains);
  };

  const handleDomainSave = useCallback(
    async (selectedDomain: EntityReference | EntityReference[] | undefined) => {
      // A cleared single-select arrives as `undefined`.
      const nextDomains = selectedDomain ?? [];
      if (!entityId || !entityType || !entityFqn) {
        showErrorToast(t('message.entity-details-required'));

        return;
      }

      try {
        setIsLoading(true);

        const entityDetails = getEntityAPIfromSource(entityType as AssetsUnion)(
          entityFqn,
          { fields: 'domains' }
        );

        const entityDetailsResponse = await entityDetails;

        if (!entityDetailsResponse) {
          setIsLoading(false);

          return;
        }

        let domainsToSave: EntityReference[];
        if (Array.isArray(nextDomains)) {
          domainsToSave = nextDomains;
        } else if (isEmpty(nextDomains)) {
          domainsToSave = [];
        } else {
          domainsToSave = [nextDomains];
        }

        // Create JSON patch
        const jsonPatch = compare(entityDetailsResponse, {
          ...entityDetailsResponse,
          domains: domainsToSave,
        });

        // Only proceed if there are changes
        if (jsonPatch.length === 0) {
          setIsLoading(false);

          return;
        }

        // Make the API call
        const api = getAPIfromSource(entityType as AssetsUnion);
        const res = await api(entityId, jsonPatch);

        // Update internal state
        const entityDomains = get(res, 'domains', {});
        updateActiveDomains(entityDomains);

        // Show success message
        showSuccessToast(
          t('server.update-entity-success', {
            entity: t('label.domain-plural'),
          })
        );

        // Call the callback
        if (onDomainUpdate) {
          onDomainUpdate(domainsToSave);
        }

        setIsLoading(false);
      } catch (error) {
        setIsLoading(false);
        showErrorToast(
          error as AxiosError,
          t('server.entity-updating-error', {
            entity: t('label.domain-lowercase-plural'),
          })
        );
      }
    },
    [entityId, entityType, entityFqn, onDomainUpdate, t]
  );

  const loadingState = useMemo(() => <Loader size="small" />, []);

  const domainsDisplay = useMemo(
    () => (
      <div className="domains-display">
        <DomainTags domains={activeDomains} maxVisible={maxVisibleDomains} />
      </div>
    ),
    [activeDomains, maxVisibleDomains]
  );

  const selectableList = useMemo(() => {
    return (
      showEditButton &&
      hasPermission && (
        <DomainSelectableList
          hasPermission={hasPermission}
          multiple={entityRules.canAddMultipleDomains}
          selectedDomain={activeDomains}
          onUpdate={handleDomainSave}
        />
      )
    );
  }, [showEditButton, hasPermission, activeDomains, handleDomainSave]);

  if (isLoading) {
    return (
      <div className={DOMAINS_SECTION_CLASS}>
        <div className={DOMAINS_HEADER_CLASS}>
          <Typography size="text-xs" weight="semibold">
            {t('label.domain-plural')}
          </Typography>
        </div>
        <div className={DOMAINS_CONTENT_CLASS}>{loadingState}</div>
      </div>
    );
  }

  if (!activeDomains.length) {
    return (
      <div className={DOMAINS_SECTION_CLASS}>
        <div className={DOMAINS_HEADER_CLASS}>
          <Typography size="text-xs" weight="semibold">
            {t('label.domain-plural')}
          </Typography>
          {selectableList}
        </div>
        <div className={DOMAINS_CONTENT_CLASS}>
          <Typography className={NO_DATA_PLACEHOLDER_CLASS_NAME}>
            {t('label.no-entity-assigned', {
              entity: t('label.domain-plural'),
            })}
          </Typography>
        </div>
      </div>
    );
  }

  return (
    <div className={DOMAINS_SECTION_CLASS}>
      <div className={DOMAINS_HEADER_CLASS}>
        <Typography size="text-xs" weight="semibold">
          {t('label.domain-plural')}
        </Typography>
        {selectableList}
      </div>
      <div className={DOMAINS_CONTENT_CLASS}>{domainsDisplay}</div>
    </div>
  );
};

export default DomainsSection;
