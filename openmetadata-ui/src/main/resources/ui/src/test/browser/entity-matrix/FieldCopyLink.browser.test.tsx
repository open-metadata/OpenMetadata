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

/**
 * playwright/e2e/Pages/ExploreTree.spec.ts and Features/Topic.spec.ts, the
 * copy field link tests: a SearchIndex, APIEndpoint or Topic field's (or a
 * nested Topic field's) copy button puts the field's URL
 * (`/<type>/<field FQN>`) on the clipboard; opening that URL shows the field's
 * detail panel, and closing the panel takes the URL back to the entity's.
 *
 * The clipboard is read through a spy on `navigator.clipboard.writeText`, as
 * `entityAdmin.contract.tsx` does: the browser API the app calls, not our
 * component, and independent of the headless browser's clipboard permission
 * and focus state.
 */
import { describe, expect, onTestFinished, test, vi } from 'vitest';
import { page, userEvent } from 'vitest/browser';
import { DataTypeTopic, Topic } from '../../../generated/entity/data/topic';
import {
  makeApiEndpoint,
  makeSearchIndex,
  makeTopic,
} from '../fixtures/dataAssets';
import { ADMIN } from '../fixtures/personas';
import { suiteTimeout } from '../timeouts';
import { closePanel, panel } from './entityColumnPanel.contract';
import {
  childRow,
  EntityConfig,
  entityConfig,
  EntityLabel,
  mountEntityPage,
  openChildrenTab,
} from './entityMatrix';

const TOPIC_FQN = makeTopic().fullyQualifiedName ?? '';
const PARENT_FIELD = `${TOPIC_FQN}.customer`;
const NESTED_FIELD = `${PARENT_FIELD}.age`;

/** A topic whose first field is a record with a nested `age` field. */
const NESTED_TOPIC: Topic = {
  ...makeTopic(),
  messageSchema: {
    schemaFields: [
      {
        name: 'customer',
        dataType: DataTypeTopic.Record,
        fullyQualifiedName: PARENT_FIELD,
        tags: [],
        children: [
          {
            name: 'age',
            dataType: DataTypeTopic.Int,
            fullyQualifiedName: NESTED_FIELD,
            tags: [],
          },
        ],
      },
    ],
  },
};

const CASES: {
  label: EntityLabel;
  route: string;
  fqn: string;
  fieldFqn: string;
  config?: EntityConfig;
}[] = [
  {
    label: 'SearchIndex',
    route: 'searchIndex',
    fqn: makeSearchIndex().fullyQualifiedName ?? '',
    fieldFqn: makeSearchIndex().fields[0].fullyQualifiedName ?? '',
  },
  {
    label: 'ApiEndpoint',
    route: 'apiEndpoint',
    fqn: makeApiEndpoint().fullyQualifiedName ?? '',
    fieldFqn:
      makeApiEndpoint().requestSchema?.schemaFields?.[0].fullyQualifiedName ??
      '',
  },
  {
    label: 'Topic',
    route: 'topic',
    fqn: TOPIC_FQN,
    fieldFqn:
      makeTopic().messageSchema?.schemaFields?.[0].fullyQualifiedName ?? '',
  },
  {
    // Small schemas open every row, so the nested field shows without a click.
    label: 'Topic',
    route: 'topic',
    fqn: TOPIC_FQN,
    fieldFqn: NESTED_FIELD,
    config: {
      ...entityConfig('Topic'),
      make: () => NESTED_TOPIC,
      children: { tabId: 'schema', rowId: NESTED_FIELD },
    },
  },
];

describe.each(CASES)(
  'Copy field link on a $label: $fieldFqn',
  suiteTimeout(90_000),
  ({ label, route, fqn, fieldFqn, config = entityConfig(label) }) => {
    const row = childRow(config);

    /** Clicks the first field's copy button and returns what it copied. */
    const copyFieldLink = async () => {
      const copy = vi
        .spyOn(navigator.clipboard, 'writeText')
        .mockResolvedValue(undefined);
      onTestFinished(() => copy.mockRestore());
      await openChildrenTab(config);
      // The button shows on hovering its row.
      await userEvent.hover(row());
      await userEvent.click(row().getByTestId('copy-field-link-button'));

      await expect.poll(() => copy.mock.calls.length).toBe(1);

      return String(copy.mock.calls[0][0]);
    };

    test(`copies a valid URL to the field: /${route}/ and the field FQN`, async () => {
      await mountEntityPage(config, ADMIN);

      const url = new URL(await copyFieldLink());

      expect(url.protocol).toMatch(/^https?:$/);
      expect(url.host).toBe(location.host);
      expect(url.pathname).toBe(`/${route}/${fieldFqn}`);
    });

    test('opening the copied link shows the field panel; closing it returns the URL to the entity', async () => {
      const target = { ...config };
      const entity = await mountEntityPage(target, ADMIN);
      const copied = new URL(await copyFieldLink());

      // Opened in a fresh page load, as pasting it in the address bar would.
      target.url = copied.pathname;
      await entity.reload();

      await expect
        .element(panel().getByTestId('entity-link'))
        .toHaveTextContent(fieldFqn.split('.').pop() ?? '');

      await closePanel();

      // `.column-detail-panel`, the element Playwright checked was gone.
      await expect.element(panel()).not.toBeInTheDocument();
      await expect.poll(() => location.pathname).toBe(`/${route}/${fqn}`);
      await expect
        .element(page.getByTestId('data-assets-header'))
        .toBeVisible();
    });
  }
);
