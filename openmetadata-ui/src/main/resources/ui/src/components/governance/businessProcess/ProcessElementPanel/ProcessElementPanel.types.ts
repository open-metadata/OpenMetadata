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
import { SearchIndex } from '../../../../enums/search.enum';
import { BusinessProcessLinkChange } from '../../../../generated/api/data/businessProcessLinkChange';
import {
  BusinessProcessLinks,
  ElementLink,
} from '../../../../generated/api/data/businessProcessLinks';
import { BpmnModel, EdgeInfo, ShapeInfo } from '../ProcessCanvas/bpmn.types';
import { PropertyChange } from '../ProcessCanvas/bpmnProperties.utils';

type ChangeLinks = (change: BusinessProcessLinkChange) => Promise<void>;

export interface LinkPickerGroups {
  assetIndexes: SearchIndex[];
  canLinkProcesses: boolean;
  canLinkUsers: boolean;
  canLinkTeams: boolean;
}

export interface ProcessElementPanelProps {
  /** the diagram's properties can be edited */
  canEdit: boolean;
  /** the element's links can be edited */
  canEditLinks: boolean;
  doc: XMLDocument;
  element: ShapeInfo | EdgeInfo;
  links?: BusinessProcessLinks;
  model: BpmnModel;
  businessProcessFqn: string;
  onChangeLinks: ChangeLinks;
  onEdit: (change: PropertyChange) => void;
  /** deletes the selected element or flow */
  onDelete?: (elementId: string) => void;
}

export interface LinkRowProps {
  canEdit: boolean;
  link: ElementLink;
  showElement?: boolean;
  onChangeLinks: ChangeLinks;
}

export interface ElementLinksProps {
  canEdit: boolean;
  elementId: string;
  groups: LinkPickerGroups;
  /** the BPMN kind of the element, which picks the help line */
  kind: string;
  links: ElementLink[];
  /** links on this element that the caller may not view, shown as "Restricted asset" */
  restrictedCount: number;
  businessProcessFqn: string;
  onChangeLinks: ChangeLinks;
}
