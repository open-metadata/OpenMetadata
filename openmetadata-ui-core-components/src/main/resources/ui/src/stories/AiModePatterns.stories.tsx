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
import {
  Dialog,
  DialogTrigger,
  Modal,
  ModalOverlay,
} from '../components/application/modals/modal';
import { PageLayout } from '../components/application/page-layout/page-layout';
import { PaginationCardWithControls } from '../components/application/pagination/pagination';
import { Table, TableCard } from '../components/application/table/table';
import { Badge, BadgeWithDot } from '../components/base/badges/badges';
import { Box } from '../components/base/box/box';
import { Button } from '../components/base/buttons/button';
import { ButtonUtility } from '../components/base/buttons/button-utility';
import { Card } from '../components/base/card/card';
import { Grid } from '../components/base/grid/grid';
import { Input } from '../components/base/input/input';
import { TextArea } from '../components/base/textarea/textarea';
import { FeaturedIcon } from '../components/foundations/featured-icon/featured-icon';
import { Typography } from '../components/foundations/typography';
import {
  ArrowRight,
  CheckCircle,
  Clock,
  Database01,
  DotsVertical,
  Edit01,
  Plus,
  Search,
  Stars02,
  Zap,
} from '../icons';

const meta = {
  title: 'Patterns/AI mode',
  parameters: {
    layout: 'fullscreen',
    docs: {
      description: {
        component: [
          'Screens assembled the way AI-mode pages in OpenMetadata and Collate are built',
          '(AI Studio, AI Automations, AI Analytics, Connections, Inbox, Context Center).',
          'Each story copies the components, props, spacing and type sizes those pages use.',
          'Read **Guides/AI mode page patterns** for the rules behind them.',
        ].join(' '),
      },
    },
  },
  tags: ['autodocs'],
} satisfies Meta;

export default meta;
type Story = StoryObj<typeof meta>;

// The AI shell draws pages on a white panel with a 16px radius, inset 6px from a gray-blue ground.
const AiShellFrame = ({ children }: { children: React.ReactNode }) => (
  <div className="tw:bg-utility-gray-blue-50 tw:p-1.5">
    <div className="tw:overflow-hidden tw:rounded-2xl tw:bg-primary">
      {children}
    </div>
  </div>
);

const KPIS = [
  { color: 'brand', icon: Zap, label: 'Active automations', value: '24' },
  {
    color: 'success',
    icon: CheckCircle,
    label: 'Runs succeeded',
    value: '1,284',
  },
  { color: 'warning', icon: Clock, label: 'Awaiting review', value: '7' },
] as const;

const KpiRow = () => (
  <Grid colGap="4">
    {KPIS.map((kpi) => (
      <Grid.Item key={kpi.label} span={8}>
        <Card size="sm">
          <Card.Content>
            <Box align="center" gap={4}>
              <FeaturedIcon
                color={kpi.color}
                icon={kpi.icon}
                shape="square"
                size="md"
                theme="light"
              />
              <Box direction="col">
                <Typography size="display-xs" weight="semibold">
                  {kpi.value}
                </Typography>
                <Typography color="secondary" size="text-xs">
                  {kpi.label}
                </Typography>
              </Box>
            </Box>
          </Card.Content>
        </Card>
      </Grid.Item>
    ))}
  </Grid>
);

const AGENTS = [
  {
    description: 'Adds descriptions to tables and columns that have none.',
    enabled: true,
    name: 'Documentation agent',
    runs: '142 runs · last 2h ago',
  },
  {
    description: 'Applies PII and tier tags from sampled column values.',
    enabled: true,
    name: 'Classification agent',
    runs: '96 runs · last 5h ago',
  },
  {
    description: 'Flags assets whose freshness checks failed overnight.',
    enabled: false,
    name: 'Data quality agent',
    runs: '12 runs · last 3d ago',
  },
];

// `isClickable` is styling only, so the card carries its own role, focus and keys.
const AgentCard = ({
  agent,
  onOpen,
}: {
  agent: (typeof AGENTS)[number];
  onOpen: () => void;
}) => (
  <Card
    isClickable
    aria-label={agent.name}
    className="tw:h-full"
    role="button"
    size="sm"
    tabIndex={0}
    onClick={onOpen}
    onKeyDown={(event) => {
      if (event.key === 'Enter' || event.key === ' ') {
        event.preventDefault();
        onOpen();
      }
    }}>
    <Card.Content>
      <Box direction="col" gap={3}>
        <Box align="start" justify="between">
          <FeaturedIcon
            color="brand"
            icon={Stars02}
            shape="square"
            size="md"
            theme="light"
          />
          <BadgeWithDot
            color={agent.enabled ? 'success' : 'gray'}
            size="sm"
            type="pill-color">
            {agent.enabled ? 'Enabled' : 'Paused'}
          </BadgeWithDot>
        </Box>
        <Box direction="col" gap={1}>
          <Typography size="text-sm" weight="semibold">
            {agent.name}
          </Typography>
          <Typography
            as="p"
            color="secondary"
            ellipsis={{ rows: 2 }}
            size="text-xs">
            {agent.description}
          </Typography>
        </Box>
        <Typography color="secondary" size="text-xs">
          {agent.runs}
        </Typography>
      </Box>
    </Card.Content>
  </Card>
);

/**
 * AI list page: gradient header with icon, title, subtitle, Beta badge, a
 * search and the create action; tabs in the header footer; then a KPI row and
 * a three-across card grid.
 */
export const ListPage: Story = {
  render: () => (
    <AiShellFrame>
      <PageLayout className="tw:gap-y-4" fullHeight={false} scroll="page">
        <PageLayout.PageHeader
          actions={
            <Box align="center" gap={3}>
              <div className="tw:w-80">
                <Input icon={Search} placeholder="Search agents" size="md" />
              </div>
              <Button color="primary" iconLeading={Plus} size="md">
                New agent
              </Button>
            </Box>
          }
          badge={
            <Badge color="brand" size="sm">
              Beta
            </Badge>
          }
          density="comfortable"
          footer={[
            { id: 'all', label: 'All agents', count: 12 },
            { id: 'mine', label: 'Created by me', count: 3 },
            { id: 'templates', label: 'Templates' },
          ]}
          icon={Stars02}
          subtitle="Agents that document, classify and monitor your data"
          title="AI Studio"
          variant="gradient"
        />
        <PageLayout.Content>
          <Box className="tw:px-2" direction="col" gap={4}>
            <KpiRow />
            <Grid gap="4">
              {AGENTS.map((agent) => (
                <Grid.Item key={agent.name} span={8}>
                  <AgentCard agent={agent} onOpen={() => undefined} />
                </Grid.Item>
              ))}
            </Grid>
          </Box>
        </PageLayout.Content>
      </PageLayout>
    </AiShellFrame>
  ),
};

const RUNS = [
  { id: '1', assets: 48, started: 'Dec 2, 09:14', status: 'Succeeded' },
  { id: '2', assets: 51, started: 'Dec 1, 09:12', status: 'Succeeded' },
  { id: '3', assets: 0, started: 'Nov 30, 09:15', status: 'Failed' },
  { id: '4', assets: 44, started: 'Nov 29, 09:13', status: 'Succeeded' },
];

const RunsTable = () => {
  const [page, setPage] = useState(1);
  const [pageSize, setPageSize] = useState(15);

  return (
    <TableCard.Root size="compact">
      <Table aria-label="Runs" size="compact">
        <Table.Header>
          <Table.Head isRowHeader id="started" label="Started" />
          <Table.Head id="status" label="Status" />
          <Table.Head id="assets" label="Assets changed" />
          <Table.Head id="actions" />
        </Table.Header>
        <Table.Body items={RUNS}>
          {(run) => (
            <Table.Row id={run.id}>
              <Table.Cell>
                <Typography size="text-sm" weight="medium">
                  {run.started}
                </Typography>
              </Table.Cell>
              <Table.Cell>
                <BadgeWithDot
                  color={run.status === 'Failed' ? 'error' : 'success'}
                  size="sm"
                  type="pill-color">
                  {run.status}
                </BadgeWithDot>
              </Table.Cell>
              <Table.Cell>{run.assets}</Table.Cell>
              <Table.Cell>
                <ButtonUtility icon={DotsVertical} size="lg" tooltip="More" />
              </Table.Cell>
            </Table.Row>
          )}
        </Table.Body>
      </Table>
      <PaginationCardWithControls
        page={page}
        pageSize={pageSize}
        total={1}
        onPageChange={setPage}
        onPageSizeChange={setPageSize}
      />
    </TableCard.Root>
  );
};

const DEFINITION = [
  { label: 'Agent', value: 'Documentation agent' },
  { label: 'Schedule', value: 'Daily at 09:00' },
  { label: 'Scope', value: 'Snowflake · 3 schemas' },
  { label: 'Owner', value: 'Data platform team' },
];

/**
 * AI detail page: gradient header with breadcrumb inside it, status badge and
 * actions; a main column of section cards and a narrow right rail.
 */
export const DetailPage: Story = {
  render: () => (
    <AiShellFrame>
      <PageLayout fullHeight={false} scroll="page">
        <PageLayout.PageHeader
          actions={
            <Box align="center" gap={3}>
              <Button color="secondary" iconLeading={Edit01} size="sm">
                Edit
              </Button>
              <Button color="primary" size="sm">
                Run now
              </Button>
            </Box>
          }
          badge={
            <BadgeWithDot color="success" size="sm" type="pill-color">
              Enabled
            </BadgeWithDot>
          }
          breadcrumb={[
            { id: 'automations', label: 'AI Automations', href: '#' },
            { id: 'docs', label: 'Describe new Snowflake tables' },
          ]}
          icon={Database01}
          subtitle="Documentation agent · Daily at 09:00"
          title="Describe new Snowflake tables"
          variant="gradient"
        />
        <PageLayout.Content>
          <Grid className="tw:mt-4 tw:items-start tw:px-2" gap="4">
            <Grid.Item span={17}>
              <Box direction="col" gap={4}>
                <Card>
                  <Card.Header
                    extra={
                      <Button
                        color="link-color"
                        iconTrailing={ArrowRight}
                        size="sm">
                        View assets
                      </Button>
                    }
                    subtitle="What the last run changed"
                    title="Latest run impact"
                  />
                  <Card.Content>
                    <Grid colGap="3">
                      {[
                        ['Descriptions added', '48'],
                        ['Columns described', '312'],
                        ['Suggestions pending', '6'],
                      ].map(([label, value]) => (
                        <Grid.Item key={label} span={8}>
                          <Box direction="col">
                            <Typography color="secondary" size="text-xs">
                              {label}
                            </Typography>
                            <Typography size="display-xs" weight="semibold">
                              {value}
                            </Typography>
                          </Box>
                        </Grid.Item>
                      ))}
                    </Grid>
                  </Card.Content>
                </Card>
                <Box direction="col" gap={3}>
                  <Typography as="h2" size="text-lg" weight="semibold">
                    Run history
                  </Typography>
                  <RunsTable />
                </Box>
              </Box>
            </Grid.Item>
            <Grid.Item span={7}>
              <Card>
                <Card.Header title="Definition" />
                <Card.Content>
                  <Box direction="col">
                    {DEFINITION.map((row) => (
                      <Box className="tw:py-3" gap={4} key={row.label}>
                        <Typography
                          className="tw:w-24 tw:shrink-0"
                          color="secondary"
                          size="text-sm">
                          {row.label}
                        </Typography>
                        <Typography size="text-sm">{row.value}</Typography>
                      </Box>
                    ))}
                  </Box>
                </Card.Content>
              </Card>
            </Grid.Item>
          </Grid>
        </PageLayout.Content>
      </PageLayout>
    </AiShellFrame>
  ),
};

/**
 * Form dialog: title 16/600 from `Dialog`, `dividers="scroll"`, fields stacked
 * with a 16px gap, footer with a secondary and a primary `sm` button.
 */
export const FormDialog: Story = {
  render: () => {
    const [isOpen, setIsOpen] = useState(false);

    return (
      <div className="tw:p-6">
        <DialogTrigger isOpen={isOpen} onOpenChange={setIsOpen}>
          <Button
            color="primary"
            iconLeading={Plus}
            size="sm"
            onPress={() => setIsOpen(true)}>
            New agent
          </Button>
          <ModalOverlay isDismissable>
            <Modal>
              <Dialog
                showCloseButton
                dividers="scroll"
                title="Create agent"
                width={480}
                onClose={() => setIsOpen(false)}>
                <Dialog.Content>
                  <Box direction="col" gap={4}>
                    <Input
                      isRequired
                      label="Name"
                      placeholder="e.g. Documentation agent"
                    />
                    <TextArea
                      hint="Shown on the agent card."
                      label="Description"
                      placeholder="What should this agent do?"
                      rows={3}
                    />
                  </Box>
                </Dialog.Content>
                <Dialog.Footer>
                  <Button
                    color="secondary"
                    size="sm"
                    onPress={() => setIsOpen(false)}>
                    Cancel
                  </Button>
                  <Button color="primary" size="sm">
                    Create
                  </Button>
                </Dialog.Footer>
              </Dialog>
            </Modal>
          </ModalOverlay>
        </DialogTrigger>
      </div>
    );
  },
};
