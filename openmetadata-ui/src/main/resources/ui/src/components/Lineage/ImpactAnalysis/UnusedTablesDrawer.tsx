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
  Button,
  ButtonGroup,
  ButtonGroupItem,
  SlideoutMenu,
  Typography,
} from '@openmetadata/ui-core-components';
import { keepPreviousData, useQuery } from '@tanstack/react-query';
import { useState } from 'react';
import { useTranslation } from 'react-i18next';
import { Link } from 'react-router-dom';
import { EntityType, FqnPart } from '../../../enums/entity.enum';
import type { UnusedAssets } from '../../../generated/api/lineage/unusedAssets';
import type { EntityReference } from '../../../generated/type/entityReference';
import { unusedAssetsQuery } from '../../../rest/queries/lineageQuery';
import { getEntityLinkFromType } from '../../../utils/EntityLinkUtils';
import { getEntityName } from '../../../utils/EntityNameUtils';
import { getPartialNameFromTableFQN } from '../../../utils/FqnUtils';
import Loader from '../../common/Loader/Loader';

const TABLES_PER_STEP = 50;
/** The server answers with no more than this at once. */
const MOST_TABLES = 1000;

const CONTAINER_PARTS = {
  [EntityType.DATABASE_SCHEMA]: [
    FqnPart.Service,
    FqnPart.Database,
    FqnPart.Schema,
  ],
  [EntityType.DATABASE]: [FqnPart.Service, FqnPart.Database],
  [EntityType.DATABASE_SERVICE]: [FqnPart.Service],
};

type Container = keyof typeof CONTAINER_PARTS;

const UnusedTables = ({ found }: { found: UnusedAssets }) => {
  const { t } = useTranslation();

  return (
    <>
      {found.usageKnown ? null : (
        <Alert data-testid="unused-usage-unknown" variant="warning">
          {t('message.impact-unused-usage-unknown')}
        </Alert>
      )}
      {found.complete ? null : (
        <Alert data-testid="unused-incomplete" variant="warning">
          {t('message.impact-unused-incomplete')}
        </Alert>
      )}
      <Typography data-testid="unused-total" size="text-sm" weight="medium">
        {`${t('label.total')}: ${found.total.toLocaleString()}`}
      </Typography>
      <ul className="tw:flex tw:flex-col tw:gap-2">
        {found.data.map((table) => (
          <li key={table.id}>
            <Link
              to={getEntityLinkFromType(
                table.fullyQualifiedName,
                EntityType.TABLE
              )}>
              {getEntityName(table)}
            </Link>
          </li>
        ))}
      </ul>
    </>
  );
};

interface UnusedTablesDrawerProps {
  table: EntityReference;
  isOpen: boolean;
  onClose: () => void;
}

/** The tables around this one that nothing seems to need, which can probably be removed. */
const UnusedTablesDrawer = ({
  table,
  isOpen,
  onClose,
}: UnusedTablesDrawerProps) => {
  const { t } = useTranslation();
  const [container, setContainer] = useState<Container>(
    EntityType.DATABASE_SCHEMA
  );
  const [limit, setLimit] = useState(TABLES_PER_STEP);
  const { data, isLoading, isFetching, isError } = useQuery({
    ...unusedAssetsQuery({
      within: {
        type: container,
        fullyQualifiedName: getPartialNameFromTableFQN(
          table.fullyQualifiedName ?? '',
          CONTAINER_PARTS[container],
          '.'
        ),
      },
      entityType: EntityType.TABLE,
      limit,
    }),
    enabled: isOpen && Boolean(table.fullyQualifiedName),
    placeholderData: keepPreviousData,
  });

  return (
    <SlideoutMenu
      aria-label={t('label.impact-unused-tables')}
      data-testid="impact-unused-tables"
      isOpen={isOpen}
      width={560}
      onOpenChange={(open) => !open && onClose()}>
      <SlideoutMenu.Header
        title={t('label.impact-unused-tables')}
        onClose={onClose}
      />
      <SlideoutMenu.Content>
        <Typography className="tw:text-tertiary" size="text-sm">
          {t('message.impact-unused-description')}
        </Typography>
        <ButtonGroup
          disallowEmptySelection
          aria-label={t('label.scope')}
          selectedKeys={new Set([container])}
          selectionMode="single"
          size="sm"
          onSelectionChange={([chosen]) => {
            if (chosen) {
              setLimit(TABLES_PER_STEP);
              setContainer(chosen as Container);
            }
          }}>
          <ButtonGroupItem id={EntityType.DATABASE_SCHEMA}>
            {t('label.schema')}
          </ButtonGroupItem>
          <ButtonGroupItem id={EntityType.DATABASE}>
            {t('label.database')}
          </ButtonGroupItem>
          <ButtonGroupItem id={EntityType.DATABASE_SERVICE}>
            {t('label.service')}
          </ButtonGroupItem>
        </ButtonGroup>
        {isLoading ? <Loader /> : null}
        {isError ? (
          <Alert variant="error">{t('server.unexpected-error')}</Alert>
        ) : null}
        {data ? <UnusedTables found={data} /> : null}
        {data && data.data.length < Math.min(data.total, MOST_TABLES) ? (
          <Button
            color="secondary"
            data-testid="unused-show-more"
            isLoading={isFetching}
            size="sm"
            onClick={() => setLimit(limit + TABLES_PER_STEP)}>
            {t('label.show-more')}
          </Button>
        ) : null}
      </SlideoutMenu.Content>
    </SlideoutMenu>
  );
};

export default UnusedTablesDrawer;
