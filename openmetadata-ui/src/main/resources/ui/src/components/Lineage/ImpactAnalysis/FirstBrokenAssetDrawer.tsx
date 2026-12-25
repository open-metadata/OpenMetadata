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
  Box,
  Button,
  Card,
  SlideoutMenu,
  Toggle,
  Typography,
} from '@openmetadata/ui-core-components';
import { keepPreviousData, useQuery } from '@tanstack/react-query';
import { useState } from 'react';
import { useTranslation } from 'react-i18next';
import { Link } from 'react-router-dom';
import type { EntityType } from '../../../enums/entity.enum';
import type { LineageRoot } from '../../../generated/api/lineage/lineageQuery';
import type { EntityReference } from '../../../generated/type/entityReference';
import { bisectLineage } from '../../../rest/lineageAPI';
import { LINEAGE_QUERY_KEY } from '../../../rest/queries/lineageQuery';
import { getEntityLinkFromType } from '../../../utils/EntityLinkUtils';
import { getEntityName } from '../../../utils/EntityNameUtils';

interface FirstBrokenAssetDrawerProps {
  isOpen: boolean;
  broken: LineageRoot;
  name: string;
  onClose: () => void;
}

const AssetLink = ({ asset }: { asset: EntityReference }) => (
  <Link
    rel="noreferrer"
    target="_blank"
    to={getEntityLinkFromType(
      asset.fullyQualifiedName ?? '',
      asset.type as EntityType
    )}>
    {getEntityName(asset)}
  </Link>
);

const toRoot = ({ id, type }: EntityReference): LineageRoot => ({ id, type });

/**
 * Finds where a wrong value comes from. Each answer about one asset rules out
 * about half of what is upstream, until one asset is left.
 */
const FirstBrokenAssetDrawer = ({
  isOpen,
  broken,
  name,
  onClose,
}: FirstBrokenAssetDrawerProps) => {
  const { t } = useTranslation();
  const [good, setGood] = useState<EntityReference[]>([]);
  const [bad, setBad] = useState<EntityReference[]>([]);
  const [useTests, setUseTests] = useState(true);
  const request = {
    broken,
    good: good.map(toRoot),
    bad: bad.map(toRoot),
    useTests,
  };
  const { data, isError, isFetching } = useQuery({
    queryKey: [...LINEAGE_QUERY_KEY, 'bisection', request],
    queryFn: () => bisectLineage(request),
    enabled: isOpen,
    retry: false,
    placeholderData: keepPreviousData,
  });
  const checked = [
    ...good.map((asset) => ({ asset, isGood: true })),
    ...bad.map((asset) => ({ asset, isGood: false })),
  ];
  const next = data?.found ? undefined : data?.next;
  // While the next answer is on its way, the asset on screen was judged already.
  const judge = (asset: EntityReference, isGood: boolean) => {
    if (isFetching) {
      return;
    }
    if (isGood) {
      setGood([...good, asset]);
    } else {
      setBad([...bad, asset]);
    }
  };

  return (
    <SlideoutMenu
      aria-label={t('label.impact-first-broken')}
      data-testid="first-broken-asset"
      isOpen={isOpen}
      width={480}
      onOpenChange={(open) => !open && onClose()}>
      <SlideoutMenu.Header
        subtitle={name}
        title={t('label.impact-first-broken')}
        onClose={onClose}
      />
      <SlideoutMenu.Content>
        <Toggle
          isSelected={useTests}
          label={t('label.impact-use-tests')}
          size="sm"
          onChange={setUseTests}
        />
        {isError ? (
          <Alert variant="error">{t('server.unexpected-error')}</Alert>
        ) : null}
        {data?.found ? (
          <Alert
            data-testid="first-broken-found"
            title={t('label.impact-first-broken-found')}
            variant="success">
            <AssetLink asset={data.found} />
          </Alert>
        ) : null}
        {next ? (
          <Card variant="muted">
            <Card.Content>
              <Box direction="col" gap={3}>
                <Typography size="text-sm">
                  {t('message.impact-check-next', {
                    suspects: data?.suspects,
                    checks: data?.checksLeft ?? 0,
                  })}
                </Typography>
                <AssetLink asset={next} />
                <Box direction="row" gap={2}>
                  <Button
                    color="secondary"
                    data-testid="first-broken-good"
                    size="sm"
                    onClick={() => judge(next, true)}>
                    {t('label.impact-looks-right')}
                  </Button>
                  <Button
                    color="secondary"
                    data-testid="first-broken-bad"
                    size="sm"
                    onClick={() => judge(next, false)}>
                    {t('label.impact-looks-wrong')}
                  </Button>
                </Box>
              </Box>
            </Card.Content>
          </Card>
        ) : null}
        {data?.hiddenAssets ? (
          <Typography className="tw:text-tertiary" size="text-sm">
            {t('message.impact-hidden-assets', { count: data.hiddenAssets })}
          </Typography>
        ) : null}
        <ul className="tw:flex tw:flex-col tw:gap-2">
          {checked.map(({ asset, isGood }) => (
            <li className="tw:flex tw:items-center tw:gap-2" key={asset.id}>
              <Badge color={isGood ? 'success' : 'error'} size="sm">
                {isGood
                  ? t('label.impact-looks-right')
                  : t('label.impact-looks-wrong')}
              </Badge>
              <AssetLink asset={asset} />
            </li>
          ))}
        </ul>
      </SlideoutMenu.Content>
      <SlideoutMenu.Footer>
        <Box direction="row" justify="end">
          <Button
            color="secondary"
            data-testid="first-broken-restart"
            isDisabled={checked.length === 0}
            size="sm"
            onClick={() => {
              setGood([]);
              setBad([]);
            }}>
            {t('label.reset')}
          </Button>
        </Box>
      </SlideoutMenu.Footer>
    </SlideoutMenu>
  );
};

export default FirstBrokenAssetDrawer;
