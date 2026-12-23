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
import { applyPatch, deepClone, Operation } from 'fast-json-patch';
import { http, HttpResponse } from 'msw';
import { expect } from 'vitest';
import { page, userEvent } from 'vitest/browser';
import { CreateIntakeForm } from '../../../generated/api/governance/createIntakeForm';
import {
  FieldKind,
  IntakeForm,
  IntakeFormField,
  TargetEntityType,
} from '../../../generated/governance/intakeForm';
import { CustomProperty } from '../../../generated/type/customProperty';
import { customProperty } from '../fixtures/customProperties';
import { uid } from '../fixtures/entities';
import { worker } from '../msw';

/** The three entity types the designer scenarios cover, as the spec labels them. */
export const DESIGNER_SCENARIOS = [
  { entityType: TargetEntityType.DataProduct, label: 'Data Product' },
  { entityType: TargetEntityType.Domain, label: 'Domain' },
  { entityType: TargetEntityType.GlossaryTerm, label: 'Glossary Term' },
] as const;

/** Three string custom properties of `entityType`: steward, audience, source. */
export const threeProperties = (entityType: string): CustomProperty[] =>
  ['Steward', 'Audience', 'Source'].map((role) =>
    customProperty('string', `pw${entityType}${role}`)
  );

export const customField = (
  property: string,
  required = false
): IntakeFormField => ({
  fieldKind: FieldKind.CustomProperty,
  fieldLabel: property,
  fieldPath: `extension.${property}`,
  required,
});

export const nativeField = (
  path: string,
  label: string,
  required = true
): IntakeFormField => ({
  fieldKind: FieldKind.Native,
  fieldLabel: label,
  fieldPath: path,
  required,
});

/**
 * IntakeFormUtil.synchronizeFields: `formFields` win when present (else they
 * are built from the legacy `requiredFields`), and `requiredFields` is always
 * recomputed from the required ones.
 */
const synchronize = (form: IntakeForm): IntakeForm => {
  const formFields = form.formFields?.length
    ? form.formFields
    : (form.requiredFields ?? []).map((field) => ({
        ...field,
        required: true,
      }));

  return {
    ...form,
    formFields,
    requiredFields: formFields
      .filter((field) => field.required)
      .map(({ fieldKind, fieldLabel, fieldPath, errorMessage }) => ({
        fieldKind,
        fieldLabel,
        fieldPath,
        ...(errorMessage ? { errorMessage } : {}),
      })),
  };
};

let formCount = 0;

/** An intake form for `entityType` as the server stores it. */
export const intakeForm = (
  entityType: TargetEntityType,
  formFields: IntakeFormField[] = [],
  enabled = true
): IntakeForm =>
  synchronize({
    id: uid('5f2e8a1b', (formCount += 1)),
    name: entityType,
    fullyQualifiedName: entityType,
    displayName: `${entityType} Intake Form`,
    entityType,
    enabled,
    formFields,
    owners: [],
  });

const badRequest = (message: string) =>
  HttpResponse.json({ code: 400, message }, { status: 400 });

export interface IntakeFormsServer {
  forms: () => IntakeForm[];
  posts: CreateIntakeForm[];
  puts: CreateIntakeForm[];
  patches: Operation[][];
  deletes: string[];
}

/**
 * `/api/v1/governance/intakeForms` as IntakeFormResource answers it: one form
 * per entity type (a second one is a 400, as `ensureUniquePerEntityType`
 * throws), PUT updates the form of the same name, PATCH applies the JSON
 * patch, DELETE removes it, and `requiredFields` is always derived from the
 * required `formFields`. `properties` are each entity type's custom
 * properties, which the designer lists.
 */
export const serveIntakeForms = (
  initial: IntakeForm[] = [],
  properties: Partial<Record<TargetEntityType, CustomProperty[]>> = {}
): IntakeFormsServer => {
  let stored = initial.map(synchronize);
  const server: IntakeFormsServer = {
    forms: () => stored,
    posts: [],
    puts: [],
    patches: [],
    deletes: [],
  };
  const taken = (body: CreateIntakeForm) =>
    stored.find(
      (form) => form.entityType === body.entityType && form.name !== body.name
    );

  worker.use(
    http.get('/api/v1/governance/intakeForms', () =>
      HttpResponse.json({ data: stored, paging: { total: stored.length } })
    ),
    http.get(
      '/api/v1/governance/intakeForms/entityType/:type',
      ({ params }) => {
        const form = stored.find(
          (f) => f.entityType === params.type && f.enabled
        );

        return form
          ? HttpResponse.json(form)
          : HttpResponse.json(
              { code: 404, message: 'No enabled intake form' },
              { status: 404 }
            );
      }
    ),
    http.get('/api/v1/governance/intakeForms/:id', ({ params }) => {
      const form = stored.find((f) => f.id === params.id);

      return form
        ? HttpResponse.json(form)
        : HttpResponse.json(
            {
              code: 404,
              message: `intakeForm instance for ${params.id} not found`,
            },
            { status: 404 }
          );
    }),
    http.post('/api/v1/governance/intakeForms', async ({ request }) => {
      const body = (await request.json()) as CreateIntakeForm;
      server.posts.push(body);
      if (stored.some((form) => form.entityType === body.entityType)) {
        return badRequest(
          `An IntakeForm already exists for entityType '${body.entityType}'`
        );
      }
      const created = synchronize({
        ...intakeForm(body.entityType as unknown as TargetEntityType),
        ...(body as unknown as IntakeForm),
      });
      stored = [...stored, created];

      return HttpResponse.json(created, { status: 201 });
    }),
    http.put('/api/v1/governance/intakeForms', async ({ request }) => {
      const body = (await request.json()) as CreateIntakeForm;
      server.puts.push(body);
      if (taken(body)) {
        return badRequest(
          `An IntakeForm already exists for entityType '${body.entityType}'`
        );
      }
      const existing = stored.find((form) => form.name === body.name);
      const updated = synchronize({
        ...(existing ??
          intakeForm(body.entityType as unknown as TargetEntityType)),
        ...(body as unknown as IntakeForm),
      });
      stored = existing
        ? stored.map((form) => (form === existing ? updated : form))
        : [...stored, updated];

      return HttpResponse.json(updated, { status: existing ? 200 : 201 });
    }),
    http.patch(
      '/api/v1/governance/intakeForms/:id',
      async ({ params, request }) => {
        const ops = (await request.json()) as Operation[];
        server.patches.push(ops);
        const index = stored.findIndex((form) => form.id === params.id);
        const updated = synchronize(
          applyPatch(deepClone(stored[index]), ops).newDocument
        );
        stored = stored.map((form, i) => (i === index ? updated : form));

        return HttpResponse.json(updated);
      }
    ),
    http.delete('/api/v1/governance/intakeForms/:id', ({ params, request }) => {
      server.deletes.push(`${params.id}${new URL(request.url).search}`);
      const deleted = stored.find((form) => form.id === params.id);
      stored = stored.filter((form) => form.id !== params.id);

      return HttpResponse.json(deleted);
    }),
    http.get(
      '/api/v1/metadata/types/name/:type/customProperties',
      ({ params }) =>
        HttpResponse.json(properties[params.type as TargetEntityType] ?? [])
    )
  );

  return server;
};

/** What the page last sent for `entityType`, POST or PUT. */
export const lastWrite = (server: IntakeFormsServer) =>
  [...server.posts, ...server.puts].at(-1) as CreateIntakeForm;

export const includeBox = (path: string) => page.getByTestId(`include-${path}`);
export const requireBox = (path: string) => page.getByTestId(`require-${path}`);

/**
 * Opens the Add Intake Form menu and returns the item for `label`. react-aria
 * renders the menu on the next frame, so the item is awaited before use.
 */
export const openAddMenu = async (label: string) => {
  await userEvent.click(page.getByTestId('add-intake-form'));
  const item = page
    .getByRole('menu')
    .getByRole('menuitem')
    .filter({ hasText: label });

  await expect.element(item).toBeVisible();

  return item;
};
