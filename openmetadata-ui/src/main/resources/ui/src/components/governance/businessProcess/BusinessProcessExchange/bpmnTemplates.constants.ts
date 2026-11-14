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

import { templateSources } from './bpmnTemplates.assets';

export interface BpmnTemplate {
  key: 'orderToCash' | 'procureToPay' | 'employeeOnboarding' | 'blank';
  labelKey: string;
  hintKey: string;
  load: () => Promise<string>;
}

const loader = (file: string) => () => templateSources[`./templates/${file}`]();

export const BPMN_TEMPLATES: readonly BpmnTemplate[] = [
  {
    key: 'orderToCash',
    labelKey: 'label.template-order-to-cash',
    hintKey: 'message.template-order-to-cash-tagline',
    load: loader('order-to-cash.bpmn'),
  },
  {
    key: 'procureToPay',
    labelKey: 'label.template-procure-to-pay',
    hintKey: 'message.template-procure-to-pay-tagline',
    load: loader('procure-to-pay.bpmn'),
  },
  {
    key: 'employeeOnboarding',
    labelKey: 'label.template-employee-onboarding',
    hintKey: 'message.template-employee-onboarding-tagline',
    load: loader('employee-onboarding.bpmn'),
  },
  {
    key: 'blank',
    labelKey: 'label.template-blank',
    hintKey: 'message.template-blank-tagline',
    load: loader('blank.bpmn'),
  },
];
