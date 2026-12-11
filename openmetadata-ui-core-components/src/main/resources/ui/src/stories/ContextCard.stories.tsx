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
import type { Meta, StoryObj } from '@storybook/react-vite';
import { useState } from 'react';
import { ContextCard } from '../components/application/context-card/context-card';
import type { ContextCardRow } from '../components/application/context-card/context-card.types';
import { ContextHoverCard } from '../components/application/context-card/context-hover-card';
import { ClassificationTag } from '../components/application/tag/classification-tag';
import { DataProductTag } from '../components/application/tag/data-product-tag';
import { DomainTag } from '../components/application/tag/domain-tag';
import { GlossaryTag } from '../components/application/tag/glossary-tag';
import { Avatar } from '../components/base/avatar/avatar';
import { Badge, BadgeWithIcon } from '../components/base/badges/badges';
import { Box } from '../components/base/box/box';
import { ProgressBar } from '../components/base/progress-indicators/progress-indicators';
import { Typography } from '../components/foundations/typography';
import {
  ApiEndpoint,
  Application,
  Bot,
  Column,
  ConstraintNotNull,
  Container,
  Dashboard,
  DatabaseSchema,
  DatabaseService,
  GlossaryTerm,
  MlModel,
  Pipeline,
  Query,
  Table,
  TestCase,
  TestSuite,
} from '../icons';

const MINUTE = 60_000;
const HOUR = 60 * MINUTE;
const DAY = 24 * HOUR;
const ago = (ms: number) => new Date(Date.now() - ms);

const person = (id: string, displayName: string, type = 'user') => ({
  id,
  name: id,
  displayName,
  type,
});

const tagChip = (name: string) => ({
  id: name,
  name,
  node: <ClassificationTag label={name} maxWidth={200} size="sm" />,
});

const glossaryChip = (name: string) => ({
  id: name,
  name,
  node: <GlossaryTag label={name} maxWidth={130} size="sm" />,
});

const owners = (...names: string[]): ContextCardRow => ({
  kind: 'people',
  id: 'owner',
  label: 'Owner',
  people: names.map((name, index) =>
    person(`owner-${index}`, name, name.endsWith('Team') ? 'team' : 'user')
  ),
  showWhenEmpty: true,
});

const meta = {
  title: 'Components/ContextCard',
  component: ContextCard,
  parameters: { layout: 'padded', theme: 'both' },
  tags: ['autodocs'],
  args: { family: 'data' },
} satisfies Meta<typeof ContextCard>;

export default meta;
type Story = StoryObj<typeof meta>;

// ─── Families ────────────────────────────────────────────────────────────────

export const DataAsset: Story = {
  render: () => (
    <ContextCard family="data">
      <ContextCard.Status
        label="2 tests failing"
        status="error"
        time={ago(40 * MINUTE)}
      />
      <ContextCard.Header
        icon={Table}
        path={['snowflake_prod', 'ecommerce_db', 'shopify']}
        title="dim_address_clean"
        typeLabel="Table"
      />
      <ContextCard.Description
        text="Cleaned address dimension, one row per customer shipping address."
        viewMoreHref="#dim_address_clean"
      />
      <ContextCard.Pills
        pills={[
          { label: 'Rows', value: 14_200 },
          { label: 'Columns', value: 12 },
          { label: 'Last profiled', value: ago(3 * HOUR) },
        ]}
      />
      <ContextCard.Rows
        rows={[
          owners('Analytics Team', 'Laura Gómez'),
          {
            kind: 'chips',
            id: 'tags',
            label: 'Tags',
            chips: [tagChip('PII.Sensitive'), tagChip('Data Eng.')],
          },
        ]}
      />
    </ContextCard>
  ),
};

export const QueryPreview: Story = {
  render: () => (
    <ContextCard family="data">
      <ContextCard.Header
        icon={Query}
        path={['snowflake_prod']}
        title="Top customers last 30d"
        typeLabel="Query"
      />
      <ContextCard.Code>
        {`SELECT customer_id, SUM(total) AS revenue
FROM orders
WHERE ordered_at > CURRENT_DATE - 30
GROUP BY customer_id`}
      </ContextCard.Code>
      <ContextCard.Pills
        pills={[
          { label: 'Duration', value: '2.4 s' },
          { label: 'Ran', value: ago(DAY) },
        ]}
      />
      <ContextCard.Rows rows={[owners('Laura Gómez')]} />
    </ContextCard>
  ),
};

export const ApiEndpointMethod: Story = {
  render: () => (
    <ContextCard family="data">
      <ContextCard.Header
        icon={ApiEndpoint}
        path={['Orders API']}
        title="getOrder"
        typeLabel="API endpoint"
      />
      <ContextCard.Visual>
        <Badge color="success" size="sm" type="color">
          GET
        </Badge>
        <Typography size="text-sm" weight="medium">
          /orders/{'{id}'}
        </Typography>
      </ContextCard.Visual>
      <ContextCard.Pills
        pills={[
          { label: 'Request', value: '2 fields' },
          { label: 'Response', value: '17 fields' },
        ]}
      />
      <ContextCard.Rows rows={[owners('Orders Team')]} />
    </ContextCard>
  ),
};

export const ServiceAndHierarchy: Story = {
  render: () => (
    <ContextCard family="service">
      <ContextCard.Status
        label="Connected"
        status="success"
        time={ago(2 * HOUR)}
      />
      <ContextCard.Header
        icon={DatabaseService}
        title="snowflake_prod"
        typeLabel="Database service"
      />
      <ContextCard.Pills
        pills={[
          { label: 'Databases', value: 4 },
          { label: 'Schemas', value: 38 },
          { label: 'Tables', value: 1_240 },
        ]}
      />
      <ContextCard.Rows
        rows={[
          owners('Data Platform Team'),
          {
            kind: 'custom',
            id: 'domain',
            label: 'Domain',
            content: <DomainTag label="Sales" size="sm" />,
          },
        ]}
      />
    </ContextCard>
  ),
};

// A stand-in for a connector logo: the app passes the service type's logo URL.
const CONNECTOR_LOGO = `data:image/svg+xml,${encodeURIComponent(
  '<svg xmlns="http://www.w3.org/2000/svg" viewBox="0 0 24 24"><path d="M12 2l3 7h7l-5.5 4.5L18.5 21 12 16.5 5.5 21l2-7.5L2 9h7z" fill="steelblue"/></svg>'
)}`;

/** `iconSrc` draws a logo in the family tile; a logo that fails to load leaves the glyph. */
export const ServiceConnectorLogo: Story = {
  render: () => (
    <Box direction="col" gap={4}>
      <ContextCard family="service">
        <ContextCard.Status
          label="Connection OK"
          status="success"
          time={ago(HOUR)}
        />
        <ContextCard.Header
          icon={DatabaseService}
          iconSrc={CONNECTOR_LOGO}
          title="snowflake_prod"
          typeLabel="Database service"
        />
        <ContextCard.Pills
          pills={[
            { label: 'Runner', value: 'collate-runner-1' },
            { label: 'Ingestion', value: '4 pipelines' },
            { label: 'Last run', value: ago(5 * HOUR) },
          ]}
        />
        <ContextCard.Rows rows={[owners('Data Platform Team')]} />
      </ContextCard>
      <ContextCard family="service">
        <ContextCard.Header
          icon={DatabaseService}
          iconSrc="/missing-connector-logo.svg"
          title="legacy_warehouse"
          typeLabel="Database service"
        />
      </ContextCard>
    </Box>
  ),
};

export const Governance: Story = {
  render: () => (
    <ContextCard family="governance">
      <ContextCard.Status
        label="Approved"
        status="success"
        time={ago(9 * DAY)}
      />
      <ContextCard.Header
        icon={GlossaryTerm}
        path={['Business Glossary', 'Customer']}
        title="Customer lifetime value"
        typeLabel="Glossary term"
      />
      <ContextCard.Description text="Total revenue expected from a customer over the whole relationship." />
      <ContextCard.Pills
        pills={[
          { label: 'Assets', value: 128 },
          { label: 'Synonyms', value: 'CLV, LTV' },
        ]}
      />
      <ContextCard.Rows
        rows={[
          {
            kind: 'people',
            id: 'reviewers',
            label: 'Reviewers',
            people: [person('r1', 'Mina Park'), person('r2', 'Omar Haddad')],
          },
          owners('Finance Team'),
        ]}
      />
    </ContextCard>
  ),
};

export const PeopleAndAccess: Story = {
  render: () => (
    <ContextCard family="people">
      <ContextCard.Header
        icon={<Avatar initials="AJ" size="md" />}
        path={['@aaron_johnson0', 'aaron.j@example.com']}
        title="Aaron Johnson"
        titleBadge={
          <Badge color="blue" size="sm" type="color">
            Admin
          </Badge>
        }
      />
      <ContextCard.Pills
        pills={[
          { label: 'Owns', value: 42 },
          { label: 'Teams', value: 3 },
        ]}
      />
      <ContextCard.Rows
        rows={[
          {
            kind: 'chips',
            id: 'roles',
            label: 'Roles',
            chips: ['DataSteward', 'DataConsumer', 'Admin'].map((name) => ({
              id: name,
              name,
              node: (
                <Badge color="gray" size="sm" type="color">
                  {name}
                </Badge>
              ),
            })),
          },
        ]}
      />
    </ContextCard>
  ),
};

export const QualityAndObservability: Story = {
  render: () => (
    <ContextCard family="quality">
      <ContextCard.Header
        icon={TestSuite}
        path={['sample_data', 'ecommerce_db', 'shopify']}
        title="dim_address_clean.testSuite"
        typeLabel="Test suite"
      />
      <ContextCard.Visual direction="col">
        <Box align="baseline" justify="between">
          <Typography color="secondary" size="text-xs">
            Pass rate
          </Typography>
          <Typography size="text-xs" weight="semibold">
            11 of 12 passed
          </Typography>
        </Box>
        <ProgressBar
          aria-label="11 of 12 tests passed"
          color="var(--tw-color-fg-success-secondary)"
          value={92}
        />
      </ContextCard.Visual>
      <ContextCard.Pills
        pills={[
          { label: 'Tests', value: 12 },
          { label: 'Failed', value: 1, tone: 'error' },
        ]}
      />
      <ContextCard.Rows rows={[owners('Data Quality Team')]} />
    </ContextCard>
  ),
};

export const AiAndAutomation: Story = {
  render: () => (
    <ContextCard family="ai">
      <ContextCard.Header
        icon={MlModel}
        path={['mlflow_prod']}
        title="churn_predictor"
        typeLabel="ML model"
      />
      <ContextCard.Description text="Predicts which customers are likely to churn in the next 30 days." />
      <ContextCard.Pills
        pills={[
          { label: 'Algorithm', value: 'XGBoost' },
          { label: 'Features', value: 24 },
        ]}
      />
      <ContextCard.Rows rows={[owners('Mina Park')]} />
    </ContextCard>
  ),
};

export const AppsWorkAndContent: Story = {
  render: () => (
    <ContextCard family="app">
      <ContextCard.Status
        label="Running"
        status="brand"
        time={ago(5 * MINUTE)}
      />
      <ContextCard.Header
        icon={Application}
        title="Data Insights"
        typeLabel="Application"
      />
      <ContextCard.Description text="Collects key metrics about the data estate every day." />
      <ContextCard.Pills
        pills={[
          { label: 'Schedule', value: 'Daily' },
          { label: 'Last run', value: '12 min' },
        ]}
      />
    </ContextCard>
  ),
};

// ─── Quality status tones ───────────────────────────────────────────────────

export const QualityFailed: Story = {
  render: () => (
    <ContextCard family="quality" tone="error">
      <ContextCard.Status
        label="Failed"
        status="error"
        time={ago(40 * MINUTE)}
      />
      <ContextCard.Header
        icon={TestCase}
        path={['shopify', 'dim_address']}
        title="zip_in_range"
        typeLabel="Test case"
      />
      <ContextCard.Pills
        pills={[
          { label: 'Expected', value: '90,001 – 96,162' },
          { label: 'Failed rows', value: 3, tone: 'error' },
        ]}
      />
    </ContextCard>
  ),
};

export const QualityWarning: Story = {
  render: () => (
    <ContextCard family="quality" tone="warning">
      <ContextCard.Status
        label="Incident assigned"
        status="warning"
        time={ago(3 * HOUR)}
      />
      <ContextCard.Header
        icon={TestCase}
        path={['shopify', 'dim_address']}
        title="zip_format_valid"
        typeLabel="Test case"
      />
      <ContextCard.Pills
        pills={[{ label: 'Incident', value: 'Assigned', tone: 'warning' }]}
      />
      <ContextCard.Rows
        rows={[
          {
            kind: 'people',
            id: 'assignee',
            label: 'Assignee',
            people: [person('a1', 'Laura Gómez')],
          },
        ]}
      />
    </ContextCard>
  ),
};

export const QualitySuccess: Story = {
  render: () => (
    <ContextCard family="quality" tone="success">
      <ContextCard.Status
        label="Enabled"
        status="success"
        time={ago(1 * DAY)}
      />
      <ContextCard.Header
        icon={TestCase}
        title="row_count_between"
        typeLabel="Test case"
      />
      <ContextCard.Pills
        pills={[{ label: 'Last result', value: 'Passed', tone: 'success' }]}
      />
    </ContextCard>
  ),
};

// An open incident shows in a strip below the card, in the status colour.
export const OpenIncident: Story = {
  render: () => (
    <ContextCard family="data">
      <ContextCard.Status
        label="2 tests failing"
        status="error"
        time={ago(40 * MINUTE)}
      />
      <ContextCard.Header
        icon={Table}
        path={['snowflake_prod', 'ecommerce_db', 'shopify']}
        title="dim_address_clean"
        typeLabel="Table"
      />
      <ContextCard.Description text="Cleaned address dimension, one row per customer shipping address." />
      <ContextCard.Pills
        pills={[
          { label: 'Tier', value: 'Tier 1' },
          { label: 'Rows', value: 14_200 },
          { label: 'Columns', value: 12 },
        ]}
      />
      <ContextCard.Rows
        rows={[
          owners('Analytics Team', 'Laura Gómez'),
          {
            kind: 'chips',
            id: 'tags',
            label: 'Tags',
            chips: [tagChip('PII.Sensitive'), tagChip('Data Eng.')],
          },
        ]}
      />
      <ContextCard.Strip tone="error">
        Incident · Open · Severity 2 · Alec Kane
      </ContextCard.Strip>
    </ContextCard>
  ),
};

// ─── Edge cases ─────────────────────────────────────────────────────────────

const TableHeader = ({ title = 'dim_address_clean' }: { title?: string }) => (
  <ContextCard.Header
    icon={Table}
    path={['sample_data', 'ecommerce_db', 'shopify']}
    title={title}
    typeLabel="Table"
  />
);

export const LongDescription: Story = {
  render: () => (
    <ContextCard family="data">
      <TableHeader />
      <ContextCard.Description
        text="Cleaned address dimension with one row per customer shipping address. Built nightly from raw Shopify addresses, de-duplicated on customer_id and normalised to postal standards, with geocodes added for the delivery-time model."
        viewMoreHref="#dim_address_clean"
      />
      <ContextCard.Pills
        pills={[
          { label: 'Rows', value: 14_200 },
          { label: 'Columns', value: 12 },
        ]}
      />
      <ContextCard.Rows rows={[owners('Analytics Team')]} />
    </ContextCard>
  ),
};

export const NoDescription: Story = {
  render: () => (
    <ContextCard family="data">
      <TableHeader title="stg_orders" />
      <ContextCard.Description text="<p></p>" />
      <ContextCard.Pills
        pills={[
          { label: 'Rows', value: 3_100_000 },
          { label: 'Columns', value: 24 },
        ]}
      />
      <ContextCard.Rows rows={[owners('Laura Gómez')]} />
    </ContextCard>
  ),
};

export const LongTitle: Story = {
  render: () => (
    <ContextCard family="data">
      <ContextCard.Header
        icon={Table}
        path={['warehouse', 'analytics_marts', 'finance']}
        title="fact_customer_lifetime_value_by_region_and_channel_monthly_snapshot"
        typeLabel="Table"
      />
      <ContextCard.Pills
        pills={[
          { label: 'Rows', value: 48_000 },
          { label: 'Columns', value: 42 },
        ]}
      />
      <ContextCard.Rows rows={[owners('Finance Team')]} />
    </ContextCard>
  ),
};

export const DeepPath: Story = {
  render: () => (
    <ContextCard family="data">
      <ContextCard.Header
        icon={Column}
        path={[
          'snowflake_prod',
          'ecommerce_db',
          'shopify',
          'dim_address_clean',
          'address',
        ]}
        title="postal_code"
        typeLabel="Column"
      />
      <ContextCard.Visual>
        <Badge color="blue" size="sm" type="color">
          VARCHAR(10)
        </Badge>
        <BadgeWithIcon
          color="gray"
          iconLeading={ConstraintNotNull}
          size="sm"
          type="color">
          Not null
        </BadgeWithIcon>
      </ContextCard.Visual>
      <ContextCard.Pills
        pills={[
          { label: 'Null', value: '0.4%' },
          { label: 'Distinct', value: 8_214 },
        ]}
      />
      <ContextCard.Rows
        rows={[
          {
            kind: 'chips',
            id: 'glossary',
            label: 'Glossary',
            chips: [glossaryChip('Postal Code')],
          },
        ]}
      />
    </ContextCard>
  ),
};

export const NoOwner: Story = {
  render: () => (
    <ContextCard family="data">
      <ContextCard.Header
        icon={Dashboard}
        path={['looker', 'Sales project']}
        title="Sales Overview"
        typeLabel="Dashboard"
      />
      <ContextCard.Pills pills={[{ label: 'Charts', value: 8 }]} />
      <ContextCard.Rows rows={[owners()]} />
    </ContextCard>
  ),
};

export const ManyOwners: Story = {
  render: () => (
    <ContextCard family="data">
      <ContextCard.Header
        icon={Dashboard}
        path={['looker']}
        title="customer_search"
        typeLabel="Dashboard"
      />
      <ContextCard.Pills pills={[{ label: 'Fields', value: 36 }]} />
      <ContextCard.Rows
        rows={[
          owners(
            'Aaron Johnson',
            'Analytics Team',
            'Laura Gómez',
            'Mina Park',
            'Omar Haddad',
            'Search Team'
          ),
        ]}
      />
    </ContextCard>
  ),
};

export const ManyTags: Story = {
  render: () => (
    <ContextCard family="data">
      <TableHeader title="customers" />
      <ContextCard.Pills pills={[{ label: 'Rows', value: 52_000 }]} />
      <ContextCard.Rows
        rows={[
          owners('Analytics Team'),
          {
            kind: 'chips',
            id: 'tags',
            label: 'Tags',
            chips: [
              'PII.Sensitive',
              'Tier.Tier1',
              'Customer',
              'Finance',
              'Marketing',
            ].map(tagChip),
          },
        ]}
      />
    </ContextCard>
  ),
};

export const LongPillValue: Story = {
  render: () => (
    <ContextCard family="data">
      <ContextCard.Header
        icon={Container}
        path={['s3_datalake']}
        title="raw_events"
        typeLabel="Container"
      />
      <ContextCard.Pills
        pills={[
          {
            label: 'Prefix',
            value: 's3://company-lake-prod/raw/events/clickstream/2026/',
          },
          { label: 'Objects', value: 48_100 },
        ]}
      />
      <ContextCard.Rows rows={[owners('Data Platform Team')]} />
    </ContextCard>
  ),
};

export const Loading: Story = {
  render: () => (
    <ContextCard family="data">
      <TableHeader />
      <ContextCard.Description text="Cleaned address dimension, one row per customer shipping address." />
      <ContextCard.Pills
        pills={[
          { label: 'Tests', isLoading: true },
          { label: 'Last run', isLoading: true },
        ]}
      />
      <ContextCard.Rows rows={[owners('Analytics Team')]} />
    </ContextCard>
  ),
};

export const Unavailable: Story = {
  render: () => (
    <ContextCard family="data">
      <TableHeader />
      <ContextCard.Pills
        pills={[
          { label: 'Rows', unavailableReason: 'The profiler request failed' },
          {
            label: 'Last profiled',
            unavailableReason: 'The profiler request failed',
          },
        ]}
      />
      <ContextCard.Rows rows={[owners('Analytics Team')]} />
    </ContextCard>
  ),
};

export const NoAccess: Story = {
  render: () => (
    <ContextCard family="service">
      <ContextCard.Header
        icon={Table}
        path={['hr_db', 'payroll']}
        title="payroll_2026"
        typeLabel="Table"
      />
      <ContextCard.NoAccess />
    </ContextCard>
  ),
};

export const Deleted: Story = {
  render: () => (
    <ContextCard family="data">
      <ContextCard.Status status="deleted" time={ago(3 * DAY)} />
      <ContextCard.Header
        icon={Pipeline}
        path={['airflow_prod']}
        title="legacy_orders_sync"
        typeLabel="Pipeline"
      />
      <ContextCard.Pills pills={[{ label: 'Tasks', value: 4 }]} />
      <ContextCard.Rows rows={[owners('Laura Gómez')]} />
    </ContextCard>
  ),
};

export const MinimalEntity: Story = {
  render: () => (
    <ContextCard family="service">
      <ContextCard.Header
        icon={DatabaseSchema}
        path={['sample_data', 'ecommerce_db']}
        title="scratch"
        typeLabel="Database schema"
      />
    </ContextCard>
  ),
};

const FAILING_TESTS = [
  {
    title: 'zip_in_range',
    pills: [
      { label: 'Expected', value: '90,001 – 96,162' },
      { label: 'Failed rows', value: 3 },
      { label: 'Incident', value: 'Assigned' },
    ],
  },
  {
    title: 'zip_format_valid',
    pills: [
      { label: 'Pattern', value: '^[0-9]{5}$' },
      { label: 'Failed rows', value: 12 },
      { label: 'Incident', value: 'New' },
    ],
  },
];

const SeveralResultsCard = () => {
  const [page, setPage] = useState(1);
  const test = FAILING_TESTS[page - 1];

  return (
    <ContextCard family="quality" tone="error">
      <ContextCard.Pager
        label="2 failing tests"
        page={page}
        total={FAILING_TESTS.length}
        onPageChange={setPage}
      />
      <ContextCard.Header
        icon={TestCase}
        path={['shopify', 'dim_address', 'zip']}
        title={test.title}
        typeLabel="Test case"
      />
      <ContextCard.Pills pills={test.pills} />
      <ContextCard.Rows
        rows={[
          {
            kind: 'people',
            id: 'assignee',
            label: 'Assignee',
            people: [person('a1', 'Laura Gómez')],
          },
        ]}
      />
    </ContextCard>
  );
};

export const SeveralResults: Story = {
  render: () => <SeveralResultsCard />,
};

// Callers may pass chips and visuals that link or carry tooltips; inside the
// card none of them reacts to the pointer. Only View more and the pager do.
// What names an entity links to its page (a tag, a domain, the tier); plain
// facts such as a data type or a count stay static.
export const LinkedChips: Story = {
  render: () => (
    <ContextCard family="data">
      <TableHeader />
      <ContextCard.Visual>
        <Badge color="blue" size="sm" type="color">
          VARCHAR(10)
        </Badge>
      </ContextCard.Visual>
      <ContextCard.Pills
        pills={[
          { label: 'Tier', value: 'Tier1', href: '#tier1' },
          { label: 'Rows', value: 14_200 },
        ]}
      />
      <ContextCard.Rows
        rows={[
          {
            kind: 'chips',
            id: 'tags',
            label: 'Tags',
            chips: [
              {
                id: 'pii',
                name: 'PII.Sensitive',
                node: (
                  <ClassificationTag
                    href="#pii"
                    label="PII.Sensitive"
                    size="sm"
                  />
                ),
              },
            ],
          },
          {
            kind: 'chips',
            id: 'domain',
            label: 'Domain',
            chips: [
              {
                id: 'sales',
                name: 'Sales',
                node: <DomainTag href="#sales" label="Sales" size="sm" />,
              },
              {
                id: 'assistants',
                name: 'Assistants',
                node: (
                  <DataProductTag
                    href="#assistants"
                    label="Assistants"
                    size="sm"
                  />
                ),
              },
            ],
          },
        ]}
      />
    </ContextCard>
  ),
};

// ─── In a hover card ────────────────────────────────────────────────────────

// Tab from the trigger enters the card's links; Tab past the last one leaves
// the card, Shift+Tab from the first returns to the trigger, Escape closes it.
export const WithTrigger: Story = {
  parameters: { theme: undefined },
  render: () => (
    <ContextHoverCard
      card={
        <>
          <ContextCard.Header
            icon={Bot}
            path={['ai_platform']}
            title="SQL assistant"
            typeLabel="Agent"
          />
          <ContextCard.Description
            text="Answers questions about the warehouse in plain language."
            viewMoreHref="#sql-assistant"
          />
          <ContextCard.Rows
            rows={[
              owners('AI Team'),
              {
                kind: 'custom',
                id: 'product',
                label: 'Product',
                content: (
                  <DataProductTag
                    href="#assistants"
                    label="Assistants"
                    size="sm"
                  />
                ),
              },
            ]}
          />
        </>
      }
      family="ai">
      <a className="tw:text-sm tw:text-brand-secondary" href="#sql-assistant">
        SQL assistant
      </a>
    </ContextHoverCard>
  ),
};
