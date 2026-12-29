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
 * The page side of playwright/e2e/Pages/ODCSImportExport.spec.ts: the ODCS
 * import modal on a table's Contract tab and the two exports. The modal
 * rejects a document it cannot read before asking the server, shows a preview,
 * renders the import report the server answers, lets the user pick one object
 * of a multi-object document and turn test-case creation off, and sends the
 * document with what was chosen. The tab then shows the contract the server
 * stored. Real page, real modal; only the network is mocked.
 *
 * What the server maps, reports and exports is DataContractOdcsImportIT's and
 * DataContractOdcsExportIT's: each served report below is shaped like the one
 * ODCSImportReportBuilder writes for that document, with the test that pins it
 * named beside it.
 */
import { http, HttpResponse } from 'msw';
import { afterEach, beforeEach, describe, expect, test, vi } from 'vitest';
import { page, userEvent } from 'vitest/browser';
import {
  DataContract,
  MaxLatencyUnit,
  RefreshFrequencyUnit,
} from '../../../generated/entity/data/dataContract';
import {
  ContractValidation,
  OdcsImportIssueCategory,
  OdcsImportIssueSeverity,
  ODCSImportReport,
  Outcome,
} from '../../../generated/entity/datacontract/contractValidation';
import { entityConfig, mountEntityPage } from '../entity-matrix/entityMatrix';
import {
  ContractServer,
  CONTRACT_ID,
  serveDataContracts,
} from '../fixtures/dataContracts';
import { ADMIN } from '../fixtures/personas';
import { makeTable, TABLE_FQN } from '../fixtures/table';
import { worker } from '../msw';
import { networkIdle } from '../network';
import { withToasts } from '../session';
import { scaled, suiteTimeout } from '../timeouts';
import { openActions, openContractTab, recordDownloads } from './dataContract';

// The documents of playwright/constant/dataContracts.ts the spec imports.
const BASIC_YAML = `apiVersion: v3.1.0
kind: DataContract
id: basic-contract
name: Orders Basic Contract
version: "1.0.0"
status: active
`;

const FULL_YAML = `apiVersion: v3.1.0
kind: DataContract
id: full-contract
name: Customer Analytics Full Contract
version: "2.1.0"
status: active
description:
  purpose: Comprehensive data contract for customer analytics.
slaProperties:
  - property: freshness
    value: "12"
    unit: hour
  - property: latency
    value: "2"
    unit: hour
  - property: retention
    value: "365"
    unit: day
roles:
  - role: data_admin
    description: Full access to all data
    access: readWrite
  - role: analyst
    description: Read-only access for analysis
    access: read
`;

const DRAFT_YAML = `apiVersion: v3.1.0
kind: DataContract
id: draft-contract
name: Draft ODCS Contract
version: "0.1.0"
status: draft
description:
  purpose: This is a draft contract under review.
`;

const TIMESTAMPS_YAML = `apiVersion: v3.1.0
kind: DataContract
id: timestamp-contract
name: ODCS Contract with Timestamp Types
version: "1.0.0"
status: active
description:
  purpose: Contract testing v3.1.0 timestamp and time types
slaProperties:
  - property: freshness
    value: "6"
    unit: hour
  - property: latency
    value: "15"
    unit: minute
  - property: availabilityTime
    value: "09:00"
    valueExt: "GMT-05:00 (America/New York)"
`;

const SLA_YAML = `apiVersion: v3.1.0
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

const MINIMAL_YAML = `apiVersion: v3.1.0
kind: DataContract
id: minimal-contract
name: Minimal Contract
version: "1.0.0"
status: active
`;

const TEAM_YAML = `apiVersion: v3.1.0
kind: DataContract
id: team-owner-contract
name: Team Owner Contract
version: "1.0.0"
status: active
description:
  purpose: Test team/owner resolution during import
team:
  - username: admin
    name: Admin User
    role: owner
`;

const MARKDOWN_YAML = `apiVersion: v3.1.0
kind: DataContract
id: markdown-description-contract
name: Markdown Description Contract
version: "1.0.0"
status: active
description:
  purpose: |
    # Data Contract Overview

    This contract defines the **quality standards** for our _customer analytics_ data.

    ## Key Features

    - **Real-time updates** every 15 minutes
    - Supports \`SQL\` and \`Python\` queries

    > Note: This data is subject to GDPR compliance requirements.

    For more details, see the [documentation](https://example.com/docs).
`;

const BASIC_JSON = `{
  "apiVersion": "v3.1.0",
  "kind": "DataContract",
  "id": "basic-contract-json",
  "name": "Basic ODCS Contract JSON",
  "version": "1.0.0",
  "status": "active"
}`;

const WRONG_APIVERSION_YAML = `apiVersion: v1.0.0
kind: DataContract
id: wrong-apiversion
name: Wrong API Version Contract
version: "1.0.0"
status: active
`;

const WRONG_KIND_YAML = `apiVersion: v3.1.0
kind: WrongKind
id: wrong-kind
name: Wrong Kind Contract
version: "1.0.0"
status: active
`;

const SCHEMA_FIELDS_YAML = `apiVersion: v3.1.0
kind: DataContract
id: invalid-schema-contract
name: Contract with Invalid Schema Fields
version: "1.0.0"
status: active
schema:
  - name: data
    properties:
      - name: customers
        logicalType: string
      - name: orders
        logicalType: integer
`;

const MULTI_OBJECT_YAML = `apiVersion: v3.1.0
kind: DataContract
id: multi-object-simple-contract
name: Multi-Object Simple Contract
version: "1.0.0"
status: active
schema:
  - name: customers
    logicalType: object
  - name: payments
    logicalType: object
  - name: products
    logicalType: object
slaProperties:
  - property: freshness
    value: "12"
    unit: hour
`;

const QUALITY_YAML = `apiVersion: v3.1.0
kind: DataContract
id: quality-report-contract
name: ODCS Contract with Runnable Quality Rules
version: "1.0.0"
status: active
schema:
  - name: table
    logicalType: object
    quality:
      - name: Table is not empty
        metric: rowCount
        mustBeGreaterThan: 0
    properties:
      - name: id
        businessName: Shop
        logicalType: integer
        quality:
          - name: Id is set
            metric: nullValues
            mustBe: 0
quality:
  - name: Steward review
    type: text
`;

/** The documents the modal rejects itself, before asking the server. */
const UNREADABLE: Array<[string, string, string]> = [
  [
    'malformed YAML',
    'invalid-malformed-yaml.yaml',
    'apiVersion: v3.1.0\nkind: DataContract\nname: [unclosed\n  status: : active\n',
  ],
  [
    'no apiVersion',
    'invalid-missing-apiversion.yaml',
    BASIC_YAML.replace('apiVersion: v3.1.0\n', ''),
  ],
  [
    'no status',
    'invalid-missing-status.yaml',
    BASIC_YAML.replace('status: active\n', ''),
  ],
  [
    'no kind',
    'invalid-missing-kind.yaml',
    BASIC_YAML.replace('kind: DataContract\n', ''),
  ],
  ['an empty file', 'invalid-empty-file.yaml', '# this is a comment\n'],
  [
    'malformed JSON',
    'invalid-malformed.json',
    '{\n  "apiVersion": "v3.1.0",\n  "id": "malformed-json"\n  "name": "Missing comma"\n}',
  ],
];

const report = (overrides: Partial<ODCSImportReport>): ODCSImportReport => ({
  odcsVersion: 'v3.1.0',
  canImport: true,
  canCreateTestCases: true,
  issues: [],
  qualityRules: [],
  ...overrides,
});

const blocking = (
  category: OdcsImportIssueCategory,
  field: string,
  path: string,
  message: string
) => ({
  severity: OdcsImportIssueSeverity.Blocking,
  category,
  field,
  path,
  occurrences: 1,
  message,
});

/** ODCSLenientReader.checkApiVersion (ODCSImportAnalyzerTest#documentThatCannotBeReadIsBlockedWithoutConversion). */
const UNSUPPORTED_VERSION = report({
  odcsVersion: 'v1.0.0',
  canImport: false,
  issues: [
    blocking(
      OdcsImportIssueCategory.Document,
      'apiVersion',
      'apiVersion',
      'ODCS v1.0.0 is not supported. OpenMetadata reads v3.2.0, v3.1.0, v3.0.2, v3.0.1, v3.0.0, v2.2.2, v2.2.1, v2.2.0.'
    ),
  ],
});

/** ODCSImportService.reportFailures: the published schema names the failing path. */
const WRONG_KIND = report({
  canImport: false,
  issues: [
    blocking(
      OdcsImportIssueCategory.Document,
      'kind',
      '/kind',
      'Invalid ODCS v3.1.0: /kind: does not have a value in the enumeration ["DataContract"]'
    ),
  ],
});

/** ODCSImportReportBuilder.addSchemaIssues (DataContractOdcsImportIT#testValidateODCSYamlPartiallyValidSchema). */
const MISSING_COLUMNS = report({
  canImport: false,
  issues: ['customers', 'orders'].map((column) =>
    blocking(
      OdcsImportIssueCategory.Schema,
      column,
      'schema',
      `Column \`${column}\` is in the contract but not in the table.`
    )
  ),
});

/** ODCSImportAnalyzerTest#reportSaysWhatEachRuleBecomesAndWhatIsLeftOut for QUALITY_YAML. */
const QUALITY_REPORT = (createTestCases: boolean) =>
  report({
    issues: [
      {
        severity: OdcsImportIssueSeverity.Warning,
        category: OdcsImportIssueCategory.Quality,
        field: 'quality',
        path: 'quality[0]',
        occurrences: 1,
        message: '`Steward review` is a text rule and is not run.',
      },
      {
        severity: OdcsImportIssueSeverity.Info,
        category: OdcsImportIssueCategory.Schema,
        field: 'businessName',
        path: 'schema[0].properties[0].businessName',
        occurrences: 1,
        message:
          '`businessName` is kept for ODCS export but not shown in OpenMetadata.',
      },
    ],
    qualityRules: [
      ...(createTestCases
        ? [
            {
              name: 'Table is not empty',
              outcome: Outcome.TestCase,
              testDefinition: 'tableRowCountToBeBetween',
              testCaseName: 'odcs_table_is_not_empty',
            },
            {
              name: 'Id is set',
              column: 'id',
              outcome: Outcome.TestCase,
              testDefinition: 'columnValuesToBeNotNull',
              testCaseName: 'odcs_id_is_set',
            },
          ]
        : ['Table is not empty', 'Id is set'].map((name) => ({
            name,
            outcome: Outcome.NotExecuted,
            reason: 'Test cases are not created for this import.',
          }))),
      {
        name: 'Steward review',
        outcome: Outcome.NotExecuted,
        reason:
          'It is a text rule: a prose expectation with nothing for OpenMetadata to run.',
      },
    ],
  });

const TABLE = {
  id: makeTable().id,
  type: 'table',
  fullyQualifiedName: TABLE_FQN,
};

/** What the server stores for FULL_YAML (DataContractOdcsImportIT#testImportModifyExportRoundTrip). */
const IMPORTED_FULL: DataContract = {
  id: CONTRACT_ID,
  name: 'Customer Analytics Full Contract',
  fullyQualifiedName: `${TABLE_FQN}.dataContract_Customer Analytics Full Contract`,
  entity: { id: TABLE.id, type: 'table' },
  description: 'Comprehensive data contract for customer analytics.',
  sla: {
    refreshFrequency: { interval: 12, unit: RefreshFrequencyUnit.Hour },
    maxLatency: { value: 2, unit: MaxLatencyUnit.Hour },
  },
  createdAt: 1_767_225_600_000,
  createdBy: 'admin',
  updatedAt: 1_767_225_600_000,
  updatedBy: 'admin',
};

let server: ContractServer;
/** Each import-modal request: its path and query. */
let modalRequests: URL[];

const modal = () => page.getByTestId('import-contract-modal');
const importButton = () => page.getByTestId('import-button');
const summary = () => page.getByTestId('odcs-import-summary');
const validations = () =>
  modalRequests.filter((url) => url.pathname.endsWith('/odcs/validate/yaml'));

/** Answers the modal's parse and validate requests as the server would for one document. */
const serveModal = ({
  validation = { valid: true, odcsImportReport: report({}) },
  schemaObjects = [],
}: {
  validation?: ContractValidation | ((url: URL) => ContractValidation);
  schemaObjects?: string[];
}) =>
  worker.use(
    http.post('/api/v1/dataContracts/odcs/parse/yaml', ({ request }) => {
      modalRequests.push(new URL(request.url));

      return HttpResponse.json({
        schemaObjects,
        hasMultipleObjects: schemaObjects.length > 1,
      });
    }),
    http.post('/api/v1/dataContracts/odcs/validate/yaml', ({ request }) => {
      const url = new URL(request.url);
      modalRequests.push(url);

      return HttpResponse.json(
        typeof validation === 'function' ? validation(url) : validation
      );
    })
  );

type ModalAnswers = Parameters<typeof serveModal>[0];

/** Mounts the table's Contract tab; `answers` replace the fixture's clean parse and validate. */
const mount = async (stored?: DataContract, answers: ModalAnswers = {}) => {
  modalRequests = [];
  server = serveDataContracts(TABLE, stored);
  serveModal(answers);
  await mountEntityPage(entityConfig('Table'), ADMIN, withToasts());
  await openContractTab();

  await expect
    .element(
      page
        .getByTestId(stored ? 'contract-title' : 'no-data-placeholder')
        .first()
    )
    .toBeVisible();
};

/** Opens the ODCS import modal from the empty tab, or from the actions menu over a contract. */
const openImport = async () => {
  if (server.current()) {
    await openActions();
  } else {
    await userEvent.click(page.getByTestId('add-contract-button'));

    await expect.element(page.getByTestId('add-contract-menu')).toBeVisible();
  }
  await userEvent.click(page.getByTestId('import-odcs-contract-button'));

  await expect.element(modal()).toBeVisible();
};

const upload = async (
  content: string,
  name: string,
  type = 'application/yaml'
) => {
  await userEvent.upload(
    page.getByTestId('file-upload-input'),
    new File([content], name, { type })
  );

  await expect.element(page.getByTestId('file-info-card')).toBeVisible();
};

/** Imports `content` into the empty tab and waits for the contract it stored. */
const importDocument = async (content: string, name: string) => {
  await openImport();
  await upload(content, name);

  await expect.element(importButton()).toBeEnabled();

  await userEvent.click(importButton());

  await expect.poll(() => server.imports.length).toBe(1);
  await expect
    .element(page.getByText('ODCS Contract imported successfully'))
    .toBeVisible();
};

describe('ODCS import and export', suiteTimeout(120_000), () => {
  describe('a table with no contract', () => {
    beforeEach(async () => {
      await mount();
    }, scaled(90_000));

    test.each(UNREADABLE)(
      'a document with %s shows a parse error and asks the server nothing',
      async (_case, name, content) => {
        await openImport();
        await upload(
          content,
          name,
          name.endsWith('.json') ? 'application/json' : 'application/yaml'
        );

        await expect
          .element(page.getByTestId('parse-error-panel'))
          .toBeVisible();
        await expect.element(importButton()).toBeDisabled();

        await networkIdle();

        expect(modalRequests).toEqual([]);
      }
    );

    test('Import is disabled until a file is chosen', async () => {
      await openImport();

      await expect.element(importButton()).toBeDisabled();

      await userEvent.click(page.getByTestId('cancel-button'));

      await expect.element(modal()).not.toBeInTheDocument();
    });

    test('the preview shows the name, version and status the document declares', async () => {
      await openImport();
      await upload(FULL_YAML, 'full-contract.yaml');

      const preview = page.getByTestId('contract-preview-card');

      await expect.element(preview).toHaveTextContent(/Contract Preview/);
      await expect
        .element(preview)
        .toHaveTextContent(/Customer Analytics Full Contract/);
      await expect.element(preview).toHaveTextContent(/2\.1\.0/);
      await expect.element(preview).toHaveTextContent(/active/);
    });

    test.each([
      ['a YAML document', BASIC_YAML, 'valid-basic.yaml', 'application/yaml'],
      ['a JSON document', BASIC_JSON, 'valid-basic.json', 'application/json'],
      [
        'a document with no schema',
        FULL_YAML,
        'valid-full.yaml',
        'application/yaml',
      ],
    ])(
      '%s the server can import: the report is ready and Import is enabled',
      async (_case, content, name, type) => {
        await openImport();
        await upload(content, name, type);

        await expect.element(summary()).toHaveTextContent(/Ready/);
        await expect.element(importButton()).toBeEnabled();
        await expect
          .element(page.getByTestId('odcs-report-blocking-issues'))
          .not.toBeInTheDocument();

        const [validation] = validations();

        expect(validation.searchParams.get('entityId')).toBe(TABLE.id);
        expect(validation.searchParams.get('entityType')).toBe('table');
        expect(validation.searchParams.get('createTestCases')).toBe('true');
      }
    );

    test('a single-object document shows no object selector', async () => {
      await openImport();
      await upload(FULL_YAML, 'valid-full.yaml');

      await expect.element(summary()).toBeVisible();
      await expect
        .element(page.getByTestId('object-selector-section'))
        .not.toBeInTheDocument();
    });
  });

  describe.each([
    [
      'an unsupported apiVersion',
      WRONG_APIVERSION_YAML,
      UNSUPPORTED_VERSION,
      ['v1.0.0'],
    ],
    ['a wrong kind', WRONG_KIND_YAML, WRONG_KIND, ['/kind']],
    [
      'columns the table does not have',
      SCHEMA_FIELDS_YAML,
      MISSING_COLUMNS,
      ['customers', 'orders'],
    ],
  ])('a document with %s', (_case, content, odcsImportReport, named) => {
    beforeEach(async () => {
      await mount(undefined, {
        validation: { valid: false, odcsImportReport },
      });
    }, scaled(90_000));

    test('the report cannot import, names what blocks it, and Import is disabled', async () => {
      await openImport();
      await upload(content, 'blocked.yaml');

      await expect.element(summary()).toHaveTextContent(/Cannot Import/);

      for (const text of named) {
        await expect
          .element(page.getByTestId('odcs-report-blocking-issues'))
          .toHaveTextContent(new RegExp(text));
      }

      await expect.element(importButton()).toBeDisabled();
    });
  });

  describe('a document with quality rules', () => {
    beforeEach(async () => {
      await mount(undefined, {
        validation: (url) => ({
          valid: true,
          odcsImportReport: QUALITY_REPORT(
            url.searchParams.get('createTestCases') !== 'false'
          ),
        }),
      });
      await openImport();
      await upload(QUALITY_YAML, 'quality-report.yaml');
    }, scaled(90_000));

    const createTestCases = () =>
      page.getByRole('checkbox', {
        name: 'Create Test Cases from Quality Rules',
      });
    const rules = () => page.getByTestId('odcs-report-quality-rules');

    test('the report shows what each rule becomes, and Import creates the test cases', async () => {
      await expect.element(summary()).toHaveTextContent(/Ready with Warnings/);
      await expect
        .element(rules())
        .toHaveTextContent(/columnValuesToBeNotNull/);
      await expect
        .element(rules())
        .toHaveTextContent(/tableRowCountToBeBetween/);
      await expect.element(rules()).toHaveTextContent(/Not Run/);
      await expect
        .element(page.getByTestId('odcs-report-info'))
        .toHaveTextContent(/businessName/);
      await expect.element(createTestCases()).toBeChecked();

      await userEvent.click(
        page.getByRole('button', { name: 'Import with Warnings' })
      );

      await expect.poll(() => server.imports.length).toBe(1);

      expect(server.imports[0].params.get('createTestCases')).toBe('true');
      expect(server.imports[0].body).toBe(QUALITY_YAML);
    });

    test('turning test cases off re-validates without them and imports without them', async () => {
      await expect.element(createTestCases()).toBeChecked();

      await userEvent.click(page.getByTestId('create-test-cases-checkbox'));

      await expect.element(createTestCases()).not.toBeChecked();
      await expect
        .poll(() =>
          validations().map((url) => url.searchParams.get('createTestCases'))
        )
        .toEqual(['true', 'false']);
      await expect
        .element(rules())
        .not.toHaveTextContent(/columnValuesToBeNotNull/);

      await userEvent.click(
        page.getByRole('button', { name: 'Import with Warnings' })
      );

      await expect.poll(() => server.imports.length).toBe(1);

      expect(server.imports[0].params.get('createTestCases')).toBe('false');
    });
  });

  describe('a document with several schema objects', () => {
    const select = () => page.getByTestId('schema-object-select');
    const mountWith = async (objects: string[]) => {
      await mount(undefined, { schemaObjects: objects });
      await openImport();
      await upload(MULTI_OBJECT_YAML, 'valid-multi-object.yaml');

      await expect
        .element(page.getByTestId('object-selector-section'))
        .toBeVisible();
    };

    test('the modal asks for one object, lists them all, and keeps Import disabled until one is picked', async () => {
      await mountWith(['customers', 'payments', 'products']);

      await expect
        .element(page.getByTestId('multi-object-contract-detected'))
        .toBeVisible();
      await expect.element(importButton()).toBeDisabled();

      await userEvent.click(select());
      for (const name of ['customers', 'payments', 'products']) {
        await expect
          .element(page.getByTestId(`schema-object-option-${name}`))
          .toBeVisible();
      }
    });

    test('picking an object validates and imports that object', async () => {
      await mountWith(['customers', 'payments', 'products']);
      await userEvent.click(select());
      await userEvent.click(page.getByTestId('schema-object-option-customers'));

      await expect.element(select()).toHaveTextContent(/customers/);
      await expect
        .poll(() => validations().at(-1)?.searchParams.get('objectName'))
        .toBe('customers');
      await expect.element(summary()).toBeVisible();
      await expect.element(importButton()).toBeEnabled();

      await userEvent.click(importButton());

      await expect.poll(() => server.imports.length).toBe(1);

      expect(server.imports[0].params.get('objectName')).toBe('customers');
      await expect
        .element(page.getByTestId('contract-title'))
        .toHaveTextContent(/Multi-Object Simple Contract/);
      await expect.element(page.getByTestId('contract-sla-card')).toBeVisible();
    });

    test('an object named like the table is picked for the user', async () => {
      await mountWith(['customers', 'orders', 'products']);

      await expect.element(select()).toHaveTextContent(/orders/);
      await expect
        .poll(() => validations().at(-1)?.searchParams.get('objectName'))
        .toBe('orders');
      await expect.element(importButton()).toBeEnabled();
    });
  });

  describe('importing into a table with no contract', () => {
    beforeEach(async () => {
      await mount();
    }, scaled(90_000));

    test.each([
      ['a basic document', BASIC_YAML, 'Orders Basic Contract', false],
      ['a minimal document', MINIMAL_YAML, 'Minimal Contract', false],
      ['a draft document', DRAFT_YAML, 'Draft ODCS Contract', false],
      ['a document with a team', TEAM_YAML, 'Team Owner Contract', false],
      ['a full document', FULL_YAML, 'Customer Analytics Full Contract', true],
      [
        'a document with SLA properties',
        SLA_YAML,
        'ODCS Contract with SLA',
        true,
      ],
      [
        'a document with v3.1.0 timestamp types',
        TIMESTAMPS_YAML,
        'ODCS Contract with Timestamp Types',
        true,
      ],
    ])(
      '%s is sent as is and the tab shows the stored contract',
      async (_case, content, title, hasSla) => {
        await importDocument(content, 'contract.yaml');

        const [sent] = server.imports;

        expect(sent.path).toBe('/api/v1/dataContracts/odcs/yaml');
        expect(sent.body).toBe(content);
        expect(sent.params.get('entityId')).toBe(TABLE.id);
        expect(sent.params.get('entityType')).toBe('table');
        await expect
          .element(page.getByTestId('contract-title'))
          .toHaveTextContent(title);

        if (hasSla) {
          await expect
            .element(page.getByTestId('contract-sla-card'))
            .toBeVisible();
        } else {
          await expect
            .element(page.getByTestId('contract-sla-card'))
            .not.toBeInTheDocument();
        }
      }
    );

    test('a markdown description renders as markdown', async () => {
      await importDocument(MARKDOWN_YAML, 'markdown-description.yaml');

      const description = page.getByTestId('markdown-parser').first();

      await expect
        .element(page.getByTestId('contract-title'))
        .toHaveTextContent(/Markdown Description Contract/);
      await expect
        .element(
          description.getByRole('heading', { name: 'Data Contract Overview' })
        )
        .toBeVisible();
      await expect
        .element(description.getByText('quality standards'))
        .toBeVisible();
      await expect
        .element(description.getByRole('link', { name: 'documentation' }))
        .toBeVisible();
    });
  });

  describe('a table with an imported contract', () => {
    let exported: Blob[];
    let downloads: ReturnType<typeof recordDownloads>;

    beforeEach(async () => {
      exported = [];
      downloads = recordDownloads();
      const createObjectURL = URL.createObjectURL.bind(URL);
      vi.spyOn(URL, 'createObjectURL').mockImplementation((blob) => {
        exported.push(blob as Blob);

        return createObjectURL(blob);
      });
      await mount(IMPORTED_FULL);
    }, scaled(90_000));

    afterEach(() => {
      downloads.stop();
      vi.restoreAllMocks();
    });

    test('the import modal offers merge or replace, merge by default', async () => {
      await openImport();
      await upload(FULL_YAML, 'test.yaml');

      await expect
        .element(page.getByTestId('existing-contract-warning'))
        .toBeVisible();
      await expect.element(page.getByTestId('import-mode-merge')).toBeVisible();
      await expect
        .element(page.getByTestId('import-mode-replace'))
        .toBeVisible();
      await expect
        .element(page.getByCSS('input[type="radio"][value="merge"]'))
        .toBeChecked();
    });

    test('ODCS export asks the server for the YAML and downloads it', async () => {
      await openActions();
      await userEvent.click(page.getByTestId('export-odcs-contract-button'));
      await userEvent.click(
        page.getByTestId('odcs-export-modal').getByTestId('confirm-odcs-export')
      );

      await expect
        .poll(() => server.exports.map((e) => e.path))
        .toEqual([`/api/v1/dataContracts/${CONTRACT_ID}/odcs/yaml`]);
      await expect.poll(() => downloads.files).toHaveLength(1);

      expect(downloads.files[0]).toMatch(/\.yaml$/);
      await expect
        .element(page.getByText('ODCS Contract exported successfully'))
        .toBeVisible();
    });

    test('the OpenMetadata export is the stored contract as native YAML, without system fields', async () => {
      await openActions();
      await userEvent.click(page.getByTestId('export-contract-button'));

      await expect
        .poll(() => downloads.files)
        .toEqual(['Customer Analytics Full Contract.yaml']);

      const yaml = await exported[0].text();

      expect(yaml).toContain('name: Customer Analytics Full Contract');
      expect(yaml).toContain(
        'description: Comprehensive data contract for customer analytics.'
      );
      expect(yaml).toContain('sla:');
      expect(yaml).toContain('refreshFrequency:');
      expect(yaml).not.toContain('apiVersion');
      expect(yaml).not.toContain('kind: DataContract');
      expect(yaml).not.toContain('createdAt');
      expect(yaml).not.toContain('createdBy');
      // The ODCS export goes to the server; this one is built in the page.
      expect(server.exports).toEqual([]);
    });

    // The page side of playwright/e2e/Pages/ODCSExportVersions.spec.ts; that
    // the server writes each version is DataContractOdcsExportIT's
    // testODCSExportHonoursTheVersionAndFieldsParameters.
    describe('the ODCS export version', () => {
      // Written out, as the spec does, so a version dropped from the picker
      // fails here rather than leaving the list with it.
      const VERSIONS = [
        'v3.1.0',
        'v3.0.2',
        'v3.0.1',
        'v3.0.0',
        'v2.2.2',
        'v2.2.1',
      ];
      const exportModal = () => page.getByTestId('odcs-export-modal');
      const versionPicker = () =>
        exportModal().getByRole('button', { name: /Version/ });

      const openExport = async () => {
        await openActions();
        await userEvent.click(page.getByTestId('export-odcs-contract-button'));

        await expect.element(versionPicker()).toHaveTextContent('v3.1.0');
      };

      const pickVersion = async (version: string) => {
        await userEvent.click(versionPicker());
        await userEvent.click(
          page.getByRole('option', { name: version, exact: true })
        );

        await expect.element(versionPicker()).toHaveTextContent(version);
      };

      beforeEach(() => {
        // Answers with the version asked for, so the download shows the page
        // saved what the server sent.
        worker.use(
          http.get('/api/v1/dataContracts/:id/odcs/yaml', ({ request }) => {
            const url = new URL(request.url);
            server.exports.push({
              path: url.pathname,
              params: url.searchParams,
            });

            return HttpResponse.text(
              `apiVersion: ${url.searchParams.get('odcsVersion')}\n`
            );
          })
        );
      });

      test('v3.1.0 is exported by default', async () => {
        await openExport();
        await userEvent.click(exportModal().getByTestId('confirm-odcs-export'));

        await expect.poll(() => downloads.files).toHaveLength(1);

        expect(server.exports.map((e) => e.params.get('odcsVersion'))).toEqual([
          'v3.1.0',
        ]);
        expect(downloads.files[0]).toMatch(/\.odcs\.yaml$/);
        expect(await exported[0].text()).toBe('apiVersion: v3.1.0\n');
      });

      // v3.1.0 is the default, which openExport already checks is selected.
      test.each(VERSIONS.slice(1))(
        '%s can be picked, and Cancel closes without exporting',
        async (version) => {
          await openExport();
          await pickVersion(version);
          await userEvent.click(
            exportModal().getByRole('button', { name: 'Cancel', exact: true })
          );

          await expect.element(exportModal()).not.toBeInTheDocument();

          await networkIdle();

          expect(server.exports).toEqual([]);
        }
      );

      test.each(VERSIONS)(
        '%s is asked for and downloaded when picked',
        async (version) => {
          await openExport();
          await pickVersion(version);
          await userEvent.click(
            exportModal().getByTestId('confirm-odcs-export')
          );

          await expect.poll(() => downloads.files).toHaveLength(1);

          expect(
            server.exports.map((e) => e.params.get('odcsVersion'))
          ).toEqual([version]);
          expect(downloads.files[0]).toMatch(/\.odcs\.yaml$/);
          expect(await exported[0].text()).toBe(`apiVersion: ${version}\n`);
        }
      );
    });
  });
});
