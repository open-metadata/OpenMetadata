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
  Box,
  Card,
  SlideoutMenu,
  Typography,
} from '@openmetadata/ui-core-components';
import { useQuery } from '@tanstack/react-query';
import { useTranslation } from 'react-i18next';
import { Link } from 'react-router-dom';
import type { EntityType } from '../../../enums/entity.enum';
import type { EsLineageData } from '../../../generated/api/lineage/lineagePaths';
import type {
  LineageQuery,
  LineageRoot,
} from '../../../generated/api/lineage/lineageQuery';
import type { EntityReference } from '../../../generated/type/entityReference';
import { lineagePathsQuery } from '../../../rest/queries/lineageQuery';
import { getEntityLinkFromType } from '../../../utils/EntityLinkUtils';
import { getEntityName } from '../../../utils/EntityNameUtils';
import Loader from '../../common/Loader/Loader';

/** Enough to see how the asset is reached. The answer says when there are more. */
const PATHS_SHOWN = 5;

const AssetLink = ({ asset }: { asset: EsLineageData['toEntity'] }) => (
  <Link
    className="tw:break-all"
    to={getEntityLinkFromType(
      asset?.fullyQualifiedName ?? '',
      asset?.type as EntityType
    )}>
    {asset?.fullyQualifiedName}
  </Link>
);

const PathStep = ({ edge }: { edge: EsLineageData }) => {
  const { t } = useTranslation();
  const pipeline = edge.pipeline as EntityReference | undefined;
  const facts = [
    edge.source ? `${t('label.source')}: ${edge.source}` : undefined,
    pipeline ? `${t('label.pipeline')}: ${getEntityName(pipeline)}` : undefined,
  ].filter(Boolean);

  return (
    <li>
      <AssetLink asset={edge.fromEntity} />
      <Typography as="p" className="tw:text-tertiary" size="text-xs">
        {facts.join(' · ')}
      </Typography>
      {(edge.columns ?? []).length === 0 ? (
        <Typography as="p" className="tw:text-tertiary" size="text-xs">
          {t('message.impact-step-without-columns')}
        </Typography>
      ) : null}
      {edge.sqlQuery ? (
        <details>
          <summary className="tw:cursor-pointer tw:text-xs">
            {t('label.sql-uppercase')}
          </summary>
          <pre className="tw:max-h-60 tw:overflow-auto tw:rounded-md tw:bg-secondary tw:p-2 tw:text-xs">
            {edge.sqlQuery}
          </pre>
        </details>
      ) : null}
    </li>
  );
};

interface ImpactPathsDrawerProps {
  query: LineageQuery;
  to?: LineageRoot;
  name: string;
  onClose: () => void;
}

/** Answers "why is this here?" with each way from the start of the analysis to one asset. */
const ImpactPathsDrawer = ({
  query,
  to,
  name,
  onClose,
}: ImpactPathsDrawerProps) => {
  const { t } = useTranslation();
  const { data, isLoading, isError } = useQuery({
    ...lineagePathsQuery({
      query,
      to: to ?? { type: '' },
      limit: PATHS_SHOWN,
    }),
    enabled: Boolean(to),
  });

  return (
    <SlideoutMenu
      aria-label={t('label.impact-why')}
      data-testid="impact-paths"
      isOpen={Boolean(to)}
      width={560}
      onOpenChange={(open) => !open && onClose()}>
      <SlideoutMenu.Header
        subtitle={name}
        title={t('label.impact-why')}
        onClose={onClose}
      />
      <SlideoutMenu.Content>
        {isLoading ? <Loader /> : null}
        {isError ? (
          <Alert variant="error">{t('server.unexpected-error')}</Alert>
        ) : null}
        <Box direction="col" gap={4}>
          {(data?.paths ?? []).map(({ edges }, index) => (
            <Card
              data-testid={`impact-path-${index}`}
              key={edges?.map(({ docId }) => docId).join()}
              variant="muted">
              <Card.Content>
                <ol className="tw:flex tw:list-none tw:flex-col tw:gap-3">
                  {(edges ?? []).map((edge) => (
                    <PathStep
                      edge={edge}
                      key={`${edge.fromEntity?.id}-${edge.toEntity?.id}`}
                    />
                  ))}
                  <li>
                    <AssetLink asset={edges?.[edges.length - 1]?.toEntity} />
                  </li>
                </ol>
              </Card.Content>
            </Card>
          ))}
        </Box>
        {data?.more ? (
          <Typography className="tw:text-tertiary" size="text-sm">
            {t('message.impact-more-paths')}
          </Typography>
        ) : null}
      </SlideoutMenu.Content>
    </SlideoutMenu>
  );
};

export default ImpactPathsDrawer;
