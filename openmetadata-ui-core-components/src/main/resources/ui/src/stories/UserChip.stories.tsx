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
import { UserChip } from '../components/application/user/user-chip';

const meta = {
  title: 'Application/UserChip',
  component: UserChip,
  parameters: {
    layout: 'centered',
  },
  tags: ['autodocs'],
  args: {
    name: 'Shrabanti Paul',
  },
} satisfies Meta<typeof UserChip>;

export default meta;
type Story = StoryObj<typeof meta>;

export const Person: Story = {};

export const Agent: Story = {
  args: { name: 'Glossary Agent', variant: 'agent' },
};

export const OneWordName: Story = {
  args: { name: 'admin' },
};

export const LongName: Story = {
  args: { name: 'Sample Name That Runs Very Long' },
};

export const Colours: Story = {
  render: () => (
    <div className="tw:flex tw:flex-wrap tw:gap-2">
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
        <UserChip key={name} name={name} />
      ))}
      <UserChip name="Glossary Agent" variant="agent" />
    </div>
  ),
};
