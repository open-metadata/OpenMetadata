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
import {
  Alert,
  Badge,
  BadgeWithIcon,
  Box,
  Card,
  Divider,
  Owner,
  PageLayout,
  Typography,
} from '@openmetadata/ui-core-components';
import { AxiosError } from 'axios';
import { useCallback, useEffect, useMemo, useState } from 'react';
import { useTranslation } from 'react-i18next';
import { useNavigate } from 'react-router-dom';
import DocumentTitle from '../../../components/common/DocumentTitle/DocumentTitle';
import NoDataPlaceholder from '../../../components/common/EmptyPlaceholder/NoDataPlaceholder';
import PermissionPlaceholder from '../../../components/common/EmptyPlaceholder/PermissionPlaceholder';
import SomethingWentWrongPlaceholder from '../../../components/common/EmptyPlaceholder/SomethingWentWrongPlaceholder';
import HeaderBreadcrumb from '../../../components/common/HeaderBreadcrumb/HeaderBreadcrumb.component';
import Loader from '../../../components/common/Loader/Loader';
import ContractDetailSections from '../../../components/data-contract/ContractDetailSections/ContractDetailSections';
import ContractYamlDiff from '../../../components/data-contract/ContractYamlDiff/ContractYamlDiff';
import ContractViewSwitchTab from '../../../components/DataContract/ContractViewSwitchTab/ContractViewSwitchTab.component';
import EntityVersionTimeLine from '../../../components/Entity/EntityVersionTimeLine/EntityVersionTimeLine';
import { DataContractMode } from '../../../constants/DataContract.constants';
import { EntityTabs, EntityType } from '../../../enums/entity.enum';
import { ResourceEntity } from '../../../enums/permissions.enum';
import { DataContract } from '../../../generated/entity/data/dataContract';
import { EntityHistory } from '../../../generated/type/entityHistory';
import { Include } from '../../../generated/type/include';
import { useEntityPermissions } from '../../../hooks/useEntityPermissions/useEntityPermissions';
import { useFqn } from '../../../hooks/useFqn';
import { getContract, getContractVersions } from '../../../rest/contractAPI';
import {
  getContractVersionPair,
  isValidationOnlyChange,
  parseContractVersions,
} from '../../../utils/DataContract/DataContractVersionUtils';
import { getEntityName } from '../../../utils/EntityNameUtils';
import { getEntityStatusBadgeConfig } from '../../../utils/EntityStatusUtils';
import Fqn from '../../../utils/Fqn';
import {
  getDataContractVersionPath,
  getEntityDetailsPath,
} from '../../../utils/RouterUtils';
import { showErrorToast } from '../../../utils/ToastUtils';
import { useRequiredParams } from '../../../utils/useRequiredParams';
import { VERSION_TIMELINE_WIDTH } from './DataContractVersionPage.constants';

const DataContractVersionPage = () => {
  const { t } = useTranslation();
  const navigate = useNavigate();
  const { fqn } = useFqn();
  const { version = '' } = useRequiredParams<{ version: string }>();
  const [mode, setMode] = useState<DataContractMode>(DataContractMode.UI);
  const [contract, setContract] = useState<DataContract>();
  const [versionList, setVersionList] = useState<EntityHistory>(
    {} as EntityHistory
  );
  const [isVersionListLoading, setIsVersionListLoading] = useState(true);
  const [hasLoadError, setHasLoadError] = useState(false);
  const [reloadCount, setReloadCount] = useState(0);

  const { hasViewAccess, isLoading: isPermissionLoading } =
    useEntityPermissions(ResourceEntity.DATA_CONTRACT, fqn, {
      enabled: Boolean(fqn),
    });

  useEffect(() => {
    let isStale = false;

    const fetchVersions = async () => {
      setIsVersionListLoading(true);
      setHasLoadError(false);
      try {
        const latest = await getContract(fqn, { include: Include.All });
        const history = await getContractVersions(latest.id);
        if (!isStale) {
          setContract(latest);
          setVersionList(history);
        }
      } catch (error) {
        if (!isStale) {
          setHasLoadError(true);
        }
        showErrorToast(error as AxiosError);
      } finally {
        if (!isStale) {
          setIsVersionListLoading(false);
        }
      }
    };

    if (hasViewAccess) {
      fetchVersions();
    }

    return () => {
      isStale = true;
    };
  }, [fqn, hasViewAccess, reloadCount]);

  const versions = useMemo(
    () => parseContractVersions(versionList),
    [versionList]
  );

  const { current, previous } = useMemo(
    () => getContractVersionPair(versions, version),
    [versions, version]
  );

  const entity = current?.entity ?? contract?.entity;
  const entityContractPath = entity
    ? getEntityDetailsPath(
        entity.type as EntityType,
        entity.fullyQualifiedName ?? '',
        EntityTabs.CONTRACT
      )
    : '';

  const breadcrumbItems = useMemo(() => {
    const parentParts = Fqn.split(entity?.fullyQualifiedName ?? '').slice(
      0,
      -1
    );

    return [
      ...parentParts.map((label) => ({ label })),
      ...(entity
        ? [{ label: getEntityName(entity), href: entityContractPath }]
        : []),
      { label: getEntityName(current ?? contract) },
    ];
  }, [entity, entityContractPath, current, contract]);

  const handleVersionChange = useCallback(
    (selectedVersion: string) =>
      navigate(getDataContractVersionPath(fqn, selectedVersion)),
    [fqn, navigate]
  );

  // Without a loaded contract the entity is unknown, so go back to wherever the user came from.
  const handleBack = useCallback(
    () => (entityContractPath ? navigate(entityContractPath) : navigate(-1)),
    [entityContractPath, navigate]
  );

  const handleReload = useCallback(
    () => setReloadCount((count) => count + 1),
    []
  );

  const isValidationOnly = isValidationOnlyChange(current?.changeDescription);
  const { color: statusColor, icon: statusIcon } = getEntityStatusBadgeConfig(
    current?.entityStatus
  );

  const versionContent = useMemo(() => {
    if (!current) {
      return (
        <div className="tw:relative tw:min-h-90 tw:w-full">
          {hasLoadError ? (
            <SomethingWentWrongPlaceholder
              data-testid="contract-version-load-error"
              onReload={handleReload}
            />
          ) : (
            <NoDataPlaceholder data-testid="contract-version-not-found" />
          )}
        </div>
      );
    }

    return (
      <Card data-testid="contract-version-card">
        <Box
          align="center"
          className="tw:w-full tw:px-6 tw:py-4"
          data-testid="contract-version-header"
          gap={4}
          justify="between">
          <Box direction="col" gap={1}>
            <Typography
              ellipsis
              as="h1"
              data-testid="contract-title"
              size="text-lg"
              weight="semibold">
              {getEntityName(current)}
            </Typography>
            <Box align="center" gap={2} wrap="wrap">
              <BadgeWithIcon
                color={statusColor}
                iconLeading={statusIcon}
                size="sm"
                type="pill-color">
                {current.entityStatus ?? t('label.approved')}
              </BadgeWithIcon>
              <Divider
                className="tw:mx-2 tw:h-4.5 tw:self-center"
                orientation="vertical"
              />
              <Typography>{`${t('label.owner-plural')} : `}</Typography>
              <Owner
                avatarSize={24}
                isCompactView={false}
                maxVisibleOwners={5}
                owners={current.owners ?? []}
                showLabel={false}
              />
              <Divider
                className="tw:mx-2 tw:h-4.5 tw:self-center"
                orientation="vertical"
              />
              <Typography>{`${t('label.reviewer-plural')} : `}</Typography>
              <Owner
                avatarSize={24}
                isCompactView={false}
                maxVisibleOwners={5}
                owners={current.reviewers ?? []}
                showLabel={false}
              />
              <Divider
                className="tw:mx-2 tw:h-4.5 tw:self-center"
                orientation="vertical"
              />
              <Typography>{`${t('label.version')} : `}</Typography>
              <Badge
                color="purple"
                data-testid="contract-version-badge"
                size="sm"
                type="pill-color">
                {version}
              </Badge>
            </Box>
          </Box>
          <ContractViewSwitchTab handleModeChange={setMode} mode={mode} />
        </Box>
        <Card.Content>
          <Box direction="col" gap={4}>
            {isValidationOnly && (
              <Alert
                data-testid="contract-version-validation-only"
                title={t('message.contract-version-validation-only')}
                variant="brand"
              />
            )}
            {mode === DataContractMode.YAML ? (
              !isValidationOnly && (
                <ContractYamlDiff
                  contract={current}
                  previousContract={previous}
                />
              )
            ) : (
              <div className="contract-detail-container tw:w-19/20 tw:pl-4">
                <ContractDetailSections
                  contract={current}
                  previousContract={previous}
                />
              </div>
            )}
          </Box>
        </Card.Content>
      </Card>
    );
  }, [
    current,
    previous,
    hasLoadError,
    handleReload,
    isValidationOnly,
    mode,
    statusColor,
    statusIcon,
    version,
    t,
  ]);

  const pageContent = useMemo(() => {
    if (isPermissionLoading || (hasViewAccess && isVersionListLoading)) {
      return (
        <PageLayout.Content>
          <Loader />
        </PageLayout.Content>
      );
    }

    if (!hasViewAccess) {
      return (
        <PageLayout.Content>
          <div className="tw:relative tw:min-h-90 tw:w-full">
            <PermissionPlaceholder
              data-testid="contract-version-permission-placeholder"
              permissionValue={t('label.view-entity', {
                entity: t('label.data-contract'),
              })}
            />
          </div>
        </PageLayout.Content>
      );
    }

    return (
      <>
        <PageLayout.Header>
          <HeaderBreadcrumb items={breadcrumbItems} />
        </PageLayout.Header>
        <PageLayout.Content>{versionContent}</PageLayout.Content>
        {/* The timeline is fixed to the viewport edge; the panel keeps the content clear of it. */}
        <PageLayout.RightPanel
          aria-label={t('label.version-plural-history')}
          bordered={false}
          width={VERSION_TIMELINE_WIDTH}>
          <EntityVersionTimeLine
            currentVersion={version}
            entityType={EntityType.DATA_CONTRACT}
            versionHandler={handleVersionChange}
            versionList={versionList}
            onBack={handleBack}
          />
        </PageLayout.RightPanel>
      </>
    );
  }, [
    isPermissionLoading,
    hasViewAccess,
    isVersionListLoading,
    breadcrumbItems,
    versionContent,
    version,
    versionList,
    handleVersionChange,
    handleBack,
    t,
  ]);

  return (
    <PageLayout data-testid="data-contract-version-page">
      <DocumentTitle
        title={t('label.entity-version-detail-plural', {
          entity: getEntityName(contract),
        })}
      />
      {pageContent}
    </PageLayout>
  );
};

export default DataContractVersionPage;
