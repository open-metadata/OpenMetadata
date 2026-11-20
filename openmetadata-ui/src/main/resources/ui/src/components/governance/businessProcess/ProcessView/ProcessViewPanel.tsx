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

import { Tab, TabList, TabPanel, Tabs } from '@openmetadata/ui-core-components';
import { useState } from 'react';
import { useTranslation } from 'react-i18next';
import { DraftSummary } from '../../../../generated/api/data/businessProcessDraft';
import { BusinessProcess } from '../../../../generated/entity/data/businessProcess';
import { BpmnModel, ShapeInfo } from '../ProcessCanvas/bpmn.types';
import { ProcessCounts } from '../ProcessPropertiesPanel/ProcessPropertiesPanel.types';
import { LinkedAsset } from './linkedAssets.utils';
import ProcessAssetList from './ProcessAssetList';
import ProcessOverview from './ProcessOverview';
import ProcessVersionList from './ProcessVersionList';
import { ViewTab } from './ProcessView.constants';
import SelectedStep from './SelectedStep';

const PANEL =
  'tw:flex tw:min-h-0 tw:flex-1 tw:flex-col tw:gap-4 tw:overflow-y-auto tw:p-4';

interface ProcessViewPanelProps {
  businessProcess: BusinessProcess;
  counts: ProcessCounts;
  model?: BpmnModel;
  doc?: XMLDocument;
  /** undefined while their health is read */
  assets?: readonly LinkedAsset[];
  /** the step picked on the canvas, shown above every tab */
  step?: ShapeInfo;
  draft?: DraftSummary;
  onSelectStep: (elementId?: string) => void;
}

const ProcessViewPanel = ({
  businessProcess,
  counts,
  model,
  doc,
  assets,
  step,
  draft,
  onSelectStep,
}: ProcessViewPanelProps) => {
  const { t } = useTranslation();
  const [tab, setTab] = useState<ViewTab>('overview');
  const { id, name, fullyQualifiedName = name, document } = businessProcess;
  const hasPublished = Boolean(document?.revision);
  const stepCard = step && model && doc && (
    <SelectedStep
      assets={assets ?? []}
      doc={doc}
      model={model}
      step={step}
      onClose={() => onSelectStep(undefined)}
    />
  );

  return (
    <Tabs
      className="tw:flex tw:min-h-0 tw:flex-1 tw:flex-col"
      selectedKey={tab}
      onSelectionChange={(key) => setTab(key as ViewTab)}>
      <div className="tw:border-b tw:border-secondary tw:px-4 tw:pt-2.5">
        <TabList size="sm" type="underline">
          <Tab data-testid="process-view-tab-overview" id="overview">
            {t('label.overview')}
          </Tab>
          <Tab data-testid="process-view-tab-assets" id="assets">
            {t('label.bpmn-data-assets-count', { total: assets?.length ?? 0 })}
          </Tab>
          <Tab data-testid="process-view-tab-versions" id="versions">
            {t('label.version-plural')}
          </Tab>
        </TabList>
      </div>
      <TabPanel className={PANEL} id="overview">
        {stepCard}
        <ProcessOverview
          assets={assets}
          businessProcess={businessProcess}
          counts={counts}
          model={model}
          onSelectStep={onSelectStep}
        />
      </TabPanel>
      <TabPanel className={PANEL} id="assets">
        {stepCard}
        <ProcessAssetList assets={assets ?? []} model={model} processId={id} />
      </TabPanel>
      <TabPanel className={PANEL} id="versions">
        {stepCard}
        <ProcessVersionList
          draft={
            businessProcess.publicationStatus === 'Published'
              ? undefined
              : draft
          }
          fullyQualifiedName={fullyQualifiedName}
          hasPublished={hasPublished}
          processId={id}
        />
      </TabPanel>
    </Tabs>
  );
};

export default ProcessViewPanel;
