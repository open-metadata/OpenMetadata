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
import { ToastProvider } from '@openmetadata/ui-core-components';
import { ReactNode, useEffect } from 'react';
import { Socket } from 'socket.io-client';
import { expect } from 'vitest';
import { Locator, page, userEvent } from 'vitest/browser';
import {
  EntityExportModalProvider,
  useEntityExportModalProvider,
} from '../../../components/Entity/EntityExportModalProvider/EntityExportModalProvider.component';
import { SOCKET_EVENTS } from '../../../constants/constants';
import { WebSocketContext } from '../../../context/WebSocketProvider/WebSocketProvider';
import { CustomProperty } from '../../../generated/type/customProperty';
import { setValue } from '../custom-properties/customPropertyEditors';
import {
  header as entityHeader,
  mountEntityPage,
  PageConfig,
  setSelected,
  USERS,
  usersPanel,
} from '../entity-matrix/entityMatrix';
import {
  CsvImportServer,
  FakePushSocket,
  ImportRequest,
  PushSocket,
  RECURSIVE_HEADER,
  RowDetail,
  serveCsvImport,
} from '../fixtures/csvImport';
import { customProperty, SPEC_CONFIG } from '../fixtures/customProperties';
import { DOMAINS } from '../fixtures/domains';
import { GLOSSARY_TERMS } from '../fixtures/glossary';
import { ADMIN } from '../fixtures/personas';
import { CERTIFICATIONS, PERSONAL_DATA_PERSONAL } from '../fixtures/tags';
import { currentUrl } from '../renderWithApp';
import { scaled } from '../timeouts';

type User = (typeof USERS)[number];
type Term = (typeof GLOSSARY_TERMS)[number];
type Domain = (typeof DOMAINS)[number];

/**
 * NavBar hands each export job frame to the export provider; renderApp mounts
 * no NavBar, so this does it in its place.
 */
const CsvExportRelay = ({ socket }: { socket: PushSocket }) => {
  const { onUpdateCSVExportJob } = useEntityExportModalProvider();

  useEffect(() => {
    const relay = (frame: string) => onUpdateCSVExportJob(JSON.parse(frame));
    socket.on(SOCKET_EVENTS.CSV_EXPORT_CHANNEL, relay);

    return () => socket.off(SOCKET_EVENTS.CSV_EXPORT_CHANNEL, relay);
  }, [onUpdateCSVExportJob, socket]);

  return null;
};

/**
 * What the signed-in app puts around a page that exports or imports CSV: the
 * push socket, the export provider (with its NavBar relay) and the toast host.
 */
export const withCsvJobs = (socket: FakePushSocket) => {
  const context = { socket: socket as unknown as Socket };

  return (app: ReactNode) => (
    <WebSocketContext.Provider value={context}>
      <EntityExportModalProvider>
        <CsvExportRelay socket={socket} />
        <ToastProvider />
        {app}
      </EntityExportModalProvider>
    </WebSocketContext.Provider>
  );
};

/**
 * Serves `config`'s page and the import API, opens the page as an admin and
 * goes Manage > Import. The import page gets the app's real toast host and the
 * push socket its job results arrive on.
 */
export const openImport = async (
  config: PageConfig,
  header: string[],
  detail: RowDetail
): Promise<CsvImportServer> => {
  const csv = serveCsvImport(header, detail);
  await mountEntityPage(config, ADMIN, {
    wrap: (app) => (
      <WebSocketContext.Provider
        value={{ socket: csv.socket as unknown as Socket }}>
        <ToastProvider />
        {app}
      </WebSocketContext.Provider>
    ),
  });
  await userEvent.click(page.getByTestId('manage-button'));
  await userEvent.click(page.getByTestId('import-button-title'));

  return csv;
};

/**
 * Uploads `content` as a CSV file and starts the preview: the page sends it
 * as a dry run and, once the job is done, shows it in the editable grid.
 */
export const uploadAndPreview = async (content: string) => {
  await userEvent.upload(
    page.getByTestId('upload-file-input'),
    new File([content], 'export.csv', { type: 'text/csv' })
  );
  await userEvent.click(page.getByRole('button', { name: 'Next: Preview' }));

  await expect
    .element(page.getByTestId('add-row-btn'), { timeout: scaled(30_000) })
    .toBeVisible();
  await expect.element(page.getByRole('row').first()).toBeVisible();
  await expect
    .element(page.getByRole('button', { name: 'Next', exact: true }))
    .toBeVisible();
  await expect
    .element(page.getByRole('button', { name: 'Previous', exact: true }))
    .toBeVisible();
};

const gridRows = () => page.getByCSS('.rdg-row');

/** The first-column cell of grid row `row`: the name, a plain text cell. */
const firstCell = (row: number) =>
  page.getByTestId(`rdg-row-${row}`).getByCSS('.rdg-cell[aria-colindex="1"]');

/** Scrolls the grid back to its first column and waits for it to render. */
const scrollToFirstColumn = async () => {
  page.getByRole('grid').element().scrollLeft = 0;

  await expect
    .element(page.getByCSS('.rdg-header-row .rdg-cell[aria-colindex="1"]'))
    .toBeInTheDocument();
};

/**
 * Adds an empty row; returns its index. The page then clicks the new row's
 * first rendered cell, so the grid is scrolled to the name column first, as
 * the spec does: scrolled right, that click would open a picker instead.
 */
export const addRow = async () => {
  const row = gridRows().elements().length;
  await scrollToFirstColumn();
  await userEvent.click(page.getByTestId('add-row-btn'));

  await expect.element(firstCell(row)).toHaveAttribute('aria-selected', 'true');

  return row;
};

/** The grid cell react-data-grid has selected. */
export const activeCell = () =>
  page.getByCSS('.rdg-cell[aria-selected="true"]');

/**
 * Selects the cell of `column` in grid row `row`. The grid renders only the
 * columns in view, so it is scrolled back to its first column, whose plain
 * text cell is clicked (a picker cell would open), and the cell is reached
 * with the arrow keys as a user would, each press confirmed.
 */
export const selectCell = async (
  header: string[],
  row: number,
  column: string
) => {
  const grid = page.getByRole('grid').element();
  // The grid scrolls the selected cell into view, and the browser reports that
  // scroll a frame later. A picker opened before the report lands sees it and
  // closes (react-aria closes a popover when its trigger's container scrolls),
  // so the cell counts as selected only once every scroll has been reported.
  const position = () => `${grid.scrollLeft},${grid.scrollTop}`;
  let reported = position();
  const onScroll = () => {
    reported = position();
  };
  grid.addEventListener('scroll', onScroll);
  try {
    await scrollToFirstColumn();
    const first = firstCell(row);
    await userEvent.click(first);

    await expect.element(first).toHaveAttribute('aria-selected', 'true');

    for (let index = 1; index <= header.indexOf(column); index++) {
      await userEvent.keyboard('{ArrowRight}');

      await expect
        .element(activeCell())
        .toHaveAttribute('aria-colindex', String(index + 1));
    }

    await expect.poll(() => reported).toBe(position());
  } finally {
    grid.removeEventListener('scroll', onScroll);
  }
};

/** Opens the selected cell's editor, as Enter does for a user. */
const openEditor = () => userEvent.keyboard('{Enter}');

const typeText = async (text: string) => {
  await openEditor();
  const box = page.getByCSS('.rdg-editor-container').getByRole('textbox');
  await userEvent.fill(box, text);
  await userEvent.keyboard('{Enter}');

  await expect.element(box).not.toBeInTheDocument();
};

const writeDescription = async (text: string) => {
  await openEditor();
  const modal = page.getByTestId('markdown-editor');
  await userEvent.fill(
    modal.getByCSS('.om-block-editor[contenteditable="true"]'),
    text
  );
  await userEvent.click(modal.getByTestId('save'));

  await expect.element(modal).not.toBeInTheDocument();
};

/**
 * Fills `search` with `term` and waits until the debounced search has
 * replaced the list with just `hits`, so the next click cannot land on a list
 * about to be swapped out.
 */
const searchUntilOnly = async (
  search: Locator,
  term: string,
  options: () => Locator,
  hits: string[] = [term]
) => {
  await userEvent.fill(search, term);

  await expect
    .poll(() =>
      options()
        .elements()
        .map((option) => option.textContent)
    )
    .toEqual(hits.map((hit) => expect.stringContaining(hit)));
};

const pickOwners = async (users: User[]) => {
  await openEditor();
  await userEvent.click(
    page.getByTestId('select-owner-tabs').getByRole('tab', { name: 'Users' })
  );
  const panel = usersPanel();
  for (const user of users) {
    await searchUntilOnly(
      page.getByTestId('owner-select-users-search-bar'),
      user.displayName,
      () => panel.getByTestId('owner-option')
    );
    await userEvent.click(panel.getByTestId('owner-option'));
  }
  await userEvent.click(panel.getByTestId('selectable-list-update-btn'));

  await expect.element(panel).not.toBeInTheDocument();
};

/**
 * Selects `fqn` in the tag or glossary term picker the selected cell opens
 * (`testId` is the picker's), then closes it: each toggle is on the row.
 */
const pickInTree = async (
  testId: string,
  term: string,
  fqn: string,
  hits?: string[]
) => {
  await openEditor();
  const popover = page.getByTestId(`${testId}-popover`);
  await searchUntilOnly(
    popover.getByRole('textbox'),
    term,
    () => popover.getByCSS('[data-testid^="tree-node-"]'),
    hits
  );
  await setSelected(popover.getByTestId(`tree-node-${fqn}`), true);
  await userEvent.keyboard('{Escape}');

  await expect.element(popover).not.toBeInTheDocument();
};

/** Picks `fqn` from the tier or certification menu the selected cell opens. */
const pickFromMenu = async (fqn: string) => {
  await openEditor();
  const option = page.getByTestId('drop-down-menu').getByTestId(fqn);
  await userEvent.click(option);

  await expect.element(option).not.toBeInTheDocument();
};

const pickDomain = async (domain: Domain) => {
  await openEditor();
  const search = page.getByTestId('domain-selectable-tree-search');
  await searchUntilOnly(
    search,
    domain.name,
    () => page.getByCSS('[data-testid^="tree-node-"]'),
    [domain.displayName ?? domain.name]
  );
  await setSelected(
    page.getByTestId(`tree-node-${domain.fullyQualifiedName}`),
    true
  );
  await userEvent.click(page.getByTestId('update-btn'));

  await expect.element(search).not.toBeInTheDocument();
};

const pickEntityType = async (label: string) => {
  await openEditor();
  await userEvent.click(page.getByRole('option', { name: label, exact: true }));

  await expect
    .element(page.getByTestId('entity-type-select'))
    .not.toBeInTheDocument();
};

const writeCode = async (sql: string) => {
  await openEditor();
  const modal = page.getByTestId('schema-modal');
  await userEvent.fill(
    modal.getByTestId('code-mirror-container').getByRole('textbox'),
    sql
  );
  await userEvent.click(modal.getByTestId('save'));

  await expect.element(modal).not.toBeInTheDocument();
};

const setCustomProperties = async (values: [CustomProperty, string][]) => {
  await openEditor();
  const modal = page.getByTestId('custom-property-editor');
  for (const [property, input] of values) {
    await setValue(
      modal
        .getByTestId('custom-properties-widget')
        .getByTestId(`custom-property-${property.name}-row`),
      property,
      input
    );
  }
  await userEvent.click(modal.getByTestId('save'));

  await expect.element(modal).not.toBeInTheDocument();
};

/** One cell edit: what the user does in the cell, and what the CSV then holds. */
export interface Edit {
  apply: () => Promise<void>;
  csv: string;
}

/** A row's edits, by CSV column. */
export type RowEdits = Record<string, Edit>;

/** The edits a user makes in grid cells, one per editor. */
export const edit = {
  text: (value: string): Edit => ({ apply: () => typeText(value), csv: value }),
  /** The block editor saves a line as a paragraph. */
  description: (value: string): Edit => ({
    apply: () => writeDescription(value),
    csv: `<p>${value}</p>`,
  }),
  owners: (users: User[]): Edit => ({
    apply: () => pickOwners(users),
    csv: users.map((user) => `user:${user.name}`).join(';'),
  }),
  tag: (fqn: string): Edit => ({
    apply: () => pickInTree('csv-tags-picker', fqn.split('.')[1], fqn),
    csv: fqn,
  }),
  /** The search keeps the term's glossary in the tree, above the term. */
  glossaryTerm: (term: Term): Edit => ({
    apply: () =>
      pickInTree(
        'csv-glossary-terms-picker',
        term.displayName ?? '',
        term.fullyQualifiedName ?? '',
        [term.glossary.displayName ?? '', term.displayName ?? '']
      ),
    csv: term.fullyQualifiedName ?? '',
  }),
  /** A tier or certification, picked from its menu. */
  menu: (fqn: string): Edit => ({ apply: () => pickFromMenu(fqn), csv: fqn }),
  /** The picker writes the domain's FQN quoted. */
  domain: (domain: Domain): Edit => ({
    apply: () => pickDomain(domain),
    csv: `"${domain.fullyQualifiedName}"`,
  }),
  entityType: (entityType: string, option: string): Edit => ({
    apply: () => pickEntityType(option),
    csv: entityType,
  }),
  code: (sql: string): Edit => ({ apply: () => writeCode(sql), csv: sql }),
  properties: (values: [CustomProperty, string][], csv: string): Edit => ({
    apply: () => setCustomProperties(values),
    csv,
  }),
};

/** Makes each edit in `row`, column by column in grid order. */
export const fillRow = async (
  header: string[],
  row: number,
  edits: RowEdits
) => {
  for (const column of header.filter((name) => name in edits)) {
    await selectCell(header, row, column);
    await edits[column].apply();
  }
};

/** The CSV record a row holds after `edits` over its `before` values. */
export const rowAfter = (
  header: string[],
  edits: RowEdits,
  before: string[] = []
) =>
  header.map((column, index) =>
    column in edits ? edits[column].csv : before[index] ?? ''
  );

/**
 * The edits fillRowDetails makes in a recursive import row: every field, in
 * the spec's values.
 */
export const entityRow = ({
  name,
  label,
  entityType,
  option = label,
  fullyQualifiedName,
  domain = DOMAINS[0],
  withRetention = true,
}: {
  name: string;
  /** Names the display name and description. */
  label: string;
  entityType: string;
  /** The entity type option picked; `label` by default. */
  option?: string;
  fullyQualifiedName: string;
  domain?: Domain;
  withRetention?: boolean;
}): RowEdits => ({
  'name*': edit.text(name),
  displayName: edit.text(`Playwright,${label}`),
  description: edit.description(`Playwright ${label} description, in brief.`),
  owner: edit.owners([USERS[0], USERS[1]]),
  tags: edit.tag(PERSONAL_DATA_PERSONAL.fullyQualifiedName ?? ''),
  glossaryTerms: edit.glossaryTerm(GLOSSARY_TERMS[0]),
  tiers: edit.menu('Tier.Tier1'),
  certification: edit.menu(CERTIFICATIONS[2].fullyQualifiedName ?? ''),
  ...(withRetention
    ? {
        retentionPeriod: edit.text('1 year'),
        sourceUrl: edit.text('www.xy,z.com'),
      }
    : {}),
  domains: edit.domain(domain),
  'entityType*': edit.entityType(entityType, option),
  fullyQualifiedName: edit.text(fullyQualifiedName),
});

/** The edits fillRecursiveColumnDetails makes in a column row. */
export const columnRow = (
  name: string,
  fullyQualifiedName: string
): RowEdits => ({
  'name*': edit.text(name),
  displayName: edit.text('Playwright,Table column'),
  description: edit.description('Playwright Table column description.'),
  tags: edit.tag(PERSONAL_DATA_PERSONAL.fullyQualifiedName ?? ''),
  glossaryTerms: edit.glossaryTerm(GLOSSARY_TERMS[0]),
  'entityType*': edit.entityType('column', 'Column'),
  fullyQualifiedName: edit.text(fullyQualifiedName),
  'column.dataTypeDisplay': edit.text(
    'struct<a:int,b:string,c:array<string>,d:struct<abc:int>>'
  ),
  'column.dataType': edit.text('STRUCT'),
  'column.arrayDataType': edit.text('INT'),
  'column.dataLength': edit.text('10'),
});

const button = (name: string) =>
  page.getByRole('button', { name, exact: true });

/**
 * Next on an edited grid: the page sends the grid as a dry run and, once the
 * job is done, shows the result with the Update button. Returns the request it
 * sent. An unedited grid reuses the upload's dry run: see continueWithPreview.
 */
export const previewChanges = async (
  csv: CsvImportServer
): Promise<ImportRequest> => {
  const sent = csv.requests.length;
  await userEvent.click(button('Next'));

  await expect.element(button('Update')).toBeVisible();
  expect(csv.requests).toHaveLength(sent + 1);

  return csv.requests[sent];
};

/**
 * Next on a grid nobody edited: the preview already validated exactly these rows, so the page moves
 * on with that dry run's result, sends no other, and shows the Update button.
 */
export const continueWithPreview = async (csv: CsvImportServer) => {
  const sent = csv.requests.length;
  await userEvent.click(button('Next'));

  await expect.element(button('Update')).toBeVisible();
  expect(csv.requests).toHaveLength(sent);
};

/** The result step: the counts, then each row's detail, in order. */
export const expectResult = async (details: string[]) => {
  const count = String(details.length);
  await expect
    .element(page.getByTestId('processed-row'))
    .toHaveTextContent(count);
  await expect.element(page.getByTestId('passed-row')).toHaveTextContent(count);
  await expect.element(page.getByTestId('failed-row')).toHaveTextContent('0');

  await expect
    .poll(() =>
      page
        .getByCSS('.rdg-cell-details')
        .elements()
        .map((cell) => cell.textContent)
    )
    .toEqual(details);
};

/**
 * Update: the page sends the same CSV for real and, once the job is done,
 * says so and goes back to the entity's page. Returns the request it sent.
 */
export const applyChanges = async (
  csv: CsvImportServer,
  config: PageConfig,
  toast: string
): Promise<ImportRequest> => {
  const sent = csv.requests.length;
  const notification = page.getByText(toast);

  // A second import can show the same message; observe only its new notification.
  await expect.element(notification).not.toBeInTheDocument();
  // The toast can expire before Playwright returns from the click on a busy runner.
  await Promise.all([
    expect.element(notification).toBeVisible(),
    userEvent.click(button('Update')),
  ]);
  // The page may add its own query (e.g. a service's showDeletedTables).
  await expect
    .poll(() => currentUrl().split('?')[0])
    .toBe(config.url.split('?')[0]);
  await expect.element(entityHeader()).toBeVisible();
  expect(csv.requests).toHaveLength(sent + 1);

  return csv.requests[sent];
};

/** The custom properties the spec adds to the imported entity type, one per editor kind. */
export const CUSTOM_PROPERTIES = [
  customProperty('string', 'pw_string'),
  customProperty('markdown', 'pw_markdown'),
  customProperty('sqlQuery', 'pw_sql'),
  customProperty('table-cp', 'pw_table', SPEC_CONFIG['table-cp']),
];

/** Sets every custom property; the CSV holds them as `name:value` pairs. */
export const customPropertiesEdit = edit.properties(
  [
    [CUSTOM_PROPERTIES[0], 'string value'],
    [CUSTOM_PROPERTIES[1], 'Bold statement'],
    [CUSTOM_PROPERTIES[2], 'Select * from table'],
    [CUSTOM_PROPERTIES[3], 'column1,column2'],
  ],
  'pw_string:string value;pw_markdown:<p>Bold statement</p>;pw_sql:Select * from table;"pw_table:column1,column2"'
);

const DATABASE_FQN = 'pw_database_service.pw_database';

const exportRow = (cells: Record<string, string>) =>
  RECURSIVE_HEADER.map((column) => cells[column] ?? '');

const exportedColumn = (name: string) =>
  exportRow({
    'name*': name,
    'entityType*': 'column',
    fullyQualifiedName: `${DATABASE_FQN}.pw_schema.pw_table.${name}`,
    'column.dataTypeDisplay': 'int',
    'column.dataType': 'INT',
  });

/**
 * What a database with one schema, one table and six columns exports
 * recursively, as the spec's DatabaseClass does: eight rows.
 */
export const DATABASE_EXPORT = [
  exportRow({
    'name*': 'pw_schema',
    'entityType*': 'databaseSchema',
    fullyQualifiedName: `${DATABASE_FQN}.pw_schema`,
  }),
  exportRow({
    'name*': 'pw_table',
    description: 'Orders, by day',
    'entityType*': 'table',
    fullyQualifiedName: `${DATABASE_FQN}.pw_schema.pw_table`,
  }),
  ...['id', 'customer', 'status', 'total', 'placed_at', 'shipped_at'].map(
    exportedColumn
  ),
];
