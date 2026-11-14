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
import { useTranslation } from 'react-i18next';
import { BusinessProcessLinkChange } from '../../../../generated/api/data/businessProcessLinkChange';
import { BusinessProcessLinks } from '../../../../generated/api/data/businessProcessLinks';
import { BusinessProcess } from '../../../../generated/entity/data/businessProcess';
import { DerivedPermissionFlags } from '../../../../utils/PermissionDerivation';
import { BpmnModel, EdgeInfo, ShapeInfo } from '../ProcessCanvas/bpmn.types';
import { PropertyChange } from '../ProcessCanvas/bpmnProperties.utils';
import ProcessElementPanel from '../ProcessElementPanel/ProcessElementPanel';
import ProcessXmlPanel, { XmlEdit } from '../ProcessXmlPanel/ProcessXmlPanel';
import ProcessMetaForm from './ProcessMetaForm';
import { MetaUpdate, ProcessCounts } from './ProcessPropertiesPanel.types';

const PROPERTIES_TAB = 'properties';
const XML_TAB = 'xml';

export type PanelTab = typeof PROPERTIES_TAB | typeof XML_TAB;

interface ProcessPropertiesPanelProps {
  businessProcess: BusinessProcess;
  counts: ProcessCounts;
  doc?: XMLDocument;
  flags: Pick<
    DerivedPermissionFlags,
    'canEditAll' | 'canEditDomains' | 'canEditOwners'
  >;
  links?: BusinessProcessLinks;
  model?: BpmnModel;
  /** the selected element or flow; the process itself when absent */
  selected?: ShapeInfo | EdgeInfo;
  xml: string;
  tab: PanelTab;
  onTabChange: (tab: PanelTab) => void;
  /** an edit of the XML tab not applied yet */
  xmlEdit?: XmlEdit;
  onXmlEditChange: (edit?: XmlEdit) => void;
  onApplyXml: () => void;
  onChangeLinks: (change: BusinessProcessLinkChange) => Promise<void>;
  onEdit: (change: PropertyChange) => void;
  onDelete?: (elementId: string) => void;
  onUpdateMeta: (update: MetaUpdate) => Promise<void>;
}

const ProcessPropertiesPanel = ({
  businessProcess,
  counts,
  doc,
  flags,
  links,
  model,
  selected,
  xml,
  tab,
  onTabChange,
  xmlEdit,
  onXmlEditChange,
  onApplyXml,
  onChangeLinks,
  onEdit,
  onDelete,
  onUpdateMeta,
}: ProcessPropertiesPanelProps) => {
  const { t } = useTranslation();

  return (
    <Tabs
      className="tw:flex tw:min-h-0 tw:flex-1 tw:flex-col"
      selectedKey={tab}
      onSelectionChange={(key) => onTabChange(key as PanelTab)}>
      <div className="tw:px-3.5 tw:pt-2.5">
        <TabList size="sm" type="underline">
          <Tab data-testid="process-tab-properties" id={PROPERTIES_TAB}>
            {t('label.properties')}
          </Tab>
          <Tab data-testid="process-tab-xml" id={XML_TAB}>
            {t('label.bpmn-xml')}
          </Tab>
        </TabList>
      </div>
      <TabPanel
        className="tw:min-h-0 tw:flex-1 tw:overflow-y-auto tw:p-4"
        id={PROPERTIES_TAB}>
        {selected && doc && model ? (
          <ProcessElementPanel
            businessProcessFqn={
              businessProcess.fullyQualifiedName ?? businessProcess.name
            }
            canEdit={flags.canEditAll}
            canEditLinks={flags.canEditAll}
            doc={doc}
            element={selected}
            links={links}
            model={model}
            onChangeLinks={onChangeLinks}
            onDelete={onDelete}
            onEdit={onEdit}
          />
        ) : (
          <ProcessMetaForm
            businessProcess={businessProcess}
            counts={counts}
            flags={flags}
            onUpdate={onUpdateMeta}
          />
        )}
      </TabPanel>
      <TabPanel className="tw:min-h-0 tw:flex-1" id={XML_TAB}>
        <ProcessXmlPanel
          canEdit={flags.canEditAll}
          edit={xmlEdit}
          xml={xml}
          onApply={onApplyXml}
          onEditChange={onXmlEditChange}
        />
      </TabPanel>
    </Tabs>
  );
};

export default ProcessPropertiesPanel;
