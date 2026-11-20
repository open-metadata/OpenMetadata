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
import { Edit01 } from '@openmetadata/ui-core-components/icons';
import { useMemo, useState } from 'react';
import { useTranslation } from 'react-i18next';
import { Navigate, useNavigate, useSearchParams } from 'react-router-dom';
import { EntityType } from '../../../../enums/entity.enum';
import { BusinessProcess } from '../../../../generated/entity/data/businessProcess';
import { getEntityName } from '../../../../utils/EntityNameUtils';
import { getEntityDetailsPath } from '../../../../utils/RouterUtils';
import Loader from '../../../common/Loader/Loader';
import { useBusinessProcessSource } from '../BusinessProcessDiagram/useBusinessProcessSource';
import { runExport } from '../BusinessProcessExchange/bpmnExport.actions';
import { exportSourceOf } from '../BusinessProcessExchange/bpmnExport.utils';
import { parseBpmnXml } from '../ProcessCanvas/bpmnParse.utils';
import { processCounts } from '../ProcessDesigner/ProcessDesigner.utils';
import ProcessDesignerHeader from '../ProcessDesigner/ProcessDesignerHeader';
import { DESIGNER_TAB, STEP_PARAM } from './ProcessView.constants';
import { processSubtitle, stepOf } from './ProcessView.utils';
import ProcessViewCanvas from './ProcessViewCanvas';
import ProcessViewPanel from './ProcessViewPanel';
import { useLinkedAssets } from './useLinkedAssets';

interface ProcessViewProps {
  businessProcess: BusinessProcess;
  canEdit: boolean;
}

/**
 * The process page: the diagram read-only with the health of the data each step links, and the
 * process's overview, assets and versions beside it. Edit opens the designer.
 */
const ProcessView = ({ businessProcess, canEdit }: ProcessViewProps) => {
  const { t } = useTranslation();
  const navigate = useNavigate();
  const [searchParams] = useSearchParams();
  const [selectedId, setSelectedId] = useState(
    searchParams.get(STEP_PARAM) ?? undefined
  );
  const { name, fullyQualifiedName = name } = businessProcess;
  const { draft, hasContent, isLoading, links, xml } = useBusinessProcessSource(
    businessProcess,
    canEdit,
    0
  );
  const parsed = useMemo(() => (xml ? parseBpmnXml(xml) : undefined), [xml]);
  const model = parsed?.ok ? parsed.model : undefined;
  const assets = useLinkedAssets(links);
  const counts = useMemo(() => processCounts(model, links), [model, links]);
  const designerPath = getEntityDetailsPath(
    EntityType.BUSINESS_PROCESS,
    fullyQualifiedName,
    DESIGNER_TAB
  );

  if (isLoading) {
    return <Loader />;
  }

  // An editor has nothing to look at yet, so the designer's draw-or-import start is the page.
  if (canEdit && !hasContent) {
    return <Navigate replace to={designerPath} />;
  }

  return (
    <Box
      className="tw:h-[calc(100vh-var(--navbar-height))] tw:min-h-96 tw:bg-primary"
      data-testid="process-view"
      direction="col">
      <ProcessDesignerHeader
        actions={
          <>
            <Button
              color="secondary"
              data-testid="process-view-export"
              isDisabled={!xml}
              size="md"
              onPress={() =>
                xml &&
                void runExport(
                  'bpmn',
                  exportSourceOf(xml, businessProcess, links),
                  t
                )
              }>
              {t('label.export-bpmn')}
            </Button>
            {canEdit && (
              <Button
                color="primary"
                data-testid="process-view-edit"
                iconLeading={Edit01}
                size="md"
                onPress={() => navigate(designerPath)}>
                {t('label.edit')}
              </Button>
            )}
          </>
        }
        canEdit={false}
        fullyQualifiedName={fullyQualifiedName}
        publicationStatus={
          draft?.publicationStatus ?? businessProcess.publicationStatus
        }
        revision={businessProcess.document?.revision}
        subtitle={processSubtitle(businessProcess, t)}
        title={getEntityName(businessProcess)}
        version={String(businessProcess.version)}
      />
      <div className="tw:grid tw:min-h-0 tw:flex-1 tw:grid-cols-[minmax(0,1fr)_clamp(300px,30vw,400px)]">
        <ProcessViewCanvas
          assets={assets}
          links={links}
          selectedId={selectedId}
          xml={xml}
          onSelect={setSelectedId}
        />
        <aside
          className="tw:flex tw:min-h-0 tw:flex-col tw:border-l tw:border-secondary tw:bg-primary"
          data-testid="process-view-panel">
          <ProcessViewPanel
            assets={assets}
            businessProcess={businessProcess}
            counts={counts}
            doc={parsed?.ok ? parsed.doc : undefined}
            draft={draft?.draft}
            model={model}
            step={stepOf(model, selectedId)}
            onSelectStep={setSelectedId}
          />
        </aside>
      </div>
    </Box>
  );
};

export default ProcessView;
