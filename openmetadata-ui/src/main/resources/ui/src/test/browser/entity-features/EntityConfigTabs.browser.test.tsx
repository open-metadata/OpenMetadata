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
 * A topic's Config tab and a search index's Search Index Settings tab show the
 * stored JSON formatted, with its line count, or a placeholder when there is
 * none. Ported from playwright/e2e/Features/EntityConfigTabs.spec.ts.
 */
import { describe, expect, test } from 'vitest';
import { page, userEvent } from 'vitest/browser';
import {
  entityConfig,
  EntityLabel,
  mountEntityPage,
} from '../entity-matrix/entityMatrix';
import { ADMIN } from '../fixtures/personas';
import { suiteTimeout } from '../timeouts';

const TOPIC_CONFIG = {
  'cleanup.policy': 'delete',
  'retention.ms': '604800000',
  'min.insync.replicas': '2',
};

const SEARCH_INDEX_SETTINGS = {
  number_of_shards: 1,
  analysis: { analyzer: { om_analyzer: { tokenizer: 'letter' } } },
};

const lineCount = (value: object) =>
  JSON.stringify(value, null, 2).split('\n').length;

const openTab = async (
  label: EntityLabel,
  field: string,
  value: object | undefined,
  tabId: string,
  tabName: string
) => {
  const config = entityConfig(label);
  await mountEntityPage(
    { ...config, make: () => ({ ...config.make(), [field]: value }) },
    ADMIN
  );
  await userEvent.click(page.getByTestId(tabId));

  return page.getByRole('tabpanel', { name: tabName });
};

describe('Entity config tabs', suiteTimeout(120_000), () => {
  test.each([
    [
      'Topic',
      'topicConfig',
      TOPIC_CONFIG,
      'config',
      'Config',
      '"cleanup.policy": "delete"',
    ],
    [
      'SearchIndex',
      'searchIndexSettings',
      SEARCH_INDEX_SETTINGS,
      'search-index-settings',
      'Search Index Settings',
      '"tokenizer": "letter"',
    ],
  ] as const)(
    '%s tab shows the formatted %s with its line count',
    async (label, field, value, tabId, tabName, line) => {
      const panel = await openTab(label, field, value, tabId, tabName);

      await expect
        .element(panel.getByTestId('query-line'))
        .toHaveTextContent(`${lineCount(value)} Lines`);
      await expect
        .element(panel.getByTestId('code-mirror-container'))
        .toHaveTextContent(line);
      expect(panel.getByText(tabName, { exact: true }).elements()).toHaveLength(
        0
      );
    }
  );

  test.each([
    ['Topic', 'topicConfig', {}, 'config', 'Config'],
    [
      'SearchIndex',
      'searchIndexSettings',
      undefined,
      'search-index-settings',
      'Search Index Settings',
    ],
  ] as const)(
    '%s tab shows a placeholder when %s is empty',
    async (label, field, value, tabId, tabName) => {
      const panel = await openTab(label, field, value, tabId, tabName);

      await expect
        .element(panel.getByTestId('no-data-placeholder'))
        .toBeVisible();
      expect(panel.getByTestId('query-line').elements()).toHaveLength(0);
    }
  );
});
