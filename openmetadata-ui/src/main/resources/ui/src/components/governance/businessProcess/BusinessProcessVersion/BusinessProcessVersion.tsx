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
import { useQuery } from '@tanstack/react-query';
import { FC, lazy, useMemo } from 'react';
import { useTranslation } from 'react-i18next';
import { EntityType } from '../../../../enums/entity.enum';
import {
  BusinessProcess,
  ChangeDescription,
} from '../../../../generated/entity/data/businessProcess';
import { EntityHistory } from '../../../../generated/type/entityHistory';
import { TagLabel } from '../../../../generated/type/tagLabel';
import { getBusinessProcessDocument } from '../../../../rest/businessProcessAPI';
import { publishLabels } from '../../../../utils/BpmnDocumentUtils';
import {
  getCommonExtraInfoForVersionDetails,
  getEntityVersionByField,
} from '../../../../utils/EntityVersionUtilsPure';
import withSuspenseFallback, {
  TAB_CONTENT_FALLBACK,
} from '../../../AppRouter/withSuspenseFallback';
import Description from '../../../common/EntityDescription/Description';
import Loader from '../../../common/Loader/Loader';
import { TitleLink } from '../../../common/TitleBreadcrumb/TitleBreadcrumb.interface';
import DataAssetsVersionHeader from '../../../DataAssets/DataAssetsVersionHeader/DataAssetsVersionHeader';
import EntityVersionTimeLine from '../../../Entity/EntityVersionTimeLine/EntityVersionTimeLine';

const ProcessCanvas = withSuspenseFallback(
  lazy(() => import('../ProcessCanvas/ProcessCanvas')),
  TAB_CONTENT_FALLBACK
);

const CHANGE_LABELS = [
  ['elementsAdded', 'label.elements-added-count'],
  ['elementsRemoved', 'label.elements-removed-count'],
  ['elementsChanged', 'label.elements-changed-count'],
  ['flowsAdded', 'label.flows-added-count'],
  ['flowsRemoved', 'label.flows-removed-count'],
  ['flowsChanged', 'label.flows-changed-count'],
] as const;

export interface BusinessProcessVersionProps {
  version?: string;
  currentVersionData: BusinessProcess;
  isVersionLoading: boolean;
  owners: BusinessProcess['owners'];
  domains: BusinessProcess['domains'];
  tier: TagLabel;
  slashedName: unknown;
  versionList: EntityHistory;
  backHandler: () => void;
  versionHandler: (v: string) => void;
}

const BusinessProcessVersion: FC<BusinessProcessVersionProps> = ({
  version,
  currentVersionData,
  isVersionLoading,
  owners,
  domains,
  tier,
  slashedName,
  versionList,
  backHandler,
  versionHandler,
}) => {
  const { t } = useTranslation();
  const changeDescription =
    currentVersionData.changeDescription as ChangeDescription;
  const sha256 = currentVersionData.document?.sha256;

  const documentChanges = currentVersionData.document?.changes;
  const changeSummary = CHANGE_LABELS.filter(
    ([field]) => (documentChanges?.[field] ?? 0) > 0
  )
    .map(([field, key]) => t(key, { value: documentChanges?.[field] }))
    .join(' · ');

  const labels = useMemo(() => publishLabels(versionList), [versionList]);
  const label = labels.get(Number(version));

  const { data: xml } = useQuery({
    queryKey: ['businessProcessDocument', currentVersionData.id, sha256],
    queryFn: () => getBusinessProcessDocument(currentVersionData.id, version),
    enabled: Boolean(sha256),
  });

  const {
    ownerDisplayName,
    ownerRef,
    tierDisplayName,
    domainDisplayName,
    domainRef,
  } = useMemo(
    () =>
      getCommonExtraInfoForVersionDetails(
        changeDescription,
        owners,
        tier,
        domains
      ),
    [changeDescription, owners, tier, domains]
  );

  if (isVersionLoading) {
    return <Loader />;
  }

  return (
    <>
      <div className="version-data">
        <Box direction="col" gap={3}>
          <DataAssetsVersionHeader
            breadcrumbLinks={slashedName as TitleLink[]}
            currentVersionData={currentVersionData}
            deleted={Boolean(currentVersionData.deleted)}
            displayName={getEntityVersionByField(
              changeDescription,
              'displayName',
              currentVersionData.displayName
            )}
            domainDisplayName={domainDisplayName}
            domains={domainRef}
            entityType={EntityType.BUSINESS_PROCESS}
            ownerDisplayName={ownerDisplayName}
            ownerRef={ownerRef}
            tierDisplayName={tierDisplayName}
            version={label ? `${label} · ${version}` : version}
            onVersionClick={backHandler}
          />
          <Description
            description={getEntityVersionByField(
              changeDescription,
              'description',
              currentVersionData.description
            )}
            entityType={EntityType.BUSINESS_PROCESS}
            showActions={false}
          />
          {changeSummary && (
            <Typography
              as="p"
              color="secondary"
              data-testid="process-version-changes"
              size="text-sm">
              {changeSummary}
            </Typography>
          )}
          {xml ? (
            <div className="tw:h-[60vh]" data-testid="process-version-diagram">
              <ProcessCanvas xml={xml} />
            </div>
          ) : (
            <Typography as="p" size="text-sm">
              {t('label.no-entity', { entity: t('label.process') })}
            </Typography>
          )}
        </Box>
      </div>
      <EntityVersionTimeLine
        currentVersion={version ?? ''}
        entityType={EntityType.BUSINESS_PROCESS}
        versionHandler={versionHandler}
        versionLabels={labels}
        versionList={versionList}
        onBack={backHandler}
      />
    </>
  );
};

export default BusinessProcessVersion;
