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
import {
  Box,
  Breadcrumbs,
  Button as CoreButton,
  Card,
  Checkbox,
  ClassificationTag,
  Owner,
  Typography,
} from '@openmetadata/ui-core-components';
import { RankingDetails } from '@openmetadata/ui-core-components/icons';
import { useQueryClient } from '@tanstack/react-query';
import classNames from 'classnames';
import { isEmpty, isObject, isString, startCase, uniqueId } from 'lodash';
import type { ExtraInfo } from 'Models';
import { forwardRef, useCallback, useMemo } from 'react';
import { useTranslation } from 'react-i18next';
import { Link } from 'react-router-dom';
import { EntityType } from '../../../enums/entity.enum';
import {
  EntityStatus,
  GlossaryTerm,
} from '../../../generated/entity/data/glossaryTerm';
import { Table } from '../../../generated/entity/data/table';
import { EntityReference } from '../../../generated/entity/type';
import { AssetCertification } from '../../../generated/type/assetCertification';
import {
  SearchExplanation,
  TableColumnSearchSource,
} from '../../../interface/search.interface';
import { prefetchDashboard } from '../../../rest/queries/dashboardQuery';
import { prefetchPipeline } from '../../../rest/queries/pipelineQuery';
import { prefetchTable } from '../../../rest/queries/tableQuery';
import { prefetchTopic } from '../../../rest/queries/topicQuery';
import { getEntityName } from '../../../utils/EntityNameUtils';
import {
  highlightEntityNameAndDescription,
  renderHighlightedText,
} from '../../../utils/EntitySearchUtils';
import { stripMarkdown } from '../../../utils/RichTextStringUtils';
import searchClassBase from '../../../utils/SearchClassBase';
import { getUsagePercentile } from '../../../utils/TablePureUtils';
import { getTagName, getTagRedirectLink } from '../../../utils/TagsPureUtils';
import { useRequiredParams } from '../../../utils/useRequiredParams';
import CertificationTag from '../../common/CertificationTag/CertificationTag';
import DomainTags from '../../common/DomainTags/DomainTags';
import TableDataCardBody from '../../Database/TableDataCardBody/TableDataCardBody';
import { EntityStatusBadge } from '../../Entity/EntityStatusBadge/EntityStatusBadge.component';
import { SourceType } from '../../SearchedData/SearchedData.interface';
import './explore-search-card.less';
import { ExploreSearchCardProps } from './ExploreSearchCard.interface';

type TFunc = ReturnType<typeof useTranslation>['t'];

const RANKING_STAGE_LABEL_KEYS: Record<string, string> = {
  exactName: 'label.exact-name',
  closeName: 'label.close-name',
  structuralContext: 'label.structural-context',
  descriptionContext: 'label.description-context',
};

const RANKING_STAGE_DESCRIPTION_KEYS: Record<string, string> = {
  exactName: 'message.search-ranking-exact-name-explanation',
  closeName: 'message.search-ranking-close-name-explanation',
  structuralContext: 'message.search-ranking-structural-context-explanation',
  descriptionContext: 'message.search-ranking-description-context-explanation',
};

const MAX_RANKING_REASONS = 4;
const IGNORED_EXPLANATION_FIELDS = new Set(['deleted']);

const FUNCTION_SCORE_PREFIX = 'function score, score mode';
const MATCH_FILTER_PREFIX = 'match filter:';
const MAX_BOOST_DESCRIPTION = 'maxboost';
const CAPPED_SIGNAL_PREFIX = 'min of';
const SUMMED_SIGNAL_PREFIX = 'sum of';
const MAX_EXPLANATION_DEPTH = 8;

const formatScoreValue = (value: number) => value.toFixed(value >= 10 ? 2 : 4);

const normalizeDescription = (description: string) =>
  description.replace(/\s+/g, ' ').trim();

const startsWithDescription = (
  explanation: SearchExplanation | undefined,
  prefix: string
) =>
  Boolean(
    explanation &&
      normalizeDescription(explanation.description)
        .toLowerCase()
        .startsWith(prefix)
  );

const formatExplanationFieldMatch = (fieldValue: string) => {
  const fieldMatch = fieldValue.match(/^([^:]+):(.+?)(?: in \d+)?$/);

  if (!fieldMatch?.[1] || !fieldMatch?.[2]) {
    return;
  }

  const field = fieldMatch[1].replace(/\.keyword$/, '');

  return IGNORED_EXPLANATION_FIELDS.has(field)
    ? undefined
    : `${field}: ${fieldMatch[2]}`;
};

const getReadableExplanation = (description: string) => {
  const normalizedDescription = description.replace(/\s+/g, ' ').trim();
  const weightMatch = normalizedDescription.match(/^weight\(([^)]+)\)/i);
  if (weightMatch?.[1]) {
    return formatExplanationFieldMatch(weightMatch[1]);
  }

  const exactMatch = normalizedDescription.match(/^ConstantScore\(([^)]+)\)/i);
  if (exactMatch?.[1]) {
    return formatExplanationFieldMatch(exactMatch[1]);
  }

  const signalMatch = normalizedDescription.match(
    /^field value function: .*doc\['([^']+)'\]/i
  );
  if (signalMatch?.[1]) {
    return signalMatch[1];
  }

  return undefined;
};

/**
 * Elasticsearch renders the `function_score` clause as its own explanation subtree, so the tier,
 * status, usage and vote boosts never surface in the lexical `Reason` list — they are a sibling of
 * it. Returns that subtree along with the two ancestors that say how it folded into the final
 * score: an enclosing `min of` is the `max_boost` cap, and a `sum of` above that is
 * `boost_mode: sum`, which is what lets the score be split into lexical vs signal.
 */
const findSignalSubtree = (root?: SearchExplanation) => {
  let found:
    | {
        grandParent?: SearchExplanation;
        node: SearchExplanation;
        parent?: SearchExplanation;
      }
    | undefined;

  const visit = (
    node: SearchExplanation | undefined,
    parent: SearchExplanation | undefined,
    grandParent: SearchExplanation | undefined,
    depth: number
  ) => {
    if (!node || found || depth > MAX_EXPLANATION_DEPTH) {
      return;
    }

    if (startsWithDescription(node, FUNCTION_SCORE_PREFIX)) {
      found = { grandParent, node, parent };

      return;
    }

    node.details?.forEach((detail) => visit(detail, node, parent, depth + 1));
  };

  visit(root, undefined, undefined, 0);

  return found;
};

const getSignalLabel = (detail: SearchExplanation, baselineLabel: string) => {
  const description = normalizeDescription(detail.description);
  const fieldValueMatch = description.match(
    /^field value function: [^(]*\(doc\['([^']+)'\]/i
  );

  if (fieldValueMatch?.[1]) {
    return fieldValueMatch[1];
  }

  const filter = detail.details?.find((child) =>
    startsWithDescription(child, MATCH_FILTER_PREFIX)
  );

  if (!filter) {
    // The `match_all` weight every document receives, which exists so `boost_mode: multiply`
    // cannot zero out the lexical score. Naming it keeps the contributions adding up to the total.
    return baselineLabel;
  }

  const filterDescription = normalizeDescription(filter.description).slice(
    MATCH_FILTER_PREFIX.length
  );

  return getReadableExplanation(filterDescription) ?? filterDescription.trim();
};

const CheckboxCell = ({
  checked,
  showCheckboxes,
  onCheckboxChange,
  t,
}: {
  checked: boolean;
  showCheckboxes: boolean;
  onCheckboxChange?: (checked: boolean) => void;
  t: (key: string, options?: Record<string, unknown>) => string;
}) => {
  if (!showCheckboxes) {
    return null;
  }

  return (
    <div className="tw:relative tw:max-w-full tw:min-h-px tw:px-0.5 tw:flex-[0_0_25px]">
      <Checkbox
        aria-label={t('label.select-entity', { entity: t('label.asset') })}
        className="assets-checkbox"
        data-testid="asset-checkbox"
        isSelected={checked}
        size="md"
        onChange={(isSelected) => onCheckboxChange?.(isSelected)}
      />
    </div>
  );
};

const BreadcrumbAndScoreCell = ({
  breadcrumbItems,
  classNameForBreadcrumb,
  hideBreadcrumbs,
  score,
  t,
}: {
  breadcrumbItems: ReturnType<typeof searchClassBase.getEntityBreadcrumbItems>;
  classNameForBreadcrumb?: string;
  hideBreadcrumbs: boolean;
  score?: number;
  t: (key: string) => string;
}) => {
  if (hideBreadcrumbs) {
    return null;
  }

  return (
    <div className="tw:relative tw:max-w-full tw:min-h-px tw:px-0.5 tw:flex tw:flex-auto tw:items-center tw:justify-between">
      <Breadcrumbs
        autoCollapse
        className={classNames(
          'explore-search-card-breadcrumbs tw:min-w-0',
          classNameForBreadcrumb
        )}
        items={breadcrumbItems}
      />
      {score !== undefined && (
        <div className="flex items-center gap-1 score-container tw:rounded-md tw:bg-utility-blue-50 tw:p-1.5">
          <RankingDetails className="tw:text-utility-blue-700" size={12} />

          <Typography className="text-xs score">
            <span className="font-normal">
              {t('label.score-label').toUpperCase()}
            </span>
            <span className="font-semibold">{score.toFixed(4)}</span>
          </Typography>
        </div>
      )}
    </div>
  );
};

const EntityTitleColumn = ({
  breadcrumbs,
  entityIcon,
  entityLink,
  handlePrefetch,
  hasGlossaryTermStatus,
  openEntityInNewPage,
  source,
}: {
  breadcrumbs: ReturnType<typeof searchClassBase.getEntityBreadcrumbs>;
  entityIcon: React.ReactNode;
  entityLink: ReturnType<typeof searchClassBase.getEntityLink>;
  handlePrefetch: () => void;
  hasGlossaryTermStatus: boolean;
  openEntityInNewPage?: boolean;
  source: ExploreSearchCardProps['source'];
}) => (
  <div
    className="tw:relative tw:max-w-full tw:min-h-px tw:px-0.5 tw:flex-[0_0_100%]"
    data-testid={`${
      source.service?.name ? `${source.service.name}-` : 'explore-card-'
    }${source.name}`}>
    <div className="w-full d-flex items-center">
      {entityIcon}

      <Link
        className={classNames('d-flex no-underline line-height-22 ', {
          'w-max-full': !hasGlossaryTermStatus,
          'm-r-xs': hasGlossaryTermStatus,
        })}
        data-testid="entity-link"
        state={{ breadcrumbData: breadcrumbs }}
        target={searchClassBase.getSearchEntityLinkTarget(
          source,
          openEntityInNewPage
        )}
        to={isObject(entityLink) ? entityLink.pathname : entityLink}
        onFocus={handlePrefetch}
        onMouseEnter={handlePrefetch}>
        <Typography
          className="tw:text-link tw:wrap-anywhere tw:whitespace-normal"
          data-testid="entity-header-display-name"
          size="text-sm"
          weight="medium">
          {renderHighlightedText(searchClassBase.getEntityName(source))}
        </Typography>
      </Link>

      {/* Column docs carry the parent table's certification; a column isn't certified itself */}
      {source.entityType !== EntityType.TABLE_COLUMN &&
        !isEmpty((source as Table)?.certification?.tagLabel?.tagFQN) && (
          <div className="tw:ml-1.5">
            <CertificationTag
              certification={
                (source as Table).certification as AssetCertification
              }
            />
          </div>
        )}

      {hasGlossaryTermStatus && (
        <EntityStatusBadge
          status={
            (source as GlossaryTerm).entityStatus ?? EntityStatus.Approved
          }
        />
      )}
    </div>
  </div>
);

interface SignalBoosts {
  contributions: { label: string; value: number }[];
  isCapped: boolean;
  lexicalScore: number | undefined;
  maxBoost: number | undefined;
  rawTotal: number;
  total: number;
}

const MatchesSection = ({
  matches,
  t,
}: {
  matches: ExploreSearchCardProps['matches'];
  t: TFunc;
}) => {
  if (!matches?.length) {
    return null;
  }

  return (
    <div className="p-t-sm text-grey-muted text-xs" data-testid="matches-stats">
      <span>{`${t('label.matches')}:`}</span>
      {matches.map((data, i) => (
        <span className="m-l-xs" key={uniqueId()}>
          {`${data.value} ${t('label.in-lowercase')}
                ${startCase(data.key)}${i === matches.length - 1 ? '' : ','}`}
        </span>
      ))}
    </div>
  );
};

const SignalBoostsSection = ({
  signalBoosts,
  t,
}: {
  signalBoosts: SignalBoosts | undefined;
  t: TFunc;
}) => {
  if (!signalBoosts || signalBoosts.contributions.length === 0) {
    return null;
  }

  return (
    <div
      className="ranking-score-explanation tw:flex tw:flex-col tw:gap-1"
      data-testid="ranking-signal-boosts">
      <div className="ranking-details-header tw:flex tw:items-center tw:justify-between tw:gap-2">
        <Typography className="text-xs font-medium">
          {t('label.signal-boost-plural')}
        </Typography>
        <Typography
          className="text-xs"
          color="secondary"
          data-testid="ranking-signal-total">
          {signalBoosts.isCapped && signalBoosts.maxBoost !== undefined
            ? t('message.search-ranking-signal-capped', {
                max: formatScoreValue(signalBoosts.maxBoost),
                raw: formatScoreValue(signalBoosts.rawTotal),
              })
            : `+${formatScoreValue(signalBoosts.total)}`}
        </Typography>
      </div>
      {signalBoosts.contributions.map(({ label, value }) => (
        <Box
          align="baseline"
          className="ranking-score-contributor"
          data-testid="ranking-signal-contributor"
          gap={2}
          key={`${label}-${value}`}>
          <Typography className="text-xs font-medium tw:w-14 tw:shrink-0">
            {`+${formatScoreValue(value)}`}
          </Typography>
          <Typography className="text-xs tw:min-w-0" color="secondary">
            {label}
          </Typography>
        </Box>
      ))}
      {signalBoosts.lexicalScore !== undefined ? (
        <Typography
          className="text-xs"
          color="secondary"
          data-testid="ranking-score-breakdown">
          {t('message.search-ranking-score-breakdown', {
            lexical: formatScoreValue(signalBoosts.lexicalScore),
            signals: formatScoreValue(signalBoosts.total),
          })}
        </Typography>
      ) : null}
    </div>
  );
};

const RankingDetailsSection = ({
  rankingStages,
  score,
  scoreReasons,
  signalBoosts,
  t,
}: {
  rankingStages: { description: string; label: string; name: string }[];
  score: number | undefined;
  scoreReasons: { description: string; value: number }[];
  signalBoosts: SignalBoosts | undefined;
  t: TFunc;
}) => {
  if (rankingStages.length === 0 && score === undefined) {
    return null;
  }

  return (
    <Card
      className="ranking-details-container tw:mt-2"
      data-testid="ranking-details"
      size="sm"
      variant="muted">
      <Card.Content>
        <Box className="tw:gap-1.5" direction="col">
          <div className="ranking-details-header tw:flex tw:items-center tw:justify-between tw:gap-2">
            <Typography
              className="ranking-details-title tw:leading-4.5"
              size="text-xs"
              weight="semibold">
              {t('label.ranking-detail-plural')}
            </Typography>
            {score !== undefined && (
              <Typography
                className="ranking-details-score tw:leading-4.5"
                color="secondary"
                data-testid="ranking-score"
                size="text-xs">
                {t('label.score')}: {formatScoreValue(score)}
              </Typography>
            )}
          </div>
          {rankingStages.length > 0 ? (
            <div className="ranking-stage-list tw:flex tw:flex-col tw:gap-1">
              {rankingStages.map(({ description, label, name }) => (
                <Box
                  align="baseline"
                  className="ranking-stage-item"
                  colGap={2}
                  data-testid={`ranking-stage-${name}`}
                  key={name}>
                  <Typography className="text-xs font-medium tw:min-w-22 tw:shrink-0">
                    {label}
                  </Typography>
                  <Typography className="text-xs tw:min-w-0" color="secondary">
                    {description}
                  </Typography>
                </Box>
              ))}
            </div>
          ) : null}
          {scoreReasons.length > 0 ? (
            <div
              className="ranking-score-explanation tw:flex tw:flex-col tw:gap-1"
              data-testid="ranking-score-explanation">
              <Typography className="text-xs font-medium">
                {t('label.reason')}
              </Typography>
              {scoreReasons.map(({ description, value }) => (
                <Box
                  align="baseline"
                  className="ranking-score-contributor"
                  data-testid="ranking-score-contributor"
                  gap={2}
                  key={`${description}-${value}`}>
                  <Typography className="text-xs font-medium tw:w-14 tw:shrink-0">
                    {formatScoreValue(value)}
                  </Typography>
                  <Typography className="text-xs tw:min-w-0" color="secondary">
                    {description}
                  </Typography>
                </Box>
              ))}
            </div>
          ) : null}
          <SignalBoostsSection signalBoosts={signalBoosts} t={t} />
          <Typography className="text-xs" color="secondary">
            {t('message.search-ranking-signals-explanation')}
          </Typography>
        </Box>
      </Card.Content>
    </Card>
  );
};

const ExploreSearchCard: React.FC<ExploreSearchCardProps> = forwardRef<
  HTMLDivElement,
  ExploreSearchCardProps
>(
  (
    {
      id,
      className,
      source: _source,
      matches,
      showEntityIcon,
      handleSummaryPanelDisplay,
      showTags = true,
      openEntityInNewPage,
      hideBreadcrumbs = false,
      actionPopoverContent,
      showCheckboxes = false,
      checked = false,
      onCheckboxChange,
      score,
      scoreExplanation,
      matchedQueries,
      highlight,
      classNameForBreadcrumb,
      variant,
    },
    ref
  ) => {
    const { t } = useTranslation();
    const { tab } = useRequiredParams<{ tab: string }>();
    const queryClient = useQueryClient();

    const source = useMemo(
      () =>
        highlight
          ? highlightEntityNameAndDescription(_source, highlight, true)
          : {
              ..._source,
              description: stripMarkdown(_source.description ?? ''),
            },
      [_source, highlight]
    );

    const rankingStages = useMemo(() => {
      const stageNames = new Set<string>();
      matchedQueries
        ?.filter((queryName) => queryName.startsWith('ranking:'))
        .forEach((queryName) => {
          const stageName = queryName.split(':')[1];
          if (stageName) {
            stageNames.add(stageName);
          }
        });

      return [...stageNames].map((stageName) => ({
        description: t(
          RANKING_STAGE_DESCRIPTION_KEYS[stageName] ??
            'message.search-ranking-generic-stage-explanation'
        ),
        label: t(RANKING_STAGE_LABEL_KEYS[stageName] ?? stageName),
        name: stageName,
      }));
    }, [matchedQueries, t]);

    const signalBoosts = useMemo(() => {
      const subtree = findSignalSubtree(scoreExplanation);

      if (!subtree) {
        return undefined;
      }

      const { grandParent, node, parent } = subtree;
      const capNode = startsWithDescription(parent, CAPPED_SIGNAL_PREFIX)
        ? parent
        : undefined;
      const maxBoost = capNode?.details?.find(
        (detail) =>
          normalizeDescription(detail.description).toLowerCase() ===
          MAX_BOOST_DESCRIPTION
      )?.value;
      const signalRoot = capNode ?? node;
      const combiner = capNode ? grandParent : parent;

      return {
        contributions: (node.details ?? [])
          .map((detail) => ({
            label: getSignalLabel(detail, t('label.baseline')),
            value: detail.value,
          }))
          .sort((left, right) => right.value - left.value),
        isCapped: maxBoost !== undefined && node.value > maxBoost,
        lexicalScore: startsWithDescription(combiner, SUMMED_SIGNAL_PREFIX)
          ? (combiner?.value ?? 0) - signalRoot.value
          : undefined,
        maxBoost,
        rawTotal: node.value,
        total: signalRoot.value,
      };
    }, [scoreExplanation, t]);

    const scoreReasons = useMemo(() => {
      const reasons: { description: string; value: number }[] = [];
      const visitExplanation = (
        explanation: typeof scoreExplanation,
        depth = 0
      ) => {
        if (!explanation || depth > 8) {
          return;
        }

        const description = getReadableExplanation(explanation.description);

        if (explanation.value > 0 && description) {
          reasons.push({
            description,
            value: explanation.value,
          });
        }

        explanation.details?.forEach((detail) =>
          visitExplanation(detail, depth + 1)
        );
      };

      visitExplanation(scoreExplanation);

      const seenDescriptions = new Set<string>();

      return reasons
        .sort((left, right) => right.value - left.value)
        .filter(({ description }) => {
          if (seenDescriptions.has(description)) {
            return false;
          }
          seenDescriptions.add(description);

          return true;
        })
        .slice(0, MAX_RANKING_REASONS);
    }, [scoreExplanation]);

    // Hover/focus on an entity card warms the React Query cache so the click that follows
    // hits an already-populated slot. Dispatched on entityType because each detail page reads
    // a slot keyed on its own {@code ['<type>', fqn, fields]} convention; entity types that
    // haven't migrated to useQuery yet fall through as no-ops. {@code prefetchQuery} is
    // idempotent within the configured {@code staleTime}, so repeated hovers don't re-fire.
    const handlePrefetch = useCallback(() => {
      const fqn = source.fullyQualifiedName;
      if (!fqn) {
        return;
      }
      switch (source.entityType) {
        case EntityType.TABLE:
          prefetchTable(queryClient, fqn);

          break;
        case EntityType.DASHBOARD:
          prefetchDashboard(queryClient, fqn);

          break;
        case EntityType.PIPELINE:
          prefetchPipeline(queryClient, fqn);

          break;
        case EntityType.TOPIC:
          prefetchTopic(queryClient, fqn);

          break;
        default:
          break;
      }
    }, [queryClient, source.entityType, source.fullyQualifiedName]);

    const otherDetails = useMemo(() => {
      const buildColumnDetails = (): ExtraInfo[] => {
        const columnSource = source as TableColumnSearchSource;
        const columnDetails: ExtraInfo[] = [];

        if (columnSource.table) {
          const tableLink = searchClassBase.getEntityLink({
            ...columnSource.table,
            entityType: EntityType.TABLE,
          } as SourceType);
          columnDetails.push({
            key: t('label.table'),
            value: (
              <CoreButton
                ellipsis
                noTextPadding
                className="tw:max-w-52 tw:align-middle"
                color="link-color"
                href={isString(tableLink) ? tableLink : tableLink.pathname}
                size="xs"
                tooltip={getEntityName(columnSource.table)}>
                {getEntityName(columnSource.table)}
              </CoreButton>
            ),
          });
        }

        columnDetails.push({
          key: 'Owner',
          value: (
            <Owner
              avatarSize={24}
              isCompactView={false}
              owners={(source as TableColumnSearchSource)?.owners ?? []}
              showLabel={false}
            />
          ),
        });

        return columnDetails;
      };

      const buildEntityDetails = (): ExtraInfo[] => {
        const tierValue = isString(source.tier)
          ? source.tier
          : source.tier && (
              <ClassificationTag
                color={source.tier.style?.color}
                href={getTagRedirectLink(source.tier)}
                icon={source.tier.style?.iconURL}
                label={getTagName(source.tier)}
                size="sm"
                tooltip={getTagName(source.tier)}
              />
            );

        const getTierDetails = (): ExtraInfo[] =>
          searchClassBase
            .getListOfEntitiesWithoutTier()
            .includes((source?.entityType ?? '') as EntityType)
            ? []
            : [{ key: 'Tier', value: tierValue }];

        const getUsageDetails = (): ExtraInfo[] =>
          'usageSummary' in source
            ? [
                {
                  value: getUsagePercentile(
                    source.usageSummary?.weeklyStats?.percentileRank ?? 0,
                    true
                  ),
                },
              ]
            : [];

        const shouldShowDomainField = !searchClassBase
          .getListOfEntitiesWithoutDomain()
          .includes(source?.entityType ?? '');

        const emptyDomainInfo: ExtraInfo[] = shouldShowDomainField
          ? [{ key: 'Domain', value: '' }]
          : [];

        const domainInfo: ExtraInfo[] =
          source?.domains && source.domains.length > 0
            ? [
                {
                  key: 'Domains',
                  value: <DomainTags domains={source.domains} maxVisible={1} />,
                },
              ]
            : emptyDomainInfo;

        return [
          ...domainInfo,
          {
            key: 'Owner',
            value: (
              <Owner
                avatarSize={24}
                isCompactView={false}
                owners={(source?.owners as EntityReference[]) ?? []}
                showLabel={false}
              />
            ),
          },
          ...getTierDetails(),
          ...getUsageDetails(),
        ];
      };

      return source?.entityType === EntityType.TABLE_COLUMN
        ? buildColumnDetails()
        : buildEntityDetails();
    }, [source, t]);

    const breadcrumbs = useMemo(
      () =>
        searchClassBase.getEntityBreadcrumbs(
          source,
          source.entityType as EntityType,
          true
        ),
      [source]
    );

    const entityIcon = useMemo(() => {
      if (showEntityIcon) {
        if (source.entityType === EntityType.GLOSSARY_TERM) {
          if (source.style?.iconURL) {
            return (
              <img
                alt={source.entityType}
                className="align-middle tw:mr-1.5 object-contain"
                data-testid="icon"
                height={20}
                src={source.style.iconURL}
                width={20}
              />
            );
          }

          return null;
        }

        return (
          <span className="tw:mr-1.5 d-inline-flex text-xl align-middle">
            {searchClassBase.getEntityIcon(
              source.entityType ?? '',
              'text-link-color tw:w-5 tw:h-5'
            )}
          </span>
        );
      }

      return null;
    }, [source, showEntityIcon]);

    const breadcrumbItems = useMemo(
      () => searchClassBase.getEntityBreadcrumbItems(source),
      [source]
    );

    const entityLink = useMemo(
      () => searchClassBase.getEntityLink(source),
      [source]
    );

    const header = useMemo(() => {
      const hasGlossaryTermStatus =
        source.entityType === EntityType.GLOSSARY_TERM &&
        (source as GlossaryTerm).entityStatus !== EntityStatus.Approved;

      return (
        <div className="tw:-mx-0.5 tw:flex tw:flex-wrap tw:gap-y-2">
          <CheckboxCell
            checked={checked}
            showCheckboxes={Boolean(showCheckboxes)}
            t={t}
            onCheckboxChange={onCheckboxChange}
          />
          <BreadcrumbAndScoreCell
            breadcrumbItems={breadcrumbItems}
            classNameForBreadcrumb={classNameForBreadcrumb}
            hideBreadcrumbs={Boolean(hideBreadcrumbs)}
            score={score}
            t={t}
          />
          <EntityTitleColumn
            breadcrumbs={breadcrumbs}
            entityIcon={entityIcon}
            entityLink={entityLink}
            handlePrefetch={handlePrefetch}
            hasGlossaryTermStatus={hasGlossaryTermStatus}
            openEntityInNewPage={openEntityInNewPage}
            source={source}
          />
        </div>
      );
    }, [
      breadcrumbs,
      breadcrumbItems,
      source,
      hideBreadcrumbs,
      showCheckboxes,
      checked,
      entityLink,
      classNameForBreadcrumb,
      score,
      t,
      onCheckboxChange,
      entityIcon,
      handlePrefetch,
      openEntityInNewPage,
    ]);

    return (
      <Card
        className={classNames('explore-search-card', className)}
        data-testid={'table-data-card_' + (source.fullyQualifiedName ?? '')}
        id={id}
        ref={ref}
        variant={variant}
        onClick={(e) => {
          // Toggling selection must not also open the summary panel.
          if ((e.target as HTMLElement).closest('.assets-checkbox')) {
            return;
          }
          handleSummaryPanelDisplay?.(source, tab);
        }}>
        {header}

        <div className="p-t-sm">
          <TableDataCardBody
            description={source.description ?? ''}
            extraInfo={otherDetails}
            tags={showTags ? source.tags : []}
          />
        </div>
        <MatchesSection matches={matches} t={t} />
        <RankingDetailsSection
          rankingStages={rankingStages}
          score={score}
          scoreReasons={scoreReasons}
          signalBoosts={signalBoosts}
          t={t}
        />
        {actionPopoverContent && (
          <div className="explore-card-actions tw:gap-2">
            {actionPopoverContent}
          </div>
        )}
      </Card>
    );
  }
);

export default ExploreSearchCard;
