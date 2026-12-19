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
import { Sparkline } from '../components/base/sparkline/sparkline';
import { Box } from '../components/base/box/box';

const SERIES = [4, 6, 5, 9, 7, 12, 10, 14, 13, 18];

const meta = {
  title: 'Components/Sparkline',
  component: Sparkline,
  parameters: {
    layout: 'centered',
  },
  tags: ['autodocs'],
} satisfies Meta<typeof Sparkline>;

export default meta;
type Story = StoryObj<typeof meta>;

export const Default: Story = {
  args: {
    ariaLabel: 'Credits used, last 10 days',
    data: SERIES,
    width: 240,
  },
};

export const Tones: StoryObj = {
  render: () => (
    <Box direction="col" gap={4}>
      <Sparkline ariaLabel="brand" data={SERIES} width={240} />
      <Sparkline ariaLabel="success" data={SERIES} tone="success" width={240} />
      <Sparkline ariaLabel="warning" data={SERIES} tone="warning" width={240} />
      <Sparkline ariaLabel="error" data={SERIES} tone="error" width={240} />
      <Sparkline ariaLabel="gray" data={SERIES} tone="gray" width={240} />
    </Box>
  ),
};

export const InATableCell: StoryObj = {
  render: () => (
    <Box align="center" className="tw:w-60" gap={3}>
      <span className="tw:text-sm tw:text-tertiary">jane@acme.com</span>
      <Sparkline
        ariaLabel="Usage trend for jane@acme.com"
        data={SERIES}
        height={24}
        width={80}
      />
    </Box>
  ),
};
