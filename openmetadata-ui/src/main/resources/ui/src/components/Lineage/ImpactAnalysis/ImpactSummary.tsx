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
import { Alert, Box, Typography } from '@openmetadata/ui-core-components';
import type { TFunction } from 'i18next';
import { useTranslation } from 'react-i18next';
import type { ImpactResult } from '../../../generated/api/lineage/lineageAnswer';
import { getResultLabels } from './ImpactAnalysis.constants';
import {
  ImpactView,
  type ImpactAnswer,
  type ImpactOptions,
} from './ImpactAnalysis.types';
import { MAX_ASSETS_IN_GRAPH } from './ImpactAnalysis.utils';
import ImpactGroups from './ImpactGroups';

interface ImpactSummaryProps {
  answer: ImpactAnswer;
  options: ImpactOptions;
  onChange: (changes: Partial<ImpactOptions>) => void;
}

/** Whatever the answer leaves out. Nothing may be missing from it unsaid. */
const getNotices = (
  { truncatedBy, hiddenAssets, unmappedEdges, total }: ImpactAnswer,
  view: ImpactView,
  t: TFunction
) => {
  const isCutInGraph = view === ImpactView.Graph && total > MAX_ASSETS_IN_GRAPH;

  return [
    truncatedBy && t('message.impact-cut-short'),
    hiddenAssets && t('message.impact-hidden-assets', { count: hiddenAssets }),
    unmappedEdges &&
      t('message.impact-unmapped-edges', { count: unmappedEdges }),
    isCutInGraph &&
      t('message.impact-graph-limit', { shown: MAX_ASSETS_IN_GRAPH, total }),
  ].filter((notice): notice is string => Boolean(notice));
};

const ImpactSummary = ({ answer, options, onChange }: ImpactSummaryProps) => {
  const { t } = useTranslation();
  const [group] = answer.groups ?? [];
  const notices = getNotices(answer, options.view, t);
  const totals = [
    { key: 'assets', label: t('label.asset-plural'), count: answer.total },
    {
      key: 'columns',
      label: t('label.column-plural'),
      count: answer.totalColumns,
    },
    ...Object.entries(getResultLabels(t)).map(([result, label]) => ({
      key: result,
      label,
      count: answer.results?.[result as ImpactResult],
    })),
  ].filter(({ key, count }) => key === 'assets' || count);

  return (
    <Box data-testid="impact-summary" direction="col" gap={3}>
      <Box direction="row" gap={6} wrap="wrap">
        {totals.map(({ key, label, count }) => (
          <Box align="baseline" direction="row" gap={2} key={key}>
            <Typography className="tw:text-tertiary" size="text-sm">
              {label}
            </Typography>
            <Typography
              data-testid={`impact-total-${key}`}
              size="text-lg"
              weight="semibold">
              {count?.toLocaleString()}
            </Typography>
          </Box>
        ))}
      </Box>
      {notices.length > 0 ? (
        <Alert data-testid="impact-notices" variant="warning">
          {notices.map((notice) => (
            <Typography as="p" key={notice} size="text-sm">
              {notice}
            </Typography>
          ))}
        </Alert>
      ) : null}
      {group ? (
        <ImpactGroups group={group} options={options} onChange={onChange} />
      ) : null}
    </Box>
  );
};

export default ImpactSummary;
