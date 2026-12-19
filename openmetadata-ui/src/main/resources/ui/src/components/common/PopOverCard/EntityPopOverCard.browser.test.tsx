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
import {
  setOwnerHrefResolver,
  setOwnerRenderer,
} from '@openmetadata/ui-core-components';
import { http, HttpResponse } from 'msw';
import {
  afterAll,
  afterEach,
  beforeEach,
  describe,
  expect,
  test,
} from 'vitest';
import { page, userEvent } from 'vitest/browser';
import { EntityType } from '../../../enums/entity.enum';
import { worker } from '../../../test/browser/msw';
import { currentUrl, renderWithApp } from '../../../test/browser/renderWithApp';
import { scaled } from '../../../test/browser/timeouts';
import { renderOwnerPopover } from '../../../utils/ownerRenderUtils';
import { getOwnerHref } from '../../../utils/ownerUtils';
import EntityPopOverCard from './EntityPopOverCard';

const TABLE_FQN = 'sample_data.ecommerce_db.shopify.dim_address';
const COLUMN_FQN = `${TABLE_FQN}.zip`;

const TABLE = {
  id: '6a1f0c2e-4b0e-4c55-9a51-1f0a8c2f0001',
  name: 'dim_address',
  fullyQualifiedName: TABLE_FQN,
  description:
    'Cleaned address dimension with one row per customer shipping address.',
  columns: [],
  owners: [
    {
      id: '6a1f0c2e-4b0e-4c55-9a51-1f0a8c2f0002',
      type: 'user',
      name: 'aaron',
      displayName: 'Aaron Johnson',
    },
  ],
  tags: [
    {
      tagFQN: 'PII.Sensitive',
      name: 'Sensitive',
      source: 'Classification',
      labelType: 'Manual',
      state: 'Confirmed',
    },
  ],
  testSuite: {
    id: '6a1f0c2e-4b0e-4c55-9a51-1f0a8c2f0003',
    type: 'testSuite',
  },
};

interface Requests {
  incidentStatuses: string[];
  incidentTables: string[];
  tableFields: string[];
  summarySuites: string[];
  profiles: number;
}

/** Serves one table and its live facts, recording what the card asked for. */
const serveTable = ({
  table = TABLE,
  tableStatus = 200,
  profileStatus = 200,
  failed = 2,
  incidents = [],
}: {
  table?: typeof TABLE & { deleted?: boolean; updatedAt?: number };
  tableStatus?: number;
  profileStatus?: number;
  failed?: number;
  incidents?: Array<Record<string, unknown>>;
} = {}): Requests => {
  const requests: Requests = {
    incidentStatuses: [],
    incidentTables: [],
    tableFields: [],
    summarySuites: [],
    profiles: 0,
  };

  worker.use(
    http.get('/api/v1/tables/name/:fqn', ({ request }) => {
      requests.tableFields.push(
        new URL(request.url).searchParams.get('fields') ?? ''
      );

      return tableStatus === 200
        ? HttpResponse.json(table)
        : HttpResponse.json({ message: 'denied' }, { status: tableStatus });
    }),
    http.get('/api/v1/tables/:fqn/tableProfile/latest', () => {
      requests.profiles += 1;

      return profileStatus === 200
        ? HttpResponse.json({
            ...table,
            profile: {
              rowCount: 14200,
              columnCount: 12,
              timestamp: Date.now(),
            },
          })
        : HttpResponse.json({ message: 'failed' }, { status: profileStatus });
    }),
    http.get(
      '/api/v1/dataQuality/testCases/testCaseIncidentStatus/search/list',
      ({ request }) => {
        const params = new URL(request.url).searchParams;
        const status = params.get('testCaseResolutionStatusType');
        const matching = incidents.filter(
          (incident) => incident.testCaseResolutionStatusType === status
        );
        requests.incidentTables.push(params.get('originEntityFQN') ?? '');
        requests.incidentStatuses.push(status ?? '');

        return HttpResponse.json({
          data: matching,
          paging: { total: matching.length },
        });
      }
    ),
    http.get(
      '/api/v1/dataQuality/testSuites/executionSummary',
      ({ request }) => {
        requests.summarySuites.push(
          new URL(request.url).searchParams.get('testSuiteId') ?? ''
        );

        return HttpResponse.json({ total: 5, success: 5 - failed, failed });
      }
    )
  );

  return requests;
};

const renderCard = (entityType: string, fqn: string) =>
  renderWithApp(
    <EntityPopOverCard entityFQN={fqn} entityType={entityType}>
      <a href="#entity">{fqn}</a>
    </EntityPopOverCard>,
    { url: '/', path: '/' }
  );

const openByHover = async (fqn: string) => {
  await userEvent.hover(page.getByRole('link', { name: fqn }));

  await expect
    .element(page.getByTestId('context-card'), { timeout: scaled(5_000) })
    .toBeVisible();
};

describe('EntityPopOverCard', () => {
  // As the app's entry point does: owners link to their profiles and, outside
  // a card, open the user's own card.
  beforeEach(() => {
    setOwnerRenderer(renderOwnerPopover);
    setOwnerHrefResolver(getOwnerHref);
  });

  afterAll(() => {
    setOwnerRenderer(undefined);
    setOwnerHrefResolver(undefined);
  });

  afterEach(() => {
    document.documentElement.classList.remove('dark-mode');
  });

  test('a table card asks for its fields, then its test summary and latest profile', async () => {
    const requests = serveTable();
    renderCard(EntityType.TABLE, TABLE_FQN);
    await openByHover(TABLE_FQN);

    await expect
      .element(page.getByTestId('context-card-status'))
      .toHaveTextContent('Tests failing: 2');
    await expect
      .element(page.getByTestId('context-card-row-owners'))
      .toHaveTextContent('Aaron Johnson');
    await expect
      .element(page.getByTestId('context-card-pills'))
      .toHaveTextContent('Rows:14.2K');

    expect(requests.tableFields).toEqual(['owners,tags,domains,testSuite']);
    expect(requests.summarySuites).toEqual([TABLE.testSuite.id]);
    expect(requests.profiles).toBe(1);
  });

  test('links in the card take the pointer; everything else falls through to the card surface', async () => {
    serveTable();
    renderCard(EntityType.TABLE, TABLE_FQN);
    await openByHover(TABLE_FQN);

    const ownerLink = page
      .getByTestId('context-card-row-owners')
      .getByRole('link');
    const tagLink = page.getByRole('link', { name: 'PII.Sensitive' });

    await expect.element(ownerLink).toBeVisible();

    const card = page.getByTestId('context-card').element();
    const hitAt = (element: Element) => {
      const box = element.getBoundingClientRect();

      return document.elementFromPoint(
        box.x + box.width / 2,
        box.y + box.height / 2
      );
    };

    // Computed in the browser: the app's own Tailwind build generates the
    // card's pointer rule from the core bundle, which jsdom cannot check.
    expect(getComputedStyle(tagLink.element()).pointerEvents).toBe('auto');
    expect(ownerLink.element().contains(hitAt(ownerLink.element()))).toBe(true);
    expect(tagLink.element().contains(hitAt(tagLink.element()))).toBe(true);
    expect(hitAt(page.getByTestId('context-card-title').element())).toBe(card);
    expect(
      hitAt(page.getByTestId('context-card-row-label').first().element())
    ).toBe(card);
  });

  test('every chip, owner and the tier link to the page of what they name', async () => {
    serveTable({
      table: {
        ...TABLE,
        tags: [
          ...TABLE.tags,
          {
            tagFQN: 'Tier.Tier1',
            name: 'Tier1',
            source: 'Classification',
            labelType: 'Manual',
            state: 'Confirmed',
          },
        ],
      },
    });
    renderCard(EntityType.TABLE, TABLE_FQN);
    await openByHover(TABLE_FQN);

    await expect
      .element(page.getByRole('link', { name: 'Tier1' }))
      .toHaveAttribute('href', '/tag/Tier.Tier1');
    await expect
      .element(page.getByRole('link', { name: 'PII.Sensitive' }))
      .toHaveAttribute('href', '/tag/PII.Sensitive');
    await expect
      .element(page.getByTestId('context-card-row-owners').getByRole('link'))
      .toHaveAttribute('href', '/users/aaron');
  });

  test("an owner in the card is not wrapped in the user's own card", async () => {
    const wrapped: string[] = [];
    setOwnerRenderer((owner, chip) => {
      wrapped.push(owner.name ?? '');

      return renderOwnerPopover(owner, chip);
    });
    serveTable();
    renderCard(EntityType.TABLE, TABLE_FQN);
    await openByHover(TABLE_FQN);

    await expect
      .element(page.getByTestId('context-card-row-owners').getByRole('link'))
      .toHaveAttribute('href', '/users/aaron');

    // The owner renders without the app's user hover card, so no second card
    // can open over this one.
    expect(wrapped).toEqual([]);
  });

  test('a tag chip in the card opens its tag page and the card closes', async () => {
    serveTable();
    // Mounted on every route, so the card must close by itself, not by its
    // trigger leaving the page.
    renderWithApp(
      <EntityPopOverCard entityFQN={TABLE_FQN} entityType={EntityType.TABLE}>
        <a href="#entity">{TABLE_FQN}</a>
      </EntityPopOverCard>,
      { url: '/', path: '*' }
    );
    await openByHover(TABLE_FQN);

    await userEvent.click(page.getByRole('link', { name: 'PII.Sensitive' }));

    await expect.poll(currentUrl).toBe('/tag/PII.Sensitive');
    await expect
      .element(page.getByTestId('context-card'))
      .not.toBeInTheDocument();
  });

  test("Tab from the trigger walks the card's links, with a visible focus ring, then leaves the card", async () => {
    serveTable();
    renderWithApp(
      <>
        <EntityPopOverCard entityFQN={TABLE_FQN} entityType={EntityType.TABLE}>
          <a href="#entity">{TABLE_FQN}</a>
        </EntityPopOverCard>
        <button type="button">After</button>
      </>,
      { url: '/', path: '/' }
    );

    // An earlier test may leave the pointer where the trigger now is, which
    // would hold the card open once focus leaves it.
    await userEvent.hover(page.getByRole('button', { name: 'After' }));
    await userEvent.tab();

    await expect
      .element(page.getByTestId('context-card'), { timeout: scaled(5_000) })
      .toBeVisible();

    const ownerLink = page
      .getByTestId('context-card-row-owners')
      .getByRole('link');

    await expect.element(ownerLink).toBeVisible();

    await userEvent.tab();

    await expect.element(ownerLink).toHaveFocus();

    await userEvent.tab();
    const tagLink = page.getByRole('link', { name: 'PII.Sensitive' });

    await expect.element(tagLink).toHaveFocus();

    // The tag tint drops the outline for its border; keyboard focus brings
    // the focus ring back.
    const { outlineStyle, outlineWidth } = getComputedStyle(tagLink.element());

    expect(outlineStyle).toBe('solid');
    expect(outlineWidth).toBe('2px');

    await userEvent.tab({ shift: true });

    await expect.element(ownerLink).toHaveFocus();

    await userEvent.tab();
    await userEvent.tab();

    await expect
      .element(page.getByRole('button', { name: 'After' }))
      .toHaveFocus();
    await expect
      .element(page.getByTestId('context-card'), { timeout: scaled(5_000) })
      .not.toBeInTheDocument();
  });

  test('Escape from a link in the card closes it and returns focus to the trigger', async () => {
    serveTable();
    renderCard(EntityType.TABLE, TABLE_FQN);

    await userEvent.tab();
    const ownerLink = page
      .getByTestId('context-card-row-owners')
      .getByRole('link');

    await expect.element(ownerLink, { timeout: scaled(5_000) }).toBeVisible();

    await userEvent.tab();

    await expect.element(ownerLink).toHaveFocus();

    await userEvent.keyboard('{Escape}');

    await expect
      .element(page.getByTestId('context-card'))
      .not.toBeInTheDocument();
    await expect
      .element(page.getByRole('link', { name: TABLE_FQN }))
      .toHaveFocus();
  });

  test('View more takes the pointer and opens the entity page', async () => {
    serveTable({
      table: {
        ...TABLE,
        description: `${TABLE.description} `.repeat(6),
      },
    });
    renderCard(EntityType.TABLE, TABLE_FQN);
    await openByHover(TABLE_FQN);

    const viewMore = page.getByTestId('context-card-view-more');

    await expect.element(viewMore).toBeVisible();

    // The card turns the pointer off for its content; its own controls must
    // turn it back on, or this point falls through to the card surface.
    const box = viewMore.element().getBoundingClientRect();

    expect(
      viewMore
        .element()
        .contains(
          document.elementFromPoint(
            box.x + box.width / 2,
            box.y + box.height / 2
          )
        )
    ).toBe(true);

    await userEvent.click(viewMore);

    await expect
      .poll(currentUrl)
      .toContain('/table/sample_data.ecommerce_db.shopify.dim_address');
  });

  test('shows the tier as a pill, not a tag, and an open incident in a strip below the card', async () => {
    const requests = serveTable({
      table: {
        ...TABLE,
        tags: [
          ...TABLE.tags,
          {
            tagFQN: 'Tier.Tier1',
            name: 'Tier1',
            source: 'Classification',
            labelType: 'Manual',
            state: 'Confirmed',
          },
        ],
      },
      incidents: [
        {
          stateId: '6a1f0c2e-4b0e-4c55-9a51-1f0a8c2f0010',
          testCaseResolutionStatusType: 'Resolved',
          severity: 'Severity1',
          timestamp: 2,
        },
        {
          stateId: '6a1f0c2e-4b0e-4c55-9a51-1f0a8c2f0011',
          testCaseResolutionStatusType: 'Assigned',
          severity: 'Severity3',
          timestamp: 1,
          testCaseResolutionStatusDetails: {
            assignee: {
              id: '6a1f0c2e-4b0e-4c55-9a51-1f0a8c2f0002',
              type: 'user',
              name: 'aaron',
              displayName: 'Aaron Johnson',
            },
          },
        },
      ],
    });
    renderCard(EntityType.TABLE, TABLE_FQN);
    await openByHover(TABLE_FQN);

    await expect
      .element(page.getByTestId('context-card-pills'))
      .toHaveTextContent('Tier:Tier1');
    await expect
      .element(page.getByTestId('context-card-row-tags'))
      .not.toHaveTextContent('Tier');
    await expect
      .element(page.getByTestId('context-card-strip'))
      .toHaveTextContent('Incident · Assigned · Severity 3 · Aaron Johnson');

    const frame = page.getByTestId('context-card-frame').element();

    // The strip sits on the tinted frame below the card, not inside it.
    expect(
      page
        .getByTestId('context-card')
        .element()
        .contains(page.getByTestId('context-card-strip').element())
    ).toBe(false);
    expect(getComputedStyle(frame).backgroundColor).not.toBe(
      'rgba(0, 0, 0, 0)'
    );
    // Open statuses only: the resolved incident is never requested.
    expect(requests.incidentStatuses).toEqual(['New', 'Ack', 'Assigned']);
    expect(new Set(requests.incidentTables)).toEqual(new Set([TABLE_FQN]));
  });

  test('a live fact that fails shows --, never 0, and the rest of the card stays', async () => {
    serveTable({ profileStatus: 500 });
    renderCard(EntityType.TABLE, TABLE_FQN);
    await openByHover(TABLE_FQN);

    await expect
      .poll(() =>
        page
          .getByTestId('context-card-pill-value')
          .elements()
          .map((value) => value.firstChild?.textContent)
      )
      .toEqual(['--', '--', '--']);
    await expect
      .element(page.getByTestId('context-card-pills'))
      .toHaveTextContent('This value could not be loaded');
    await expect
      .element(page.getByTestId('context-card-status'))
      .toHaveTextContent('Tests failing: 2');
  });

  test('a 403 shows the name, type and path with the no-access message', async () => {
    serveTable({ tableStatus: 403 });
    renderCard(EntityType.TABLE, TABLE_FQN);
    await openByHover(TABLE_FQN);

    await expect
      .element(page.getByTestId('context-card-no-access'))
      .toHaveTextContent("You don't have access to this asset");
    await expect
      .element(page.getByTestId('context-card-title'))
      .toHaveTextContent('dim_address');
    await expect
      .element(page.getByRole('img', { name: 'Table' }))
      .toBeVisible();
    await expect
      .element(page.getByTestId('context-card-pills'))
      .not.toBeInTheDocument();
  });

  test('a deleted table shows Deleted, over its failing tests', async () => {
    serveTable({
      table: {
        ...TABLE,
        deleted: true,
        updatedAt: Date.now() - 3 * 86_400_000,
      },
    });
    renderCard(EntityType.TABLE, TABLE_FQN);
    await openByHover(TABLE_FQN);

    await expect
      .element(page.getByTestId('context-card-status'))
      .toHaveTextContent('Deleted');
    await expect
      .element(page.getByTestId('context-card-status-dot'))
      .toHaveAttribute('data-status', 'deleted');
    // It names its owner and tags, but sends no one to them.
    await expect
      .element(page.getByTestId('context-card-row-tags'))
      .toHaveTextContent('PII.Sensitive');
    await expect
      .element(page.getByTestId('context-card-row-owners'))
      .toHaveTextContent('Aaron Johnson');
    expect(
      page.getByTestId('context-card').element().querySelectorAll('a[href]')
    ).toHaveLength(0);
  });

  test('a column card asks the column endpoint for tags and profile', async () => {
    const fields: string[] = [];
    worker.use(
      http.get('/api/v1/columns/name/:fqn', ({ request }) => {
        fields.push(new URL(request.url).searchParams.get('fields') ?? '');

        return HttpResponse.json({
          name: 'zip',
          fullyQualifiedName: COLUMN_FQN,
          dataType: 'VARCHAR',
          dataTypeDisplay: 'varchar(10)',
          constraint: 'NOT_NULL',
          profile: {
            name: 'zip',
            timestamp: 1,
            nullProportion: 0.004,
            distinctCount: 8214,
          },
        });
      })
    );
    renderCard(EntityType.TABLE_COLUMN, COLUMN_FQN);
    await openByHover(COLUMN_FQN);

    await expect
      .element(page.getByTestId('context-card-visual'))
      .toHaveTextContent('varchar(10)');
    await expect
      .element(page.getByTestId('context-card-pills'))
      .toHaveTextContent('Null:0.4%');

    expect(fields).toEqual(['tags,profile']);
  });

  test("a column's View more opens its table's schema tab", async () => {
    worker.use(
      http.get('/api/v1/columns/name/:fqn', () =>
        HttpResponse.json({
          name: 'zip',
          fullyQualifiedName: COLUMN_FQN,
          dataType: 'VARCHAR',
          description: 'The postal code of the shipping address. '.repeat(8),
        })
      )
    );
    renderCard(EntityType.TABLE_COLUMN, COLUMN_FQN);
    await openByHover(COLUMN_FQN);

    const viewMore = page.getByTestId('context-card-view-more');

    await expect.element(viewMore).toBeVisible();

    await userEvent.click(viewMore);

    await expect.poll(currentUrl).toBe(`/table/${TABLE_FQN}/schema`);
  });

  test('a type with no config renders the minimal card, never a blank one', async () => {
    worker.use(
      http.get('/api/v1/tags/name/:fqn', () =>
        HttpResponse.json({
          id: '6a1f0c2e-4b0e-4c55-9a51-1f0a8c2f0004',
          name: 'Tier1',
          fullyQualifiedName: 'Tier.Tier1',
          description: 'Critical data.',
        })
      )
    );
    renderCard(EntityType.TAG, 'Tier.Tier1');
    await openByHover('Tier.Tier1');

    await expect
      .element(page.getByTestId('context-card-title'))
      .toHaveTextContent('Tier1');
    await expect
      .element(page.getByTestId('context-card-description'))
      .toHaveTextContent('Critical data.');
    await expect
      .element(page.getByTestId('context-card'))
      .toHaveAttribute('data-family', 'governance');
  });

  test('keyboard focus opens the card and Escape closes it', async () => {
    serveTable();
    renderCard(EntityType.TABLE, TABLE_FQN);

    await userEvent.tab();

    await expect
      .element(page.getByRole('link', { name: TABLE_FQN }))
      .toHaveFocus();
    await expect
      .element(page.getByTestId('context-card'), { timeout: scaled(5_000) })
      .toBeVisible();

    await userEvent.keyboard('{Escape}');

    await expect
      .element(page.getByTestId('context-card'))
      .not.toBeInTheDocument();
  });

  test.each(['light', 'dark'])(
    'the data family wash renders in %s mode',
    async (theme) => {
      if (theme === 'dark') {
        document.documentElement.classList.add('dark-mode');
      }
      serveTable();
      renderCard(EntityType.TABLE, TABLE_FQN);
      await openByHover(TABLE_FQN);

      const card = page.getByTestId('context-card').element();

      // An unresolved colour variable silently drops the gradient; it must reach the browser.
      expect(getComputedStyle(card).backgroundImage).toMatch(
        /^linear-gradient/
      );
    }
  );
});
