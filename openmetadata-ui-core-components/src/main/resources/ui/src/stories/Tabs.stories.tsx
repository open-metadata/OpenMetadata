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
import { Tabs } from '../components/application/tabs/tabs';

const meta = {
  title: 'Components/Tabs',
  component: Tabs,
  parameters: {
    layout: 'padded',
  },
  tags: ['autodocs'],
} satisfies Meta<typeof Tabs>;

export default meta;
type Story = StoryObj<typeof meta>;

const PAGE_TABS = [
  { id: 'overview', label: 'Overview' },
  { id: 'runs', label: 'Runs', badge: 12 },
  { id: 'settings', label: 'Settings' },
];

/** Page-level tabs: `underline`, `sm`. In AI mode they sit in the `PageHeader` footer. */
export const Underline: Story = {
  render: () => (
    <Tabs>
      <Tabs.List items={PAGE_TABS} size="sm" type="underline">
        {(item) => <Tabs.Item {...item} />}
      </Tabs.List>
    </Tabs>
  ),
};

/** In-content view switch: `button-border`, `sm`. */
export const ButtonBorder: Story = {
  render: () => (
    <Tabs>
      <Tabs.List
        items={[
          { id: 'all', label: 'All' },
          { id: 'active', label: 'Active', badge: 8 },
          { id: 'paused', label: 'Paused' },
        ]}
        size="sm"
        type="button-border">
        {(item) => <Tabs.Item {...item} />}
      </Tabs.List>
    </Tabs>
  ),
};

/** Compact switch inside a filter panel or toolbar row, such as a query builder's AND/OR: `button-border`, `xs`. */
export const ButtonBorderCompact: Story = {
  render: () => (
    <Tabs>
      <Tabs.List
        items={[
          { id: 'AND', label: 'AND' },
          { id: 'OR', label: 'OR' },
        ]}
        size="xs"
        type="button-border">
        {(item) => <Tabs.Item {...item} />}
      </Tabs.List>
    </Tabs>
  ),
};

/** Settings side navigation: vertical `button-gray`. */
export const Vertical: Story = {
  render: () => (
    <div className="tw:w-60">
      <Tabs orientation="vertical">
        <Tabs.List
          items={[
            { id: 'profile', label: 'Profile' },
            { id: 'preferences', label: 'Preferences' },
            { id: 'access', label: 'Access tokens' },
          ]}
          orientation="vertical"
          size="sm"
          type="button-gray">
          {(item) => <Tabs.Item {...item} />}
        </Tabs.List>
      </Tabs>
    </div>
  ),
};

/** Tabs with their panels. */
export const WithPanels: Story = {
  render: () => (
    <Tabs>
      <Tabs.List items={PAGE_TABS} size="sm" type="underline">
        {(item) => <Tabs.Item {...item} />}
      </Tabs.List>
      {PAGE_TABS.map((tab) => (
        <Tabs.Panel className="tw:pt-4 tw:text-sm" id={tab.id} key={tab.id}>
          {tab.label}
        </Tabs.Panel>
      ))}
    </Tabs>
  ),
};
