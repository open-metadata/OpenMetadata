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
import { Box, Button } from '@openmetadata/ui-core-components';
import type { AxiosError } from 'axios';
import { useMemo, useState } from 'react';
import { useTranslation } from 'react-i18next';
import { useNavigate } from 'react-router-dom';
import { EntityTabs, EntityType } from '../../../enums/entity.enum';
import {
  LineageDirection,
  type LineageQuery,
} from '../../../generated/api/lineage/lineageQuery';
import type { SavedLineageAnalysis } from '../../../generated/api/lineage/savedLineageAnalysis';
import type { EntityReference } from '../../../generated/type/entityReference';
import useCustomLocation from '../../../hooks/useCustomLocation/useCustomLocation';
import {
  getLineageImpact,
  markLineageAnalysisSeen,
} from '../../../rest/lineageAPI';
import { getEntityName } from '../../../utils/EntityNameUtils';
import { getEntityDetailsPath } from '../../../utils/RouterUtils';
import { showErrorToast } from '../../../utils/ToastUtils';
import FirstBrokenAssetDrawer from './FirstBrokenAssetDrawer';
import {
  getImpactOptions,
  IMPACT_SINCE_PARAM,
  writeImpactOptions,
} from './ImpactAnalysis.utils';
import ImpactCompareDrawer from './ImpactCompareDrawer';
import SavedAnalyses from './SavedAnalyses';
import TellOwnersModal, { type TellOwnersBy } from './TellOwnersModal';
import UnusedTablesDrawer from './UnusedTablesDrawer';

type OpenDrawer = 'compare' | 'firstBroken' | 'unusedTables';

interface ImpactToolsProps {
  root: EntityReference;
  query: LineageQuery;
}

/** What can be done with the answer as a whole. Each tool sends the question on screen. */
const ImpactTools = ({ root, query }: ImpactToolsProps) => {
  const { t } = useTranslation();
  const navigate = useNavigate();
  const { search } = useCustomLocation();
  const [openDrawer, setOpenDrawer] = useState<OpenDrawer>();
  const [tellOwnersBy, setTellOwnersBy] = useState<TellOwnersBy>();
  const comparedSince = useMemo(
    () =>
      Number(new URLSearchParams(search).get(IMPACT_SINCE_PARAM)) || undefined,
    [search]
  );

  /** The asset may have another name by now, so its page is found by the answer. */
  const openSaved = async ({
    id,
    query: saved,
    seenAt,
  }: SavedLineageAnalysis) => {
    try {
      const { roots } = await getLineageImpact({ ...saved, limit: 0 });
      const [start] = roots ?? [];
      const params = new URLSearchParams({
        mode: 'impact_analysis',
        [IMPACT_SINCE_PARAM]: String(seenAt),
      });
      void navigate({
        pathname: getEntityDetailsPath(
          start.type as EntityType,
          start.fullyQualifiedName ?? '',
          EntityTabs.LINEAGE
        ),
        search: writeImpactOptions(params.toString(), getImpactOptions(saved)),
      });
      await markLineageAnalysisSeen(id);
    } catch (error) {
      showErrorToast(error as AxiosError);
    }
  };
  const closeComparison = () => {
    setOpenDrawer(undefined);
    if (comparedSince) {
      const params = new URLSearchParams(search);
      params.delete(IMPACT_SINCE_PARAM);
      void navigate({ search: params.toString() }, { replace: true });
    }
  };

  return (
    <Box direction="row" gap={3} wrap="wrap">
      {query.direction === LineageDirection.Upstream ? (
        <Button
          color="secondary"
          data-testid="impact-first-broken"
          size="sm"
          onClick={() => setOpenDrawer('firstBroken')}>
          {t('label.impact-first-broken')}
        </Button>
      ) : null}
      <Button
        color="secondary"
        data-testid="impact-compare-button"
        size="sm"
        onClick={() => setOpenDrawer('compare')}>
        {t('label.impact-compare')}
      </Button>
      <Button
        color="secondary"
        data-testid="impact-notify-owners"
        size="sm"
        onClick={() => setTellOwnersBy('message')}>
        {t('label.impact-notify-owners')}
      </Button>
      <Button
        color="secondary"
        data-testid="impact-open-tasks"
        size="sm"
        onClick={() => setTellOwnersBy('task')}>
        {t('label.open-task-plural')}
      </Button>
      {root.type === EntityType.TABLE ? (
        <Button
          color="secondary"
          data-testid="impact-unused-tables-button"
          size="sm"
          onClick={() => setOpenDrawer('unusedTables')}>
          {t('label.impact-unused-tables')}
        </Button>
      ) : null}
      <SavedAnalyses
        query={query}
        onOpen={(analysis) => void openSaved(analysis)}
      />
      <ImpactCompareDrawer
        isOpen={openDrawer === 'compare' || comparedSince !== undefined}
        query={query}
        since={comparedSince}
        onClose={closeComparison}
      />
      <FirstBrokenAssetDrawer
        broken={query.roots[0]}
        isOpen={openDrawer === 'firstBroken'}
        name={getEntityName(root)}
        onClose={() => setOpenDrawer(undefined)}
      />
      <UnusedTablesDrawer
        isOpen={openDrawer === 'unusedTables'}
        table={root}
        onClose={() => setOpenDrawer(undefined)}
      />
      <TellOwnersModal
        asset={root}
        by={tellOwnersBy}
        link={globalThis.location.href}
        query={query}
        onClose={() => setTellOwnersBy(undefined)}
      />
    </Box>
  );
};

export default ImpactTools;
