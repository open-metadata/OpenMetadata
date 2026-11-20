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

import { useQueries } from '@tanstack/react-query';
import { useTranslation } from 'react-i18next';
import { getBusinessProcessesLinkedTo } from '../../../../rest/businessProcessAPI';
import { BpmnModel } from '../ProcessCanvas/bpmn.types';
import LinkedAssetCard from './LinkedAssetCard';
import { LinkedAsset } from './linkedAssets.utils';

interface ProcessAssetListProps {
  processId: string;
  model?: BpmnModel;
  assets: readonly LinkedAsset[];
}

/** The catalog assets the process reads or writes, worst health first, each with where else it is used. */
const ProcessAssetList = ({
  processId,
  model,
  assets,
}: ProcessAssetListProps) => {
  const { t } = useTranslation();
  // The same query the asset page's processes widget runs, so opening an asset reuses the answer.
  const usages = useQueries({
    queries: assets.map(({ entity }) => ({
      queryKey: ['businessProcessUsages', entity.type, entity.id],
      queryFn: () => getBusinessProcessesLinkedTo(entity.type, entity.id),
    })),
  });

  const noteOf = (asset: LinkedAsset, i: number) => {
    const steps = asset.elementIds
      .map((id) => model?.shapes.get(id)?.name || id)
      .join(', ');
    const others =
      usages[i].data?.data.filter(
        ({ businessProcess }) => businessProcess.id !== processId
      ).length ?? 0;

    return others > 0
      ? t('message.bpmn-used-by-steps-and-others', { steps, count: others })
      : t('message.bpmn-used-by-steps', { steps });
  };

  return (
    <div
      className="tw:flex tw:flex-col tw:gap-4"
      data-testid="process-asset-list">
      <span className="tw:text-[13px] tw:text-tertiary">
        {assets.length > 0
          ? t('message.bpmn-assets-hint')
          : t('message.bpmn-no-data-assets-yet')}
      </span>
      {assets.map((asset, i) => (
        <LinkedAssetCard
          asset={asset}
          key={asset.entity.id}
          note={noteOf(asset, i)}
        />
      ))}
    </div>
  );
};

export default ProcessAssetList;
