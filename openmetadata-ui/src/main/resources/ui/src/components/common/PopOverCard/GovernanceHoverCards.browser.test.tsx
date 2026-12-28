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
import { http, HttpResponse, JsonBodyType } from 'msw';
import { describe, expect, test } from 'vitest';
import { page, userEvent } from 'vitest/browser';
import { EntityType } from '../../../enums/entity.enum';
import { worker } from '../../../test/browser/msw';
import { renderWithApp } from '../../../test/browser/renderWithApp';
import { scaled } from '../../../test/browser/timeouts';
import EntityPopOverCard from './EntityPopOverCard';

const DAY = 24 * 60 * 60 * 1000;
const ID = '7b2f0c2e-4b0e-4c55-9a51-1f0a8c2f0000';
const person = (suffix: string, name: string, displayName: string) => ({
  id: `7b2f0c2e-4b0e-4c55-9a51-1f0a8c2f0${suffix}`,
  type: 'user',
  name,
  displayName,
});
const LAURA = person('101', 'laura', 'Laura Grace');
const ADAM = person('102', 'adam', 'Adam Matthews');
const ANALYTICS = {
  ...person('103', 'analytics', 'Analytics Team'),
  type: 'team',
};
const SALES = {
  id: '7b2f0c2e-4b0e-4c55-9a51-1f0a8c2f0104',
  type: 'domain',
  name: 'Sales',
  fullyQualifiedName: 'Sales',
};
const relativeDays = (days: number) =>
  new Intl.RelativeTimeFormat(undefined, {
    numeric: 'auto',
    style: 'short',
  }).format(days, 'day');

/** Serves JSON on a route and records each request's query string. */
const serve = (route: string, body: JsonBodyType, status = 200) => {
  const requests: URLSearchParams[] = [];

  worker.use(
    http.get(route, ({ request }) => {
      requests.push(new URL(request.url).searchParams);

      return HttpResponse.json(body, { status });
    })
  );

  return requests;
};

const serveAssetCount = (total: number, status = 200) =>
  serve(
    '/api/v1/search/query',
    { hits: { total: { value: total }, hits: [] } },
    status
  );

/** Answers each search with the count for its index. */
const serveCountsByIndex = (totals: Record<string, number>) => {
  const requests: URLSearchParams[] = [];

  worker.use(
    http.get('/api/v1/search/query', ({ request }) => {
      const params = new URL(request.url).searchParams;
      requests.push(params);

      return HttpResponse.json({
        hits: { total: { value: totals[params.get('index') ?? ''] }, hits: [] },
      });
    })
  );

  return requests;
};

const openCard = async (type: string, fqn: string) => {
  renderWithApp(
    <EntityPopOverCard entityFQN={fqn} entityType={type}>
      <a href="#entity">{fqn}</a>
    </EntityPopOverCard>,
    { url: '/', path: '/' }
  );
  await userEvent.hover(page.getByRole('link', { name: fqn }));

  await expect
    .element(page.getByTestId('context-card'), { timeout: scaled(5_000) })
    .toBeVisible();
};

const expectPills = async (texts: string[]) => {
  for (const text of texts) {
    await expect
      .element(page.getByTestId('context-card-pills'))
      .toHaveTextContent(text);
  }
};

/** The card has loaded once its title shows the entity's display name. */
const expectTitle = (title: string) =>
  expect
    .element(page.getByTestId('context-card-title'))
    .toHaveTextContent(title);

describe('governance hover cards', () => {
  test('a domain shows its type, asset and sub-domain counts, Owner and Expert', async () => {
    const requested = serve('/api/v1/domains/name/:fqn', {
      id: ID,
      name: 'DataEngineering',
      displayName: 'Data Engineering',
      domainType: 'Aggregate',
      description: 'Staging and intermediate transformation layers.',
      // Every level below it; the card counts direct sub-domains instead.
      childrenCount: 7,
      owners: [ANALYTICS],
      experts: [LAURA],
    });
    const searched = serveCountsByIndex({ all: 125, domain: 2 });
    await openCard(EntityType.DOMAIN, 'Engineering.DataEngineering');

    await expectTitle('Data Engineering');
    await expectPills(['Domain Type:Aggregate', 'Sub Domains:2', 'Assets:125']);

    await expect
      .element(page.getByTestId('context-card-path'))
      .toHaveTextContent('Engineering');
    await expect
      .element(page.getByTestId('context-card-row-owners'))
      .toHaveTextContent('Analytics Team');
    await expect
      .element(page.getByTestId('context-card-row-experts'))
      .toHaveTextContent('Laura Grace');

    expect(requested.map((params) => params.get('fields'))).toEqual([
      'owners,experts',
    ]);
    expect(
      searched.map((params) => [params.get('index'), params.get('size')]).sort()
    ).toEqual([
      ['all', '0'],
      ['domain', '0'],
    ]);
  });

  test('a domain with only a name: no pills but the failed count, no people rows', async () => {
    serve('/api/v1/domains/name/:fqn', { id: ID, name: 'Finance' });
    serveAssetCount(0, 500);
    await openCard(EntityType.DOMAIN, 'Finance');

    await expectPills(['Sub Domains:--', 'Assets:--']);

    expect(page.getByTestId('context-card-row-owners').query()).toBeNull();
    expect(page.getByTestId('context-card-row-experts').query()).toBeNull();
  });

  test('a data product shows its status, visibility, SLA, assets and its domain', async () => {
    const requested = serve('/api/v1/dataProducts/name/:fqn', {
      id: ID,
      name: 'Customer360',
      displayName: 'Customer 360',
      entityStatus: 'Approved',
      visibility: 'ORGANISATION',
      sla: { tier: 'GOLD' },
      domains: [SALES],
      experts: [LAURA, ADAM],
    });
    serveAssetCount(18);
    await openCard(EntityType.DATA_PRODUCT, 'Customer360');

    await expectTitle('Customer 360');

    await expect
      .element(page.getByTestId('context-card-status'))
      .toHaveTextContent('Approved');
    await expect
      .element(page.getByTestId('context-card-status-dot'))
      .toHaveAttribute('data-status', 'success');

    await expectPills(['Visibility:Organisation', 'SLA:Gold']);

    await expect
      .element(page.getByTestId('context-card-path'))
      .toHaveTextContent('Sales');
    await expect
      .element(page.getByTestId('context-card-row-experts'))
      .toBeVisible();

    expect(requested.map((params) => params.get('fields'))).toEqual([
      'experts,domains',
    ]);
  });

  test('a data product with only a name shows its asset count and nothing else', async () => {
    serve('/api/v1/dataProducts/name/:fqn', { id: ID, name: 'Orders' });
    serveAssetCount(0);
    await openCard(EntityType.DATA_PRODUCT, 'Orders');

    await expectPills(['Assets:0']);

    expect(page.getByTestId('context-card-status').query()).toBeNull();
    expect(
      page.getByTestId('context-card-pills').element()
    ).not.toHaveTextContent('Lifecycle');
    expect(page.getByTestId('context-card-row-experts').query()).toBeNull();
  });

  test('a glossary shows its term and usage counts and reviewers', async () => {
    const requested = serve('/api/v1/glossaries/name/:fqn', {
      id: ID,
      name: 'BusinessGlossary',
      displayName: 'Business Glossary',
      termCount: 86,
      usageCount: 412,
      reviewers: [ADAM, LAURA],
    });
    await openCard(EntityType.GLOSSARY, 'BusinessGlossary');

    await expectPills(['Terms:86', 'Usage:412']);

    await expect
      .element(page.getByTestId('context-card-row-reviewers'))
      .toBeVisible();

    expect(
      requested.map((params) => [params.get('fields'), params.get('include')])
    ).toEqual([['reviewers,termCount,usageCount', 'all']]);
  });

  test('a glossary with only a name has no pills and no reviewers', async () => {
    serve('/api/v1/glossaries/name/:fqn', { id: ID, name: 'Empty' });
    await openCard(EntityType.GLOSSARY, 'Empty');

    await expect
      .element(page.getByTestId('context-card-pills'))
      .not.toBeInTheDocument();

    await expectTitle('Empty');

    expect(page.getByTestId('context-card-row-reviewers').query()).toBeNull();
  });

  test('a glossary term shows its approval and when, synonyms, usage and reviewers', async () => {
    const requested = serve('/api/v1/glossaryTerms/name/:fqn', {
      id: ID,
      name: 'CLV',
      displayName: 'Customer Lifetime Value',
      entityStatus: 'Approved',
      updatedAt: Date.now() - 2 * DAY,
      // Its last change approved it, so that change dates the status.
      changeDescription: {
        fieldsUpdated: [
          { name: 'entityStatus', oldValue: 'InReview', newValue: 'Approved' },
        ],
      },
      synonyms: ['CLV', 'LTV'],
      usageCount: 18,
      reviewers: [ADAM],
    });
    await openCard(EntityType.GLOSSARY_TERM, 'BusinessGlossary.Finance.CLV');

    await expect
      .element(page.getByTestId('context-card-status'))
      .toHaveTextContent('Approved');
    await expect
      .element(page.getByTestId('context-card-status'))
      .toHaveTextContent(relativeDays(-2));
    await expect
      .element(page.getByTestId('context-card-status-dot'))
      .toHaveAttribute('data-status', 'success');

    await expectPills(['Synonyms:CLV, LTV', 'Tagged On:18']);

    await expect
      .element(page.getByTestId('context-card-row-reviewers'))
      .toHaveTextContent('Adam Matthews');

    expect(
      requested.map((params) => [params.get('fields'), params.get('include')])
    ).toEqual([['reviewers,usageCount', 'all']]);
  });

  test('a soft-deleted glossary term shows Deleted, not its approval', async () => {
    serve('/api/v1/glossaryTerms/name/:fqn', {
      id: ID,
      name: 'Old',
      entityStatus: 'Approved',
      deleted: true,
      updatedAt: Date.now(),
    });
    await openCard(EntityType.GLOSSARY_TERM, 'BusinessGlossary.Old');

    await expect
      .element(page.getByTestId('context-card-status'))
      .toHaveTextContent('Deleted');
  });

  test('a classification shows tag and usage counts and its setting badges', async () => {
    const requested = serve('/api/v1/classifications/name/:fqn', {
      id: ID,
      name: 'PII',
      description: 'Personally identifiable information.',
      termCount: 6,
      usageCount: 540,
      mutuallyExclusive: true,
      autoClassificationConfig: { enabled: true },
    });
    await openCard(EntityType.CLASSIFICATION, 'PII');

    await expectPills(['Tags:6', 'Usage:540']);

    await expect
      .element(page.getByTestId('context-card-visual'))
      .toHaveTextContent('Auto Classification');
    await expect
      .element(page.getByTestId('context-card-visual'))
      .toHaveTextContent('Mutually Exclusive');

    expect(requested.map((params) => params.get('fields'))).toEqual([
      'usageCount,termCount,autoClassificationConfig',
    ]);
  });

  test('a classification with only a name has no badges and no pills', async () => {
    serve('/api/v1/classifications/name/:fqn', { id: ID, name: 'Plain' });
    await openCard(EntityType.CLASSIFICATION, 'Plain');

    await expect
      .element(page.getByTestId('context-card-pills'))
      .not.toBeInTheDocument();

    expect(page.getByTestId('context-card-visual').query()).toBeNull();
  });

  test('a tag shows its own chip, usage, Owner and Domain', async () => {
    const requested = serve('/api/v1/tags/name/:fqn', {
      id: ID,
      name: 'Sensitive',
      fullyQualifiedName: 'PII.Sensitive',
      description: 'Personal data that identifies a customer.',
      style: { color: '#f04438' },
      usageCount: 312,
      owners: [ANALYTICS],
      domains: [SALES],
    });
    await openCard(EntityType.TAG, 'PII.Sensitive');

    await expect
      .element(page.getByTestId('context-card-visual'))
      .toHaveTextContent('PII.Sensitive');

    await expectPills(['Usage:312']);

    await expect
      .element(page.getByTestId('context-card-row-owners'))
      .toHaveTextContent('Analytics Team');
    await expect
      .element(page.getByTestId('context-card-row-domains'))
      .toHaveTextContent('Sales');
    await expect
      .element(page.getByRole('link', { name: 'Sales' }))
      .toHaveAttribute('href', '/domain/Sales');
    // The card's own chip names its subject, which View more already opens.
    expect(
      page.getByTestId('context-card-visual').element().querySelector('a')
    ).toBeNull();

    expect(requested.map((params) => params.get('fields'))).toEqual([
      'owners,domains,usageCount',
    ]);
  });

  test('a tag with only a name shows its chip and no rows', async () => {
    serve('/api/v1/tags/name/:fqn', { id: ID, name: 'Bare' });
    await openCard(EntityType.TAG, 'PII.Bare');

    await expect
      .element(page.getByTestId('context-card-visual'))
      .toHaveTextContent('PII.Bare');

    expect(page.getByTestId('context-card-row-owners').query()).toBeNull();
    expect(page.getByTestId('context-card-row-domains').query()).toBeNull();
  });

  test('a data contract shows its last validation, SLA, rules, range, Covers and Reviewers', async () => {
    const requested = serve('/api/v1/dataContracts/name/:fqn', {
      id: ID,
      name: 'dim_address_contract',
      displayName: 'dim_address contract',
      latestResult: { status: 'Failed', timestamp: Date.now() },
      sla: { availabilityTime: '07:00' },
      qualityExpectations: [
        { id: ID, type: 'testCase', name: 'not_null' },
        { id: ID, type: 'testCase', name: 'unique' },
      ],
      effectiveFrom: '2026-01-15T00:00:00Z',
      effectiveUntil: '2026-12-15T00:00:00Z',
      entity: {
        id: ID,
        type: 'table',
        fullyQualifiedName: 'svc.ecommerce_db.shopify.dim_address',
      },
      reviewers: [LAURA],
    });
    await openCard(
      EntityType.DATA_CONTRACT,
      'svc.ecommerce_db.shopify.dim_address.dataContract_dim_address_contract'
    );

    await expect
      .element(page.getByTestId('context-card-status'))
      .toHaveTextContent('Validation Failed');
    await expect
      .element(page.getByTestId('context-card-status-dot'))
      .toHaveAttribute('data-status', 'error');

    await expectPills(['SLA:Fresh by 07:00', 'Quality Rules:2', 'Effective:']);

    await expect
      .element(page.getByTestId('context-card-row-covers'))
      .toHaveTextContent('shopify › dim_address');
    await expect
      .element(page.getByTestId('context-card-row-reviewers'))
      .toHaveTextContent('Laura Grace');

    expect(page.getByTestId('context-card-path').query()).toBeNull();
    expect(
      requested.map((params) => [params.get('fields'), params.get('include')])
    ).toEqual([['reviewers', 'all']]);
  });

  test('a data contract never validated has no status line and no pills', async () => {
    serve('/api/v1/dataContracts/name/:fqn', { id: ID, name: 'draft' });
    await openCard(EntityType.DATA_CONTRACT, 'svc.t.dataContract_draft');

    await expect
      .element(page.getByTestId('context-card-pills'))
      .not.toBeInTheDocument();

    expect(page.getByTestId('context-card-status').query()).toBeNull();
    expect(page.getByTestId('context-card-row-covers').query()).toBeNull();
  });

  test('a policy shows Enabled, its rules and the roles and teams it is attached to', async () => {
    const requested = serve('/api/v1/policies/name/:fqn', {
      id: ID,
      name: 'PIIAccessPolicy',
      displayName: 'PII access policy',
      enabled: true,
      rules: [
        {
          name: 'r1',
          effect: 'allow',
          operations: ['ViewAll'],
          resources: ['all'],
        },
      ],
      roles: [
        { id: ID, type: 'role', name: 'DataSteward' },
        { id: ID, type: 'role', name: 'DataConsumer' },
      ],
      teams: [{ id: ID, type: 'team', name: 'Sales' }],
    });
    await openCard(EntityType.POLICY, 'PIIAccessPolicy');

    await expect
      .element(page.getByTestId('context-card-status'))
      .toHaveTextContent('Enabled');

    await expectPills(['Rules:1', 'Attached to:2 roles, 1 team']);

    expect(requested.map((params) => params.get('fields'))).toEqual([
      'roles,teams',
    ]);
  });

  test('a disabled policy with nothing else is a gray Disabled line', async () => {
    serve('/api/v1/policies/name/:fqn', {
      id: ID,
      name: 'Off',
      enabled: false,
    });
    await openCard(EntityType.POLICY, 'Off');

    await expect
      .element(page.getByTestId('context-card-status-dot'))
      .toHaveAttribute('data-status', 'gray');
    await expect
      .element(page.getByTestId('context-card-status'))
      .toHaveTextContent('Disabled');

    expect(page.getByTestId('context-card-pills').query()).toBeNull();
  });

  test('an ontology concept shows Published, synonyms and its hierarchy, with no View more', async () => {
    const requested = serve('/api/v1/ontologyConcepts/name/:fqn', {
      id: ID,
      name: 'Customer',
      description: 'A party that buys. '.repeat(20),
      lifecycleStatus: 'Approved',
      synonyms: ['Client', 'Buyer'],
      superClasses: ['https://example.com/Party'],
      subClasses: [
        'https://example.com/Retail',
        'https://example.com/Wholesale',
      ],
    });
    await openCard(EntityType.ONTOLOGY_CONCEPT, 'Commerce.Customer');

    await expect
      .element(page.getByTestId('context-card-status'))
      .toHaveTextContent('Published');

    await expectPills([
      'Synonyms:Client, Buyer',
      'Hierarchy:1 parent, 2 children',
    ]);

    await expect
      .element(page.getByTestId('context-card-description'))
      .toBeVisible();

    // The type glyph, named for the type, like every other card's tile.
    await expect
      .element(page.getByTestId('context-card-icon-tile'))
      .toHaveAttribute('aria-label', 'Concept');

    expect(page.getByTestId('context-card-view-more').query()).toBeNull();
    // The server works these out only when they are asked for.
    expect(
      requested.map((params) => [params.get('fields'), params.get('include')])
    ).toEqual([['lifecycleStatus,superClasses,subClasses', 'all']]);
  });

  test('an ontology concept whose hierarchy the server refuses still shows, without it', async () => {
    const requested: Array<string | null> = [];
    worker.use(
      http.get('/api/v1/ontologyConcepts/name/:fqn', ({ request }) => {
        const fields = new URL(request.url).searchParams.get('fields');
        requested.push(fields);

        return fields?.includes('subClasses')
          ? HttpResponse.json(
              {
                code: 400,
                message:
                  'Concept hierarchy lookup exceeds the 10000 axiom limit',
              },
              { status: 400 }
            )
          : HttpResponse.json({
              id: ID,
              name: 'Thing',
              lifecycleStatus: 'Approved',
              synonyms: ['Entity'],
            });
      })
    );
    await openCard(EntityType.ONTOLOGY_CONCEPT, 'Commerce.Thing');

    await expectTitle('Thing');

    await expect
      .element(page.getByTestId('context-card-status'))
      .toHaveTextContent('Published');

    await expectPills(['Synonyms:Entity']);

    expect(
      page.getByTestId('context-card-pills').element()
    ).not.toHaveTextContent('Hierarchy');
    expect(requested).toEqual([
      'lifecycleStatus,superClasses,subClasses',
      'lifecycleStatus',
    ]);
  });

  test('an ontology concept with only a name shows its name and nothing else', async () => {
    serve('/api/v1/ontologyConcepts/name/:fqn', { id: ID, name: 'Thing' });
    await openCard(EntityType.ONTOLOGY_CONCEPT, 'Commerce.Thing');

    await expect
      .element(page.getByTestId('context-card-pills'))
      .not.toBeInTheDocument();

    await expectTitle('Thing');

    expect(page.getByTestId('context-card-status').query()).toBeNull();
  });
});
