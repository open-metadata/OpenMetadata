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
import type { Meta, StoryObj } from '@storybook/react';
import { UserAvatar } from '../components/application/user/user-avatar';
import { UserBadge } from '../components/application/user/user-badge';

const meta = {
  title: 'Application/User',
  component: UserBadge,
  parameters: {
    layout: 'centered',
  },
  tags: ['autodocs'],
  args: {
    name: 'Shrabanti Paul',
  },
  argTypes: {
    variant: {
      control: 'inline-radio',
      options: ['person', 'agent', 'deactivated'],
    },
    size: { control: 'inline-radio', options: ['sm', 'md', 'lg'] },
  },
} satisfies Meta<typeof UserBadge>;

export default meta;
type Story = StoryObj<typeof meta>;

export const Person: Story = {};

export const Agent: Story = {
  args: { name: 'Glossary Agent', variant: 'agent' },
};

export const Deactivated: Story = {
  args: { name: 'Former Member', variant: 'deactivated' },
};

export const OneWordName: Story = {
  args: { name: 'admin' },
};

export const LongName: Story = {
  args: { name: 'Sample Name That Runs Very Long' },
};

export const ChipSizes: Story = {
  render: () => (
    <div className="tw:flex tw:flex-col tw:items-start tw:gap-3">
      {(['sm', 'md', 'lg'] as const).map((size) => (
        <div className="tw:flex tw:items-center tw:gap-2" key={size}>
          <UserBadge name="Karthick Sharan" size={size} />
          <UserBadge name="Glossary Agent" size={size} variant="agent" />
          <UserBadge name="Former Member" size={size} variant="deactivated" />
        </div>
      ))}
    </div>
  ),
};

export const AvatarSizes: Story = {
  render: () => (
    <div className="tw:flex tw:flex-col tw:gap-3">
      {(['person', 'agent', 'deactivated'] as const).map((variant) => (
        <div className="tw:flex tw:items-center tw:gap-4" key={variant}>
          {([20, 24, 32] as const).map((size) => (
            <UserAvatar
              key={size}
              name={variant === 'agent' ? 'Glossary Agent' : 'Shrabanti Paul'}
              size={size}
              variant={variant}
            />
          ))}
        </div>
      ))}
    </div>
  ),
};

export const Colours: Story = {
  render: () => (
    <div className="tw:flex tw:max-w-120 tw:flex-wrap tw:gap-2">
      {[
        'Karan Hotchandani',
        'Keya',
        'Vishnu Jain',
        'Pere Brull',
        'Karthick Sharan',
        'Sample Long',
        'Shrabanti Paul',
        'Mira Fox',
      ].map((name) => (
        <UserBadge key={name} name={name} />
      ))}
    </div>
  ),
};
