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
import { expect } from 'vitest';
import { page, userEvent } from 'vitest/browser';
import {
  Effect,
  Operation,
  Policy,
} from '../../../generated/entity/policies/policy';

const impersonationModes: Record<string, string> = {
  ApplicationBotImpersonationPolicy: 'custom',
  BotImpersonationPolicy: 'allow',
  BotNonAdminImpersonationPolicy: 'safe',
};

export async function checkSavedPolicy({ name, rules }: Policy) {
  const panel = page.getByTestId('policy-rules');
  await expect.element(panel).toBeVisible();
  const special = rules.filter((rule) =>
    rule.operations.includes(Operation.Impersonate)
  );
  const mode = impersonationModes[name];
  if (special.length) {
    const control = panel.getByRole('combobox', {
      name: /Allow Impersonation/i,
    });
    await expect.element(control).toBeVisible();
    await expect.element(control).toHaveValue(mode);
  }

  // Querying the graph is implicit. Standard impersonation rules share one selector.
  const visible = rules.filter(
    (rule) =>
      !special.includes(rule) &&
      !(
        rule.operations.length === 1 &&
        rule.operations[0] === Operation.ExecuteSparqlQuery &&
        rule.effect === Effect.Allow
      )
  );
  const editable = visible.length;
  if (mode === 'custom') {
    visible.push(...special);
  }
  for (const effect of [Effect.Allow, Effect.Deny]) {
    const badge = effect === Effect.Allow ? 'Can' : 'Can’t';
    const sentences = panel.getByText(badge, { exact: true });
    expect(sentences.all()).toHaveLength(
      visible.filter((rule) => rule.effect === effect).length
    );
  }
  for (const rule of visible) {
    if (rule.description) {
      await expect
        .element(panel.getByText(rule.description, { exact: true }).first())
        .toBeVisible();
    }
  }
  const edits = panel.getByRole('button', { name: 'Edit', exact: true });
  // Edit buttons appear once the policy's edit permission resolves, after the
  // rules have rendered.
  if (editable) {
    await expect.element(edits.first()).toBeVisible();
  }
  const count = edits.all().length;
  for (let index = 0; index < count; index++) {
    await userEvent.click(edits.nth(index));
    const field = panel.getByTestId('rule-name').getByRole('textbox');
    await expect.element(field).toBeVisible();
    const original = (field.element() as HTMLInputElement).value;
    expect(visible.map((rule) => rule.name)).toContain(original);
    const save = panel.getByTestId('save-rule');
    await expect.element(save).not.toBeInTheDocument();
    await userEvent.fill(field, original + '-changed');
    await expect.element(save).toBeVisible();
    await userEvent.fill(field, original);
    await expect.element(save).not.toBeInTheDocument();
    await userEvent.click(
      panel.getByRole('button', { name: 'Done', exact: true })
    );
    await expect
      .element(panel.getByTestId('rule-form'))
      .not.toBeInTheDocument();
  }
}
