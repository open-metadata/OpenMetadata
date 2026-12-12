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
  Badge,
  Box,
  Button,
  ButtonUtility,
  Card,
  PageLayout,
  Tabs,
} from '@openmetadata/ui-core-components';
import { ClockRewind, Edit01 } from '@openmetadata/ui-core-components/icons';
import { useQuery, useQueryClient } from '@tanstack/react-query';
import { isAxiosError } from 'axios';
import classNames from 'classnames';
import { useState } from 'react';
import { useTranslation } from 'react-i18next';
import {
  Link,
  useNavigate,
  useParams,
  useSearchParams,
} from 'react-router-dom';
import { ActivityFeedTabs } from '../../../components/ActivityFeed/ActivityFeedTab/ActivityFeedTab.interface';
import DocumentTitle from '../../../components/common/DocumentTitle/DocumentTitle';
import NoDataPlaceholder from '../../../components/common/EmptyPlaceholder/NoDataPlaceholder';
import PermissionPlaceholder from '../../../components/common/EmptyPlaceholder/PermissionPlaceholder';
import SomethingWentWrongPlaceholder from '../../../components/common/EmptyPlaceholder/SomethingWentWrongPlaceholder';
import Loader from '../../../components/common/Loader/Loader';
import RichTextEditorPreviewerNew from '../../../components/common/RichTextEditor/RichTextEditorPreviewNew';
import TaskDetailPanel from '../../../components/discovery/personal-space/InboxPage/components/TaskDetailPanel';
import { INBOX_TASK_ID_PARAM } from '../../../components/discovery/personal-space/personalSpace.constants';
import RegistryAssetActions from '../../../components/governance/ai-registry/RegistryAssetActions';
import RegistryAssetForm from '../../../components/governance/ai-registry/RegistryAssetForm';
import {
  AIRegistryEntityType,
  isAIRegistryEntityType,
} from '../../../constants/aiRegistry.constants';
import { ROUTES } from '../../../constants/constants';
import { UUID_REGEX } from '../../../constants/regex.constants';
import { EntityTabs } from '../../../enums/entity.enum';
import { useIsAiMode } from '../../../hooks/useAppMode';
import {
  getRegistryAssetDetail,
  getRegistryAssetVersion,
  RegistryAsset,
  RegistryAssetType,
} from '../../../rest/aiRegistryAPI';
import { getEntityName } from '../../../utils/EntityNameUtils';
import { getAIRegistryDetailPath } from '../../../utils/RouterUtils';
import { getRegistrySections } from './RegistryDetail.utils';

import RegistryAssetHeader from './RegistryAssetHeader';
import RegistryAssetSearch from './RegistryAssetSearch';
import { RegistrySection } from './RegistryDetail.types';
import RegistryDetailContent from './RegistryDetailContent';
import RegistryDetailEditor, {
  useRegistryEditor,
} from './RegistryDetailEditor';
import RegistryMetadata, { RegistryProperties } from './RegistryMetadata';
import RegistrySocialActions from './RegistrySocialActions';
import RegistryVersionHistory from './RegistryVersionHistory';

const REGISTRY_DETAIL_QUERY = 'ai-registry-detail';

function useRegistryReviewLink() {
  const { entityType, fqn, tab, subTab } = useParams();
  const [searchParams] = useSearchParams();
  const isTasksTab =
    tab === EntityTabs.ACTIVITY_FEED && subTab === ActivityFeedTabs.TASKS;
  if (!isTasksTab || searchParams.size !== 1 || !entityType || !fqn) {
    return undefined;
  }
  const taskId = searchParams.get(INBOX_TASK_ID_PARAM);

  return taskId && UUID_REGEX.test(taskId)
    ? { taskId, restrictedAsset: { type: entityType, fullyQualifiedName: fqn } }
    : undefined;
}

function DetailError({
  isCurrentAsset,
  error,
  onReload,
}: {
  isCurrentAsset: boolean;
  error: unknown;
  onReload: () => void;
}) {
  const { t } = useTranslation();
  const linkedReview = useRegistryReviewLink();
  const status = isAxiosError(error) ? error.response?.status : undefined;
  if (status === 403) {
    return isCurrentAsset && linkedReview ? (
      <TaskDetailPanel key={linkedReview.taskId} {...linkedReview} />
    ) : (
      <PermissionPlaceholder />
    );
  }
  if (status === 404) {
    return <NoDataPlaceholder title={t('label.page-not-found')} />;
  }

  return <SomethingWentWrongPlaceholder onReload={onReload} />;
}

function resolveTab(type: AIRegistryEntityType, tab?: string) {
  const aliases: Record<string, string> = {
    executions: type === 'mcpServer' ? 'sessions' : 'runs',
    metrics: 'performance',
    related: 'configuration',
    'system-prompt': 'template',
  };

  return tab && (aliases[tab] ?? tab);
}

function RegistryDetailTabs({
  asset,
  type,
  fqn,
  version,
  metadataOnly,
  onRefresh,
}: {
  asset: RegistryAsset;
  type: AIRegistryEntityType;
  fqn: string;
  version: string;
  metadataOnly: boolean;
  onRefresh: () => void;
}) {
  const { t } = useTranslation();
  const navigate = useNavigate();
  const params = useParams();
  const { editField, permissions } = useRegistryEditor();
  const descriptionEdit = editField('description');
  const sections: RegistrySection[] = [
    ...getRegistrySections(asset, metadataOnly),
    ...(permissions.canViewCustomFields
      ? [{ id: 'custom', label: 'label.custom-property-plural' }]
      : []),
    {
      id: EntityTabs.ACTIVITY_FEED,
      label: 'label.activity-feed-and-task-plural',
    },
  ].filter(
    (section) =>
      !version ||
      !['lineage', 'runs', 'sessions', EntityTabs.ACTIVITY_FEED].includes(
        section.id
      )
  );
  const requested = resolveTab(type, params.tab);
  const current =
    sections.find((section) => section.id === requested) ?? sections[0];
  const base = getAIRegistryDetailPath(type, fqn);
  const content = (
    <RegistryDetailContent
      asset={asset}
      current={current}
      custom={<RegistryProperties asset={asset} type={type} />}
      fqn={fqn}
      historical={Boolean(version)}
      type={type}
      onRefresh={onRefresh}
    />
  );
  const filesEdit =
    current.id === 'files' &&
    'instructions' in asset &&
    asset.source?.type !== 'Git' &&
    editField('files');

  return (
    <Tabs
      className="tw:min-w-0"
      selectedKey={current.id}
      onSelectionChange={(key) => navigate(`${base}/${key}`)}>
      <Tabs.List
        aria-label={t('label.details')}
        className="tw:gap-3"
        type="underline"
        variant="card">
        {sections.map((section) => (
          <Tabs.Item
            badge={section.count || undefined}
            id={section.id}
            key={section.id}>
            {t(section.label)}
          </Tabs.Item>
        ))}
      </Tabs.List>
      <Tabs.Panel className="tw:@container tw:pt-3" id={current.id}>
        {current === sections[0] ? (
          <div className="tw:grid tw:items-start tw:gap-3 tw:@2xl:grid-cols-[minmax(0,1fr)_minmax(16rem,21.25rem)]">
            <Box className="tw:min-w-0" direction="col" gap={3}>
              <Card className="tw:shadow-xs" size="sm">
                <Card.Header
                  className="tw:px-5 tw:pt-4 tw:pb-0"
                  hasDivider={false}
                  title={
                    <Box align="center" gap={1}>
                      <h2 className="tw:m-0 tw:text-sm tw:font-semibold">
                        {t('label.description')}
                      </h2>
                      {descriptionEdit && (
                        <ButtonUtility
                          icon={Edit01}
                          size="xs"
                          tooltip={t('label.edit-entity', {
                            entity: t('label.description'),
                          })}
                          onClick={descriptionEdit}
                        />
                      )}
                    </Box>
                  }
                />
                <Card.Content className="tw:px-5 tw:pt-2 tw:pb-4 tw:text-sm">
                  {asset.description ? (
                    <RichTextEditorPreviewerNew
                      enableSeeMoreVariant={false}
                      markdown={asset.description}
                    />
                  ) : (
                    t('label.no-description')
                  )}
                </Card.Content>
              </Card>
              {content}
            </Box>
            <RegistryMetadata asset={asset} fqn={fqn} type={type} />
          </div>
        ) : (
          <Box direction="col" gap={3}>
            {filesEdit && (
              <Box>
                <Button
                  color="secondary"
                  iconLeading={Edit01}
                  size="sm"
                  onPress={filesEdit}>
                  {t('label.edit-entity', { entity: t('label.file-plural') })}
                </Button>
              </Box>
            )}
            {content}
          </Box>
        )}
      </Tabs.Panel>
    </Tabs>
  );
}

function useRegistryDetail(
  type: AIRegistryEntityType,
  fqn: string,
  version: string
) {
  const latest = useQuery({
    queryKey: [REGISTRY_DETAIL_QUERY, type, fqn],
    queryFn: ({ signal }) => getRegistryAssetDetail(type, fqn, signal),
    retry: false,
  });
  const id = latest.data?.asset.id ?? '';
  const historical = useQuery({
    queryKey: ['ai-registry-version', type, id, version],
    queryFn: () => getRegistryAssetVersion(type, id, version),
    enabled: Boolean(id && version),
    retry: false,
  });
  const detail = version && !latest.isError ? historical : latest;
  const asset = version ? historical.data : latest.data?.asset;

  return {
    latest,
    detail,
    id,
    asset,
    metadataOnly: latest.data?.metadataOnly ?? true,
  };
}

function DetailToolbar({
  asset,
  fqn,
  type,
  historical,
  onRefresh,
  onVersions,
}: {
  asset: RegistryAsset;
  fqn: string;
  type: AIRegistryEntityType;
  historical: boolean;
  onRefresh: () => Promise<unknown>;
  onVersions: () => void;
}) {
  const { t } = useTranslation();

  return (
    <>
      {!historical && (
        <RegistrySocialActions
          asset={asset}
          fqn={fqn}
          type={type}
          onRefresh={onRefresh}
        />
      )}
      {asset.version != null && (
        <Button
          aria-label={t('label.version-history')}
          color="tertiary"
          iconLeading={ClockRewind}
          size="sm"
          onPress={onVersions}>
          {asset.version}
        </Button>
      )}
    </>
  );
}

function getFqn(asset: RegistryAsset) {
  return asset.fullyQualifiedName ?? asset.name;
}

function AssetDetails({
  type,
  fqn,
}: {
  type: AIRegistryEntityType;
  fqn: string;
}) {
  const { t } = useTranslation();
  const navigate = useNavigate();
  const client = useQueryClient();
  const isAiMode = useIsAiMode();
  const [editing, setEditing] = useState<RegistryAsset>();
  const [showVersions, setShowVersions] = useState(false);
  const [version, setVersion] = useState('');
  const { latest, detail, id, asset, metadataOnly } = useRegistryDetail(
    type,
    fqn,
    version
  );
  const title = t('label.ai-registry');
  const backToLatest = () => setVersion('');
  const back = (
    <Link to={ROUTES.AI_REGISTRY}>
      {t('label.back-to-entity', { entity: title })}
    </Link>
  );

  if (detail.isLoading) {
    return <Loader />;
  }
  if (!asset || detail.isError) {
    return (
      <PageLayout>
        <DocumentTitle title={title} />
        <PageLayout.PageHeader
          actions={
            version ? (
              <Button onPress={backToLatest}>
                {t('label.back-to-latest')}
              </Button>
            ) : (
              back
            )
          }
          title={title}
        />
        <PageLayout.Content className="tw:relative">
          <DetailError
            error={detail.error}
            isCurrentAsset={!version}
            onReload={() => void detail.refetch()}
          />
        </PageLayout.Content>
      </PageLayout>
    );
  }
  const name = getEntityName(asset);
  const onSaved = (savedType: RegistryAssetType, saved: RegistryAsset) => {
    const newFqn = getFqn(saved);
    setEditing(undefined);
    client.setQueryData([REGISTRY_DETAIL_QUERY, savedType, newFqn], {
      asset: saved,
      metadataOnly,
    });
    void client.invalidateQueries({ queryKey: ['ai-registry-list'] });
    void client.invalidateQueries({
      queryKey: [REGISTRY_DETAIL_QUERY, savedType, newFqn],
    });
    void client.invalidateQueries({
      queryKey: ['ai-registry-history', type, id],
    });
    if (newFqn !== fqn || savedType !== type) {
      navigate(getAIRegistryDetailPath(savedType, newFqn), { replace: true });
    }
  };

  return (
    // The asset header card carries the breadcrumb and the asset title, so AI
    // mode needs no page header of its own.
    <PageLayout className={classNames({ 'tw:p-0!': !isAiMode })}>
      <DocumentTitle title={name} />
      <PageLayout.Content
        className={classNames({
          'tw:bg-canvas tw:px-3 tw:py-4 tw:md:px-5': !isAiMode,
        })}>
        <RegistryDetailEditor
          asset={asset}
          historical={Boolean(version)}
          type={type}
          onSave={(saved) => onSaved(type, saved)}>
          <Box direction="col" gap={3}>
            {version && (
              <Box align="center" gap={2}>
                <Badge color="warning" size="sm">
                  {t('label.read-only')}
                </Badge>
                <Button color="link-color" size="sm" onPress={backToLatest}>
                  {t('label.back-to-latest')}
                </Button>
              </Box>
            )}
            <RegistryAssetHeader
              actions={
                !version && (
                  <RegistryAssetActions
                    asset={asset}
                    type={type}
                    onEdit={() => setEditing(asset)}
                    onSaved={onSaved}
                    onVersions={() => setShowVersions(true)}
                  />
                )
              }
              asset={asset}
              fqn={getFqn(asset)}
              toolbar={
                <>
                  {isAiMode && <RegistryAssetSearch asAction key={fqn} />}
                  <DetailToolbar
                    asset={asset}
                    fqn={fqn}
                    historical={Boolean(version)}
                    type={type}
                    onRefresh={latest.refetch}
                    onVersions={() => setShowVersions(true)}
                  />
                </>
              }
              type={type}
            />
            <RegistryDetailTabs
              asset={asset}
              fqn={fqn}
              metadataOnly={metadataOnly}
              type={type}
              version={version}
              onRefresh={() => void latest.refetch()}
            />
          </Box>
        </RegistryDetailEditor>
      </PageLayout.Content>
      {showVersions && (
        <RegistryVersionHistory
          id={id}
          type={type}
          version={String(asset.version)}
          onClose={() => setShowVersions(false)}
          onSelect={(value) => {
            setVersion(
              value === String(latest.data?.asset.version) ? '' : value
            );
            setShowVersions(false);
          }}
        />
      )}
      {editing && (
        <RegistryAssetForm
          asset={editing}
          metadataOnly={metadataOnly}
          type={type}
          onClose={() => setEditing(undefined)}
          onSaved={onSaved}
        />
      )}
    </PageLayout>
  );
}

export default function AIRegistryDetailPage() {
  const { entityType = '', fqn = '' } = useParams();
  const { t } = useTranslation();

  return isAIRegistryEntityType(entityType) && fqn ? (
    <AssetDetails fqn={fqn} key={`${entityType}/${fqn}`} type={entityType} />
  ) : (
    <PageLayout>
      <DocumentTitle title={t('label.ai-registry')} />
      <PageLayout.PageHeader
        actions={<Link to={ROUTES.AI_REGISTRY}>{t('label.ai-registry')}</Link>}
        title={t('label.page-not-found')}
      />
    </PageLayout>
  );
}
