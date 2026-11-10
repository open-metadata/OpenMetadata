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

import { OM_NS } from './bpmnEdit.constants';
import { find } from './bpmnEdit.utils';
import { childrenIn, localPart, modelChildren } from './bpmnParse.utils';

export interface ElementDetails {
  /** `om:property` values by name */
  properties: Readonly<Record<string, string>>;
  timerDuration: string;
  script: string;
  scriptFormat: string;
  messageName: string;
  condition: string;
  /** the element's name, or an annotation's text, as stored */
  name: string;
  documentation: string;
}

const textOf = (el: Element | undefined) => el?.textContent ?? '';

/**
 * The editable values the properties panel shows for an element, read from the document. The parsed
 * model trims and cuts text for display, so a field that showed it would drop what the user just typed.
 */
export const readDetails = (doc: Document, id: string): ElementDetails => {
  const el = find(doc, id);
  const extension = el && modelChildren(el, 'extensionElements')[0];
  const properties = Object.fromEntries(
    (extension ? childrenIn(extension, OM_NS, 'property') : []).map((p) => [
      p.getAttribute('name') ?? '',
      p.getAttribute('value') ?? '',
    ])
  );
  const definition = (name: string) => el && modelChildren(el, name)[0];
  const messageRef = localPart(
    definition('messageEventDefinition')?.getAttribute('messageRef')
  );

  return {
    properties,
    timerDuration: textOf(
      definition('timerEventDefinition') &&
        modelChildren(
          definition('timerEventDefinition') as Element,
          'timeDuration'
        )[0]
    ),
    script: textOf(definition('script')),
    scriptFormat: el?.getAttribute('scriptFormat') ?? '',
    messageName:
      (messageRef && find(doc, messageRef)?.getAttribute('name')) || '',
    condition: textOf(definition('conditionExpression')),
    name:
      el?.localName === 'textAnnotation'
        ? textOf(definition('text'))
        : el?.getAttribute('name') ?? '',
    documentation: textOf(definition('documentation')),
  };
};
