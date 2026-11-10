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

import { TFunction } from 'i18next';
import { runExport } from '../../../../components/governance/businessProcess/BusinessProcessExchange/bpmnExport.actions';
import { ExportLink } from '../../../../components/governance/businessProcess/BusinessProcessExchange/bpmnExport.utils';
import {
  loadSourceXml,
  newBusinessProcessXml,
} from '../../../../components/governance/businessProcess/BusinessProcessExchange/businessProcessCreate.utils';
import { BusinessProcessSearchSource } from '../../../../interface/search.interface';
import {
  getBusinessProcessByFqn,
  getBusinessProcessLinks,
} from '../../../../rest/businessProcessAPI';

/** Exports a row as .bpmn from its draft when the caller may read it, else from what it published. */
export const exportRowAsBpmn = async (
  row: BusinessProcessSearchSource,
  t: TFunction
) => {
  const [full, { xml, scope }] = await Promise.all([
    getBusinessProcessByFqn(row.fullyQualifiedName ?? row.name, {
      fields: 'domains,owners',
    }),
    loadSourceXml(row.id, newBusinessProcessXml(t('label.start'))),
  ]);
  const { links } = await getBusinessProcessLinks(row.id, scope);
  const visible: ExportLink[] = links
    .filter(({ dangling, deleted }) => !dangling && !deleted)
    .map(({ elementId, entity }) => ({ elementId, entity }));

  return runExport('bpmn', { xml, businessProcess: full, links: visible }, t);
};
