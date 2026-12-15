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
 * The editor half of `Create Data Contract and validate for <Entity>` in
 * playwright/e2e/Pages/DataContracts.spec.ts: on an asset's Contract tab, a
 * contract is created (details, owner, terms, schema, two semantics, one of
 * them deleted), run, viewed as YAML, exported, edited, deleted and imported
 * again from an ODCS and an OpenMetadata YAML. Real page, real editor; only the
 * network is mocked. Each step asserts what the page sends and what it shows
 * after the round trip. Whether the semantics pass is the server's concern:
 * DataContractSemanticsRuleIT#ownersIsAndDescriptionIsSetFollowTheAsset.
 *
 * One `DataContractLifecycle.<Entity>.browser.test.tsx` per entity type calls
 * `describeContractLifecycle`, so Vitest runs the types in parallel.
 */
import { Operation } from 'fast-json-patch';
import { describe, expect, test } from 'vitest';
import { page, userEvent } from 'vitest/browser';
import {
  CustomizeEntityType,
  ENTITY_PAGE_TYPE_MAP,
} from '../../../constants/Customize.constants';
import {
  DataContract,
  EntityStatus,
} from '../../../generated/entity/data/dataContract';
import { Column } from '../../../generated/entity/data/table';
import { Topic } from '../../../generated/entity/data/topic';
import { ContractExecutionStatus } from '../../../generated/entity/datacontract/dataContractResult';
import { useApplicationStore } from '../../../hooks/useApplicationStore';
import { API_COLLECTION_PAGE } from '../custom-properties/customPropertyValues.contract';
import { PERSONA, serveDocStore } from '../customize-page/customizePage';
import {
  entityConfig,
  EntityLabel,
  EntityLike,
  mountEntityPage,
  PageConfig,
  TEAMS,
  USERS,
} from '../entity-matrix/entityMatrix';
import { serviceConfigOf } from '../entity-matrix/serviceEntity.contract';
import {
  contractResult,
  ContractServer,
  CONTRACT_ID,
  serveDataContracts,
  serveSuggestions,
} from '../fixtures/dataContracts';
import { ADMIN } from '../fixtures/personas';
import { networkIdle } from '../network';
import { suiteTimeout } from '../timeouts';
import {
  editorTab,
  fillContractName,
  fillSemanticRule,
  importYaml,
  nameSemantic,
  openContractTab,
  pickAction,
  pickOwner,
  recordDownloads,
  rule,
  saveButton,
  saveSemantic,
  selectAll,
  semanticCard,
  setPageSelected,
  startNewContract,
  typeInEditor,
} from './dataContract';

const OWNER = USERS[0];
const OWNER_REF = {
  id: OWNER.id,
  type: 'user',
  name: OWNER.name,
  displayName: OWNER.displayName,
  fullyQualifiedName: OWNER.fullyQualifiedName,
};

/** The two rules of the spec's first semantic, as the builder sends them. */
const OWNER_IS = `{"and":[{"some":[{"var":"owners"},{"==":[{"var":"fullyQualifiedName"},"${OWNER.fullyQualifiedName}"]}]}]}`;
const DESCRIPTION_IS_SET = '{"!=":[{"var":"description"},null]}';

/**
 * The types whose contract has a Schema tab
 * (DataContractUtils.getDataContractTabByEntity); the spec's
 * `entitySupportsSchema` lists the same four.
 */
const SCHEMA_TYPES = new Set<ContractLabel>([
  'Table',
  'Topic',
  'DashboardDataModel',
  'ApiEndpoint',
]);

/** The fields the Schema tab lists for an asset: columns, or schema fields. */
const schemaFieldsOf = (asset: EntityLike) =>
  (asset.columns ??
    asset.messageSchema?.schemaFields ??
    (asset as { responseSchema?: Topic['messageSchema'] }).responseSchema
      ?.schemaFields ??
    []) as Column[];

const fqnsOf = (fields?: { fullyQualifiedName?: string }[]) =>
  (fields ?? []).map((field) => field.fullyQualifiedName);

/** A saved contract, as the server returns it, for the steps that start from one. */
const savedContract = (
  entity: { id: string; type: string; fullyQualifiedName?: string },
  schema?: Column[]
): DataContract => ({
  id: CONTRACT_ID,
  name: 'orders_contract',
  displayName: 'orders_contract',
  fullyQualifiedName: `${entity.fullyQualifiedName}.dataContract_orders_contract`,
  description: 'new data contract description',
  entity,
  entityStatus: EntityStatus.Draft,
  owners: [OWNER_REF],
  termsOfUse: { content: 'Terms the consumers accept' },
  semantics: [
    {
      name: 'Owned and described',
      description: 'The asset has its owner and a description',
      enabled: true,
      rule: `{"and":[{"some":[{"var":"owners"},{"==":[{"var":"fullyQualifiedName"},"${OWNER.fullyQualifiedName}"]}]},{"!=":[{"var":"description"},null]}]}`,
    },
  ],
  ...(schema && { schema }),
  version: 0.1,
  deleted: false,
});

const ODCS_WITH_SLA_YAML = `apiVersion: v3.1.0
kind: DataContract
id: sla-contract
name: ODCS Contract with SLA
version: "1.0.0"
status: active
slaProperties:
  - property: freshness
    value: "24"
    unit: hour
  - property: latency
    value: "30"
    unit: minute
  - property: retention
    value: "365"
    unit: day
`;

const OM_YAML = `name: test contract
displayName: test contract
entityStatus: Approved
semantics: []
sla:
  refreshFrequency:
    interval: 1
    unit: hour
  maxLatency:
    value: 1
    unit: hour
  timezone: GMT+00:00 (Europe/London)
  retention:
    period: 5
    unit: day
owners: []
reviewers: []
`;

/**
 * The contract's Schema tab lists an endpoint's response fields; the shared
 * fixture only carries request fields, so the endpoint answers with the same
 * fields as its response, named the way APIEndpointRepository.setFieldFQN
 * names them (`<endpoint>.responseSchema.<field>`).
 */
const withResponseSchema = (config: PageConfig): PageConfig => ({
  ...config,
  make: () => {
    const endpoint = config.make() as EntityLike & {
      fullyQualifiedName: string;
    };
    const schemaFields = (endpoint.requestSchema?.schemaFields ?? []).map(
      (field) => ({
        ...field,
        fullyQualifiedName: `${endpoint.fullyQualifiedName}.responseSchema.${field.name}`,
      })
    );

    return { ...endpoint, responseSchema: { schemaFields } } as EntityLike;
  },
});

/** The data assets plus the database, schema and API collection pages a contract can sit on. */
export type ContractLabel =
  | EntityLabel
  | 'Database'
  | 'DatabaseSchema'
  | 'ApiCollection';

const contractConfigOf = (label: ContractLabel): PageConfig => {
  switch (label) {
    case 'ApiEndpoint':
      return withResponseSchema(entityConfig(label));
    case 'ApiCollection':
      return API_COLLECTION_PAGE;
    case 'Database':
    case 'DatabaseSchema':
      return serviceConfigOf(label);
    default:
      return entityConfig(label);
  }
};

/** A persona document whose `pageType` page shows only `tabs`. */
const layoutWith = (pageType: string, tabs: string[]) => ({
  pages: [
    {
      pageType,
      tabs: tabs.map((id) => ({ id, name: id, layout: [], editable: false })),
    },
  ],
});

export const describeContractLifecycle = (label: ContractLabel) => {
  const config = contractConfigOf(label);

  describe(`Data contract on ${label}`, suiteTimeout(120_000), () => {
    let server: ContractServer;
    let entity: { id: string; type: string; fullyQualifiedName?: string };

    const mount = async (
      seed?: (e: typeof entity, asset: EntityLike) => DataContract
    ) => {
      const made = config.make();
      entity = {
        id: made.id,
        // The route's entity type (`/table/...`, `/mlmodel/...`).
        type: config.url.split('/')[1],
        fullyQualifiedName: (made as { fullyQualifiedName?: string })
          .fullyQualifiedName,
      };
      server = serveDataContracts(entity, seed?.(entity, made));
      serveSuggestions({ user: USERS, team: TEAMS });
      const mounted = await mountEntityPage(config, ADMIN);
      await openContractTab();

      return mounted;
    };

    test('create a contract with details, terms, schema and semantics', async () => {
      await mount();
      await startNewContract();
      await fillContractName('orders_contract');
      await typeInEditor('new data contract description');
      await pickOwner(OWNER.displayName);

      await userEvent.click(editorTab('Terms of Service'));
      await typeInEditor('Terms the consumers accept');

      // The tab exists exactly for the types that have one.
      const hasSchema = SCHEMA_TYPES.has(label);
      let shownFields: (string | null)[] = [];
      if (hasSchema) {
        await userEvent.click(editorTab('Schema'));
        await setPageSelected(true);
        shownFields = page
          .getByCSS('[data-row-key]')
          .elements()
          .map((row) => row.getAttribute('data-row-key'));

        expect(shownFields).not.toHaveLength(0);
      } else {
        expect(editorTab('Schema').query()).toBeNull();
      }

      await userEvent.click(editorTab('Semantics'));

      await expect
        .element(page.getByTestId('add-semantic-button'))
        .toBeDisabled();

      await nameSemantic(0, 'Owned and described', 'Owner and description');
      await fillSemanticRule(0, {
        field: 'Owners',
        operator: 'Is',
        pick: OWNER.displayName,
      });
      await userEvent.click(page.getByRole('button', { name: 'Add New Rule' }));
      await fillSemanticRule(1, { field: 'Description', operator: 'Is Set' });
      await saveSemantic(0, 'Owned and described');

      await userEvent.click(semanticCard(0).getByCSS('.expand-collapse-icon'));

      await expect
        .element(page.getByCSS('.semantic-rule-editor-view-only'))
        .toBeVisible();

      await userEvent.click(page.getByTestId('add-semantic-button'));
      await nameSemantic(1, 'Has a display name', 'Display name is set');
      await fillSemanticRule(0, {
        field: 'Display Name',
        operator: 'Is Set',
      });
      await saveSemantic(1, 'Has a display name');
      await userEvent.click(page.getByTestId('delete-semantic-1'));

      await expect.element(semanticCard(1)).not.toBeInTheDocument();

      await userEvent.click(saveButton());

      await expect.poll(() => server.creates.length).toBe(1);
      const [created] = server.creates;
      expect(created).toMatchObject({
        name: 'orders_contract',
        displayName: 'orders_contract',
        description: '<p>new data contract description</p>',
        entity: { id: entity.id, type: entity.type },
        entityStatus: EntityStatus.Draft,
        owners: [expect.objectContaining({ id: OWNER.id, type: 'user' })],
        termsOfUse: '<p>Terms the consumers accept</p>',
      });
      // Every field the page listed, and none for a type without a schema.
      expect(fqnsOf(created.schema)).toEqual(shownFields);
      expect(created.semantics).toHaveLength(1);
      expect(JSON.parse(created.semantics?.[0].rule ?? '')).toEqual({
        and: [JSON.parse(OWNER_IS).and[0], JSON.parse(DESCRIPTION_IS_SET)],
      });

      await expect
        .element(page.getByTestId('contract-title'))
        .toHaveTextContent('orders_contract');
      await expect.element(page.getByText('Terms of Service')).toBeVisible();
      await expect
        .element(page.getByTestId('contract-sla-card'))
        .not.toBeInTheDocument();
    });

    test('a run shows the semantics status on the tab and in the header', async () => {
      await mount((e) => savedContract(e));
      server.setLatestResult(
        contractResult(
          `${entity.fullyQualifiedName}.dataContract_orders_contract`,
          ContractExecutionStatus.Failed,
          { passed: 0, failed: 1 }
        )
      );
      await pickAction('contract-run-now-button');

      await expect.poll(() => server.validations).toEqual([CONTRACT_ID]);

      // No reload: the header reads the same contract query the tab refreshes.
      await expect
        .element(page.getByTestId('contract-status-card-item-semantics-status'))
        .toHaveTextContent('Failed');
      await expect
        .element(page.getByTestId('data-contract-latest-result-btn'))
        .toHaveTextContent('Contract Failed');
    });

    test.each([
      ['keeps', true],
      ['leaves out', false],
    ])(
      'a persona layout that %s the Contract tab shows the header badge only with it',
      async (_, withContract) => {
        const route = config.url.split('/')[1] as CustomizeEntityType;
        serveDocStore(
          PERSONA,
          layoutWith(ENTITY_PAGE_TYPE_MAP[route], [
            'activity_feed',
            'custom_properties',
            ...(withContract ? ['contract'] : []),
          ])
        );
        useApplicationStore.setState({
          selectedPersona: {
            id: PERSONA.id,
            type: 'persona',
            name: PERSONA.name,
            fullyQualifiedName: PERSONA.fullyQualifiedName,
          },
        });
        const made = config.make();
        entity = {
          id: made.id,
          type: route,
          fullyQualifiedName: (made as { fullyQualifiedName?: string })
            .fullyQualifiedName,
        };
        server = serveDataContracts(entity, {
          ...savedContract(entity),
          latestResult: {
            status: ContractExecutionStatus.Failed,
            resultId: CONTRACT_ID,
            timestamp: 1,
          },
        });
        serveSuggestions({ user: USERS, team: TEAMS });
        await mountEntityPage(config, ADMIN);

        await expect
          .element(page.getByRole('tab').getByTestId('activity_feed'))
          .toBeVisible();
        await expect
          .element(page.getByRole('tab').getByTestId('custom_properties'))
          .toBeVisible();

        const tab = page.getByRole('tab').getByTestId('contract');
        const badge = page.getByTestId('data-contract-latest-result-btn');
        if (withContract) {
          await expect.element(tab).toBeVisible();
          await expect.element(badge).toHaveTextContent('Contract Failed');
        } else {
          await expect.element(tab).not.toBeInTheDocument();
          // The badge would be absent anyway until the contract, with its
          // latest result, has been answered.
          await networkIdle();

          expect(badge.query()).toBeNull();
        }
      }
    );

    test('a run still going shows Running on the tab and in the header', async () => {
      await mount((e) => savedContract(e));
      server.setLatestResult(
        contractResult(
          `${entity.fullyQualifiedName}.dataContract_orders_contract`,
          ContractExecutionStatus.Running
        )
      );
      await pickAction('contract-run-now-button');

      await expect
        .element(page.getByTestId('contract-running-badge'))
        .toHaveTextContent('Contract Running');
      await expect
        .element(page.getByTestId('data-contract-latest-result-btn'))
        .toHaveTextContent('Contract Running');
    });

    test('YAML view and the native and ODCS exports', async () => {
      await mount((e) => savedContract(e));
      await userEvent.click(page.getByTestId('contract-view-switch-tab-yaml'));
      const code = page.getByTestId('code-mirror-container');

      await expect.element(code).toBeVisible();
      await expect.element(code.getByTestId('query-copy-button')).toBeVisible();

      const downloads = recordDownloads();
      await pickAction('export-contract-button');

      await expect
        .poll(() => downloads.files)
        .toEqual(['orders_contract.yaml']);

      await pickAction('export-odcs-contract-button');
      await userEvent.click(
        page.getByTestId('odcs-export-modal').getByTestId('confirm-odcs-export')
      );

      await expect
        .poll(() => server.exports.map((e) => e.path))
        .toEqual([`/api/v1/dataContracts/${CONTRACT_ID}/odcs/yaml`]);
      await expect.poll(() => downloads.files).toHaveLength(2);
      downloads.stop();
    });

    test('edit the details, schema and semantics', async () => {
      await mount((e, asset) =>
        savedContract(
          e,
          SCHEMA_TYPES.has(label) ? schemaFieldsOf(asset) : undefined
        )
      );
      await pickAction('contract-edit-button');

      await expect.element(saveButton()).toBeDisabled();

      await fillContractName('Orders contract v2');
      await typeInEditor('Modified Data Contract Description');
      await pickOwner(USERS[1].displayName);

      // The saved fields show as selected; clearing them drops the schema.
      if (SCHEMA_TYPES.has(label)) {
        await userEvent.click(editorTab('Schema'));

        await expect
          .poll(() => (selectAll().element() as HTMLInputElement).checked)
          .toBe(true);

        await setPageSelected(false);
      }

      await userEvent.click(editorTab('Semantics'));
      await userEvent.click(
        rule(1).getByTestId('delete-condition-button').last()
      );

      await expect
        .element(
          page.getByTestId('query-builder-form-field').getByText('Description')
        )
        .not.toBeInTheDocument();

      await userEvent.click(saveButton());

      await expect.poll(() => server.patches.length).toBe(1);
      const ops = server.patches[0] as (Operation & { value?: unknown })[];
      expect(ops).toEqual(
        expect.arrayContaining([
          expect.objectContaining({
            path: '/displayName',
            value: 'Orders contract v2',
          }),
        ])
      );
      expect(JSON.parse(server.current()?.semantics?.[0].rule ?? '')).toEqual(
        JSON.parse(OWNER_IS)
      );
      // The new owner is added to the one the contract had.
      expect(server.current()?.owners?.map((owner) => owner.id)).toEqual([
        OWNER.id,
        USERS[1].id,
      ]);
      expect(server.current()?.schema ?? []).toEqual([]);

      await expect
        .element(page.getByTestId('contract-title'))
        .toHaveTextContent('Orders contract v2');
      await expect
        .element(page.getByText('Modified Data Contract Description'))
        .toBeVisible();
      await expect
        .element(page.getByTestId('schema-table-card'))
        .not.toBeInTheDocument();
    });

    test('delete, then import from ODCS and OpenMetadata YAML', async () => {
      await mount((e) => savedContract(e));
      await pickAction('delete-contract-button');
      await userEvent.click(page.getByTestId('confirm-button'));

      await expect.poll(() => server.deletes).toEqual([CONTRACT_ID]);
      await expect
        .element(page.getByTestId('no-data-placeholder'))
        .toBeVisible();

      await importYaml('import-odcs-contract-button', ODCS_WITH_SLA_YAML);

      await expect.poll(() => server.imports.length).toBe(1);
      expect(server.imports[0].path).toBe('/api/v1/dataContracts/odcs/yaml');
      expect(server.imports[0].params.get('entityId')).toBe(entity.id);
      await expect
        .element(page.getByTestId('contract-title'))
        .toHaveTextContent('ODCS Contract with SLA');
      await expect.element(page.getByTestId('contract-sla-card')).toBeVisible();

      await pickAction('delete-contract-button');
      await userEvent.click(page.getByTestId('confirm-button'));

      await expect
        .element(page.getByTestId('no-data-placeholder'))
        .toBeVisible();

      await importYaml('import-openmetadata-contract-button', OM_YAML);

      await expect.poll(() => server.creates.length).toBe(1);
      expect(server.creates[0]).toMatchObject({
        name: 'test contract',
        entity: { id: entity.id },
        sla: { refreshFrequency: { interval: 1, unit: 'hour' } },
      });
      await expect
        .element(page.getByTestId('contract-title'))
        .toHaveTextContent('test contract');
      await expect.element(page.getByTestId('contract-sla-card')).toBeVisible();
    });
  });
};
