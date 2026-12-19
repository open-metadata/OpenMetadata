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
import { Page } from '@playwright/test';
import { EntityType } from '../../../src/enums/entity.enum';
import { PersonaContextDefinition } from '../../../src/generated/type/personaContextDefinition';
import { expect, test } from '../../support/fixtures/userPages';
import { PersonaClass } from '../../support/persona/PersonaClass';
import { getDefaultAdminAPIContext } from '../../utils/common';
import { openPersonaAIContext } from '../../utils/personaAIContext';

const persona = new PersonaClass();

const openPersonaContext = async (page: Page) => {
  await openPersonaAIContext(page, persona.data.name);
};

test.describe.serial('Persona AI Context', () => {
  test.beforeAll(async ({ browser }) => {
    const { apiContext, afterAction } = await getDefaultAdminAPIContext(
      browser
    );
    await persona.create(apiContext);
    await afterAction();
  });

  test.afterAll(async ({ browser }) => {
    const { apiContext, afterAction } = await getDefaultAdminAPIContext(
      browser
    );
    await persona.delete(apiContext);
    await afterAction();
  });

  test('builds real version history and restores an earlier version', async ({
    browser,
    adminPage,
  }) => {
    const { apiContext, afterAction } = await getDefaultAdminAPIContext(
      browser
    );
    const personaId = persona.responseData.id as string;
    const aiBase = `/api/v1/personas/${personaId}/aiContext`;
    const versionsUrl = `/api/v1/personas/${personaId}/versions`;
    const formatVersion = (version: number) => version.toFixed(1);
    const RULE_NAME = 'Version history probe rule';
    try {
      await apiContext.put(aiBase, {
        data: { cacheTtlMinutes: 30, characterBudget: 120000, enabled: true },
      });
      const ruleResponse = await apiContext.post(`${aiBase}/rules`, {
        data: {
          entityType: EntityType.TABLE,
          maxAssets: 25,
          name: RULE_NAME,
          queryFilter: '',
          sections: [],
        },
      });
      expect(ruleResponse.ok()).toBe(true);
      expect(
        ((await ruleResponse.json()) as PersonaContextDefinition).rules?.some(
          ({ name }) => name === RULE_NAME
        )
      ).toBe(true);

      const historyResponse = await apiContext.get(versionsUrl);
      const history = (await historyResponse.json()) as {
        versions: string[];
      };
      const snapshots = history.versions
        .map(
          (snapshot) =>
            JSON.parse(snapshot) as {
              version: number;
              contextDefinition?: PersonaContextDefinition;
            }
        )
        .sort((a, b) => b.version - a.version);
      const currentVersion = snapshots[0].version;
      const beforeRuleVersion = snapshots.find(
        (snapshot) =>
          !(snapshot.contextDefinition?.rules ?? []).some(
            ({ name }) => name === RULE_NAME
          )
      )?.version;
      expect(beforeRuleVersion).toBeDefined();

      await openPersonaContext(adminPage);
      await expect(adminPage.getByText(RULE_NAME)).toBeVisible();

      await adminPage.getByTestId('persona-context-version').click();
      const drawer = adminPage.getByTestId('persona-context-version-history');
      await expect(drawer).toBeVisible();
      await expect(drawer.getByText('Current')).toBeVisible();
      await expect(
        adminPage.getByTestId(`version-dot-${formatVersion(currentVersion)}`)
      ).toBeVisible();
      await expect(drawer.getByText(`Rule '${RULE_NAME}' added`)).toBeVisible();

      const restoreRequest = adminPage.waitForRequest(
        (request) =>
          request.url().endsWith(`/personas/${personaId}`) &&
          request.method() === 'PATCH'
      );
      await adminPage
        .getByTestId(`restore-version-${formatVersion(beforeRuleVersion!)}`)
        .click();
      await adminPage.getByTestId('confirm-restore-version').click();
      await restoreRequest;

      await expect(
        adminPage.getByTestId('empty-add-context-rule')
      ).toBeVisible();

      const restoredDefinition = (await (
        await apiContext.get(aiBase)
      ).json()) as PersonaContextDefinition;
      expect(restoredDefinition.rules ?? []).toHaveLength(0);
    } finally {
      await afterAction();
    }
  });
});
