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
  AvatarGroup,
  Badge,
  BadgeWithDot,
  Box,
  Button,
  ButtonUtility,
  Card,
  DataProductTag,
  DomainTag,
  OwnerAvatarStack,
  Table,
  toOwnerRefs,
} from '@openmetadata/ui-core-components';
import {
  CheckCircle,
  ClipboardCheck,
} from '@openmetadata/ui-core-components/icons';
import classNames from 'classnames';
import { useTranslation } from 'react-i18next';
import { Link, useNavigate } from 'react-router-dom';
import { useCurrentUserIds } from '../../../components/discovery/personal-space/InboxPage/useCurrentUserIds';
import { useRegistryReviewTasks } from '../../../hooks/governance/useRegistryReviewTasks';
import { getTextFromHtmlString } from '../../../utils/BlockEditorPureUtils';
import { formatDate } from '../../../utils/date-time/DateTimeUtils';
import { getEntityName } from '../../../utils/EntityNameUtils';
import { getRequestAuthor } from '../../../utils/GlossaryReview/GlossaryReview.utils';
import {
  getAIRegistryDetailPath,
  getAIRegistryReviewPath,
} from '../../../utils/RouterUtils';
import {
  formatReviewCreatedAt,
  RegistryRow,
  RegistryView,
} from './RegistryBrowse.utils';
import {
  getRegistryPresentation,
  getRegistryStatusColor,
  REGISTRY_BOARD_ICONS,
  REGISTRY_CARD_DOMAIN_CHIP,
  REGISTRY_CARD_SHADOW,
  REGISTRY_RESULT_STYLES,
  REGISTRY_STAGE_COLORS,
  REGISTRY_STATUS_LABELS,
  REGISTRY_TABLE_PILL,
} from './RegistryPresentation.constants';

interface RegistryResultsProps {
  rows: RegistryRow[];
  view: RegistryView;
}

export default function RegistryResults({ rows, view }: RegistryResultsProps) {
  const navigate = useNavigate();
  const { t, i18n } = useTranslation();
  const viewerIds = useCurrentUserIds();
  const { tasksByAsset, assignedTasksByAsset } = useRegistryReviewTasks(
    rows.filter((row) => row.status === 'In Review').map((row) => row.id),
    viewerIds
  );
  const reviewLink = (row: RegistryRow) => {
    const taskId = assignedTasksByAsset.get(row.id)?.id;
    if (!taskId) {
      return null;
    }
    const path = getAIRegistryReviewPath(
      row.entityType,
      row.fullyQualifiedName,
      taskId
    );

    if (view !== 'table') {
      return (
        <ButtonUtility
          color="secondary"
          href={path}
          icon={ClipboardCheck}
          size="sm"
          tooltip={t('label.review')}
        />
      );
    }

    return (
      <Button
        className="tw:font-semibold"
        color="link-color"
        href={path}
        size="xs">
        {t('label.review')}
      </Button>
    );
  };
  const week = new Intl.NumberFormat(i18n.language, {
    style: 'unit',
    unit: 'day',
    unitDisplay: 'narrow',
  }).format(7);

  const statusLabel = (status?: string) =>
    status ? t(REGISTRY_STATUS_LABELS[status] ?? status) : t('label.no-status');
  const statusBadge = (status?: string) =>
    status ? (
      <BadgeWithDot
        className={REGISTRY_TABLE_PILL}
        color={getRegistryStatusColor(status)}
        size="sm"
        type="pill-color">
        {statusLabel(status)}
      </BadgeWithDot>
    ) : (
      '—'
    );
  const renderOwner = (row: RegistryRow) => {
    if (!row.owners?.length) {
      const { unassignedAvatar, unassignedLabel } =
        REGISTRY_RESULT_STYLES[view];

      return (
        <Box align="center" gap={2}>
          <span
            aria-hidden
            className={`${unassignedAvatar} tw:shrink-0 tw:rounded-full tw:border tw:border-dashed tw:border-primary`}
          />
          <span
            className={classNames(
              unassignedLabel,
              'tw:font-medium',
              view === 'cards' ? 'tw:text-tertiary' : 'tw:text-error-primary'
            )}>
            {t('label.unassigned')}
          </span>
        </Box>
      );
    }
    const owners = toOwnerRefs(row.owners);
    if (view === 'board') {
      return <AvatarGroup avatarSize={18} owners={owners} variant="subtle" />;
    }

    return (
      <OwnerAvatarStack
        avatarSize={view === 'table' ? 24 : 20}
        className={
          view === 'cards'
            ? 'tw:[&_[data-avatar]>span]:text-[8px] tw:[&_a]:leading-[15px]'
            : undefined
        }
        owners={owners}
        variant="subtle"
      />
    );
  };
  const requestDetails = (row: RegistryRow) => {
    const task = tasksByAsset.get(row.id);
    if (!task) {
      return null;
    }
    const author = getRequestAuthor(task);
    const createdAt = task.createdAt;
    const time = formatReviewCreatedAt(createdAt, i18n.language);
    if (!author && !time) {
      return null;
    }

    return (
      <span className="tw:mt-1 tw:block tw:text-[11.5px] tw:leading-3.5 tw:font-medium tw:whitespace-nowrap tw:text-tertiary">
        {author}
        {author && time && ' · '}
        {time && createdAt !== undefined && (
          <time dateTime={new Date(createdAt).toISOString()}>{time}</time>
        )}
      </span>
    );
  };
  const assetParts = (row: RegistryRow) => {
    const {
      icon: Icon,
      className,
      labelKey,
    } = getRegistryPresentation(row.entityType, row.applicationType);
    const label = t(labelKey);
    const compact = view === 'board';
    const styles = REGISTRY_RESULT_STYLES[view];
    const name = (
      <Box
        align={view === 'cards' ? 'start' : 'center'}
        className={compact ? undefined : 'tw:gap-2.5!'}
        gap={2}>
        <span
          className={classNames(
            'tw:flex tw:shrink-0 tw:items-center tw:justify-center tw:rounded-lg',
            'tw:bg-[color-mix(in_oklch,currentColor_10%,var(--tw-background-color-surface))]!',
            styles.tile,
            className
          )}>
          <Icon aria-hidden className={styles.icon} />
        </span>
        <Box
          className={view === 'table' ? 'tw:min-w-0' : 'tw:min-w-0 tw:flex-1'}
          direction="col">
          <Link
            className={`tw:min-w-0 tw:truncate tw:font-semibold tw:text-primary tw:hover:text-brand-secondary ${styles.name}`}
            title={getEntityName(row)}
            to={getAIRegistryDetailPath(
              row.entityType,
              row.fullyQualifiedName
            )}>
            {getEntityName(row)}
          </Link>
          {!compact && (
            <span
              className={`tw:truncate tw:font-medium tw:text-tertiary ${
                view === 'table'
                  ? 'tw:text-[11.5px] tw:leading-3.5'
                  : 'tw:text-xs tw:leading-[15px]'
              }`}>
              {view === 'cards'
                ? label
                : row.deployment || row.fullyQualifiedName}
            </span>
          )}
        </Box>
      </Box>
    );
    const domains = row.domains?.length ? (
      <Box className="tw:[&>.tag-accent]:bg-surface!" gap={1} wrap="wrap">
        {row.domains.map((ref) => (
          <DomainTag
            className={classNames(
              'tw:h-[19px] tw:rounded-md tw:border-l-[3px]! tw:px-2 tw:py-0 tw:text-[12.5px] tw:font-medium! tw:shadow-none',
              view === 'cards'
                ? REGISTRY_CARD_DOMAIN_CHIP
                : 'tw:border-l-brand! tw:leading-none!'
            )}
            color="var(--tw-text-color-secondary)"
            key={ref.id}
            label={getEntityName(ref)}
          />
        ))}
      </Box>
    ) : (
      <span>
        {t('label.no-entity', { entity: t('label.domain-lowercase') })}
      </span>
    );
    const products = row.dataProducts?.length ? (
      <Box gap={1} wrap="wrap">
        {row.dataProducts.map((ref) => (
          <DataProductTag
            key={ref.id}
            label={getEntityName(ref)}
            variant="neutral"
          />
        ))}
      </Box>
    ) : (
      <span>{t('label.none')}</span>
    );

    return { name, label, domains, products, owner: renderOwner(row) };
  };
  const renderCard = (row: RegistryRow) => {
    const { name, label, domains, products, owner } = assetParts(row);

    return (
      <Card
        className={`tw:min-w-0 tw:border-secondary tw:bg-surface tw:hover:shadow-md ${
          view === 'board'
            ? 'tw:rounded-[10px] tw:shadow-xs'
            : REGISTRY_CARD_SHADOW
        }`}
        key={row.id}
        size="sm">
        <Card.Content
          className={
            view === 'board' ? 'tw:px-3 tw:py-2.5' : 'tw:px-4 tw:py-3.5'
          }>
          {name}
          {view === 'board' ? (
            <Box
              align="center"
              className={classNames(
                'tw:mt-2 tw:gap-1.5! tw:leading-none',
                row.status === 'In Review' ? 'tw:min-h-6' : 'tw:min-h-4.5'
              )}
              justify="between">
              <span className="tw:min-w-0 tw:flex-1 tw:truncate tw:text-[11.5px] tw:leading-3.5 tw:font-medium tw:text-tertiary">
                {label}
              </span>
              {reviewLink(row)}
              {owner}
            </Box>
          ) : (
            <>
              <p className="tw:mt-2.5 tw:mb-0 tw:h-9 tw:overflow-hidden tw:text-[12.5px] tw:leading-[1.5] tw:text-secondary">
                {row.description && getTextFromHtmlString(row.description)}
              </p>
              <Box
                align="center"
                className="tw:mt-2.5 tw:gap-1.5! tw:text-[12.5px] tw:leading-[15px] tw:font-medium tw:text-quaternary"
                wrap="wrap">
                {domains}
                {products}
              </Box>
              <Box
                align="center"
                className={classNames(
                  'tw:mt-3.5 tw:flex-wrap tw:border-t tw:border-utility-gray-blue-100 tw:pt-3',
                  row.status === 'In Review'
                    ? 'tw:min-h-[39px]'
                    : 'tw:min-h-[37px]'
                )}
                gap={2}
                justify="between">
                {owner}
                <Box align="center" className="tw:ms-auto" gap={2}>
                  {statusBadge(row.status)}
                  {reviewLink(row)}
                </Box>
              </Box>
            </>
          )}
        </Card.Content>
      </Card>
    );
  };
  if (view === 'board') {
    const columns = new Map<string | undefined, RegistryRow[]>(
      Object.keys(REGISTRY_BOARD_ICONS).map((status) => [status, []])
    );
    rows.forEach((row) => {
      const bucket = columns.get(row.status);
      if (bucket) {
        bucket.push(row);
      } else {
        columns.set(row.status, [row]);
      }
    });

    return (
      <div className="tw:grid tw:auto-cols-[minmax(11.25rem,1fr)] tw:grid-flow-col tw:items-start tw:normal-nums tw:gap-3 tw:overflow-x-auto tw:px-6 tw:py-5">
        {Array.from(columns, ([status, bucket]) => {
          const Icon = REGISTRY_BOARD_ICONS[status ?? ''] ?? CheckCircle;

          return (
            <section
              aria-label={statusLabel(status)}
              className="tw:min-h-50 tw:rounded-xl tw:border tw:border-utility-gray-blue-100 tw:bg-canvas tw:p-2.5"
              key={status ?? 'none'}>
              <Box
                align="center"
                className="tw:min-h-8.75 tw:px-1.5 tw:pt-1 tw:pb-2.5"
                gap={2}>
                <Icon aria-hidden className="tw:size-3.5 tw:text-fg-tertiary" />
                <h2 className="tw:m-0 tw:flex-1 tw:text-[12.5px] tw:leading-[15px] tw:font-semibold tw:text-primary">
                  {statusLabel(status)}
                </h2>
                <Badge
                  className="tw:bg-surface! tw:px-1.75 tw:py-px tw:text-[11px] tw:leading-3.5 tw:font-semibold tw:text-tertiary"
                  color="gray"
                  size="sm"
                  type="pill-color">
                  {bucket.length}
                </Badge>
              </Box>
              <Box direction="col" gap={2}>
                {bucket.length ? (
                  bucket.map(renderCard)
                ) : (
                  <span className="tw:p-4 tw:text-center tw:text-xs tw:text-tertiary">
                    —
                  </span>
                )}
              </Box>
            </section>
          );
        })}
      </div>
    );
  }
  if (view === 'cards') {
    return (
      <div className="tw:grid tw:auto-rows-max tw:grid-cols-[repeat(auto-fill,minmax(20rem,1fr))] tw:gap-3.5 tw:overflow-auto tw:px-6 tw:py-5 tw:normal-nums">
        {rows.map(renderCard)}
      </div>
    );
  }

  return (
    <Table
      stickyHeader
      aria-label={t('label.ai-registry')}
      className={classNames(
        'tw:border-separate tw:border-spacing-0 tw:normal-nums',
        'tw:[&_td]:border-b tw:[&_td]:border-utility-gray-blue-100 tw:[&_td]:px-3.5 tw:[&_td]:py-3 tw:[&_td]:after:hidden tw:[&_tbody_tr]:h-[55px]',
        'tw:[&_th]:h-[37px] tw:[&_th]:border-b tw:[&_th]:border-secondary tw:dark:[&_th]:border-primary tw:[&_th]:bg-surface tw:[&_th]:px-3.5 tw:[&_th]:uppercase',
        'tw:[&_th_span]:text-[11.5px] tw:[&_th_span]:leading-3.5 tw:[&_th_span]:tracking-[0.04em]'
      )}
      containerClassName="tw:min-h-0 tw:overflow-auto"
      size="sm">
      <Table.Header bordered={false}>
        <Table.Head isRowHeader id="asset" label={t('label.asset')} />
        <Table.Head id="type" label={t('label.type')} />
        <Table.Head id="owner" label={t('label.owner')} />
        <Table.Head id="domain" label={t('label.domain')} />
        <Table.Head id="products" label={t('label.data-product-plural')} />
        <Table.Head id="status" label={t('label.status')} />
        <Table.Head id="stage" label={t('label.stage')} />
        <Table.Head id="usage" label={`${t('label.usage')} · ${week}`} />
        <Table.Head id="pii" label={t('label.pii-uppercase')} />
        <Table.Head id="registered" label={t('label.registered')} />
        <Table.Head id="actions">
          <span className="tw:sr-only">{t('label.action-plural')}</span>
        </Table.Head>
      </Table.Header>
      <Table.Body>
        {rows.map((row) => {
          const { name, label, domains, products, owner } = assetParts(row);
          const noPII = row.accessesPII === false ? t('label.no') : '—';
          const path = getAIRegistryDetailPath(
            row.entityType,
            row.fullyQualifiedName
          );

          return (
            <Table.Row
              className={
                row.status === 'In Review' ? 'tw:h-[67px]!' : undefined
              }
              id={row.id}
              key={row.id}
              onAction={() => navigate(path)}>
              <Table.Cell className="tw:max-w-71.25 tw:min-w-68">
                {name}
              </Table.Cell>
              <Table.Cell className="tw:min-w-35.75">
                <Badge
                  className={`tw:bg-utility-gray-100 ${REGISTRY_TABLE_PILL}`}
                  color="gray"
                  size="sm"
                  type="pill-color">
                  {label}
                </Badge>
              </Table.Cell>
              <Table.Cell className="tw:min-w-34.5 tw:whitespace-nowrap">
                {owner}
              </Table.Cell>
              <Table.Cell className="tw:min-w-44 tw:text-[12.5px] tw:font-medium tw:text-quaternary">
                {domains}
              </Table.Cell>
              <Table.Cell className="tw:min-w-45.5 tw:text-[12.5px] tw:font-medium tw:text-quaternary">
                {products}
              </Table.Cell>
              <Table.Cell className="tw:min-w-41.75">
                <Box align="start" direction="col">
                  {statusBadge(row.status)}
                  {requestDetails(row)}
                </Box>
              </Table.Cell>
              <Table.Cell>
                {row.developmentStage ? (
                  <Badge
                    className="tw:px-2.25 tw:py-0.75 tw:text-[12.5px] tw:leading-[15px] tw:font-semibold"
                    color={
                      REGISTRY_STAGE_COLORS[row.developmentStage] ?? 'gray'
                    }
                    size="sm"
                    type="color">
                    {row.developmentStage}
                  </Badge>
                ) : (
                  '—'
                )}
              </Table.Cell>
              <Table.Cell>
                {row.weeklyUsage?.toLocaleString() ?? '—'}
              </Table.Cell>
              <Table.Cell>
                {row.accessesPII ? (
                  <BadgeWithDot
                    className={REGISTRY_TABLE_PILL}
                    color="warning"
                    size="sm"
                    type="pill-color">
                    {t('label.pii-uppercase')}
                  </BadgeWithDot>
                ) : (
                  noPII
                )}
              </Table.Cell>
              <Table.Cell>
                {row.registeredAt !== undefined
                  ? formatDate(row.registeredAt)
                  : '—'}
              </Table.Cell>
              <Table.Cell>{reviewLink(row)}</Table.Cell>
            </Table.Row>
          );
        })}
      </Table.Body>
    </Table>
  );
}
