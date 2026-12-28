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
import { StatCard } from '../components/application/stat-card/stat-card';
import { Box } from '../components/base/box/box';
import { ProgressBarBase } from '../components/base/progress-indicators/progress-indicators';
import { Activity, AlertCircle, CheckCircle } from '../icons';

const meta = {
  title: 'Components/StatCard',
  component: StatCard,
  parameters: {
    layout: 'centered',
  },
  tags: ['autodocs'],
} satisfies Meta<typeof StatCard>;

export default meta;
type Story = StoryObj<typeof meta>;

export const Default: Story = {
  args: {
    label: 'Credits used',
    value: '1,204',
    description: 'vs. previous period',
  },
};

export const WithIconAndTrend: Story = {
  args: {
    label: 'Credits used',
    value: '1,204',
    icon: Activity,
    trend: { direction: 'up', label: '+12%' },
    description: 'vs. previous period',
  },
};

export const WithChildren: Story = {
  args: {
    label: 'Context readiness',
    value: '64 → 78',
    description: 'with plan',
    trend: { direction: 'up', label: '+5 since last month' },
    children: (
      <ProgressBarBase
        aria-valuetext="64 today, 78 with plan"
        projectedValue={78}
        value={64}
      />
    ),
  },
};

export const StatRow: StoryObj = {
  render: () => (
    <Box className="tw:w-200" gap={4}>
      <StatCard
        icon={Activity}
        label="Total runs"
        trend={{ direction: 'flat', label: '0%' }}
        value="482"
      />
      <StatCard
        icon={CheckCircle}
        label="Succeeded"
        tone="success"
        trend={{ direction: 'up', label: '+8%' }}
        value="465"
      />
      <StatCard
        icon={AlertCircle}
        label="Failed"
        tone="error"
        trend={{ direction: 'down', label: '-3%' }}
        value="17"
      />
    </Box>
  ),
};
