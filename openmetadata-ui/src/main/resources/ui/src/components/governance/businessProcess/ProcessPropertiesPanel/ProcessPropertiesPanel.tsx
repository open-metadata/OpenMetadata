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
import ProcessXmlPanel from '../ProcessXmlPanel/ProcessXmlPanel';
import ProcessMetaForm from './ProcessMetaForm';
import { MetaUpdate, ProcessCounts } from './ProcessPropertiesPanel.types';

const PROPERTIES_TAB = 'properties';
const XML_TAB = 'xml';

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
  onApplyXml: (xml: string) => void;
  onChangeLinks: (change: BusinessProcessLinkChange) => Promise<void>;
  onEdit: (change: PropertyChange) => void;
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
  onApplyXml,
  onChangeLinks,
  onEdit,
  onUpdateMeta,
}: ProcessPropertiesPanelProps) => {
  const { t } = useTranslation();

  return (
    <Tabs defaultSelectedKey={PROPERTIES_TAB}>
      <TabList size="sm" type="underline">
        <Tab data-testid="process-tab-properties" id={PROPERTIES_TAB}>
          {t('label.properties')}
        </Tab>
        <Tab data-testid="process-tab-xml" id={XML_TAB}>
          {t('label.bpmn-xml')}
        </Tab>
      </TabList>
      <TabPanel className="tw:pt-4" id={PROPERTIES_TAB}>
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
      {/* mounted while inactive so an unapplied XML edit survives a tab switch; react-aria only makes it inert */}
      <TabPanel
        shouldForceMount
        className="tw:pt-4 tw:data-[inert]:hidden"
        id={XML_TAB}>
        <ProcessXmlPanel
          canEdit={flags.canEditAll}
          xml={xml}
          onApply={onApplyXml}
        />
      </TabPanel>
    </Tabs>
  );
};

export default ProcessPropertiesPanel;
