/*
 *  Copyright 2025 Collate.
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
import { ChevronDown, Edit01, Plus, Trash01, UploadCloud02 } from '../icons';
import type { Meta, StoryObj } from '@storybook/react';
import { Button } from '../components/base/buttons/button';
import { ButtonUtility } from '../components/base/buttons/button-utility';
import { SEMANTICS } from './component-semantics';

const meta = {
  title: 'Components/BaseButton',
  component: Button,
  parameters: {
    docs: { description: { component: SEMANTICS.Button } },
    layout: 'centered',
  },
  tags: ['autodocs'],
} satisfies Meta<typeof Button>;

export default meta;
type Story = StoryObj<typeof meta>;

export const Default: Story = {
  args: {
    children: 'Click me',
    color: 'primary',
    size: 'md',
  },
};

export const Colors: StoryObj = {
  parameters: { theme: 'both' },
  render: () => (
    <div style={{ display: 'flex', gap: 8, flexWrap: 'wrap' }}>
      <Button color="primary">Primary</Button>
      <Button color="secondary">Secondary</Button>
      <Button color="tertiary">Tertiary</Button>
      <Button color="primary-destructive">Destructive</Button>
      <Button color="secondary-destructive">Secondary Destructive</Button>
      <Button color="tertiary-destructive">Tertiary Destructive</Button>
    </div>
  ),
};

export const Sizes: StoryObj = {
  render: () => (
    <div style={{ display: 'grid', gap: 12 }}>
      {(['xl', 'lg', 'md', 'sm', 'xs'] as const).map((size) => (
        <div
          key={size}
          style={{ display: 'flex', gap: 8, alignItems: 'center' }}>
          <Button color="secondary" iconLeading={UploadCloud02} size={size}>
            Upload File
          </Button>
          <Button
            color="primary"
            iconLeading={Plus}
            iconTrailing={ChevronDown}
            size={size}>
            Create
          </Button>
          <Button color="tertiary" iconLeading={Edit01} size={size}>
            Edit
          </Button>
          <Button
            color="secondary-destructive"
            iconLeading={Trash01}
            size={size}>
            Delete
          </Button>
        </div>
      ))}
    </div>
  ),
};

export const WithLeadingIcon: StoryObj = {
  parameters: { theme: 'both' },
  render: () => (
    <div style={{ display: 'flex', gap: 8, flexWrap: 'wrap' }}>
      <Button color="primary" iconLeading={Plus} size="xs">
        Add Item
      </Button>
      <Button color="primary" iconLeading={Plus}>
        Add Item
      </Button>
      <Button color="secondary" iconLeading={Edit01}>
        Edit
      </Button>
      <Button color="primary-destructive" iconLeading={Trash01}>
        Delete
      </Button>
    </div>
  ),
};

export const WithTrailingIcon: StoryObj = {
  render: () => (
    <div style={{ display: 'flex', gap: 8, flexWrap: 'wrap' }}>
      <Button color="primary" iconTrailing={Plus} size="xs">
        Add Item
      </Button>
      <Button color="primary" iconTrailing={Plus}>
        Add Item
      </Button>
      <Button color="secondary" iconTrailing={Edit01}>
        Edit
      </Button>
    </div>
  ),
};

export const IconOnly: StoryObj = {
  parameters: { theme: 'both' },
  render: () => (
    <div style={{ display: 'flex', gap: 8, alignItems: 'center' }}>
      <ButtonUtility icon={Plus} size="xs" tooltip="Add" />
      <ButtonUtility icon={Plus} size="sm" tooltip="Add" />
      <ButtonUtility icon={Edit01} size="md" tooltip="Edit" />
      <ButtonUtility
        color="tertiary-destructive"
        icon={Trash01}
        size="lg"
        tooltip="Delete"
      />
    </div>
  ),
};

export const Loading: StoryObj = {
  render: () => (
    <div style={{ display: 'flex', gap: 8 }}>
      <Button isLoading color="primary">
        Loading
      </Button>
      <Button isLoading color="secondary">
        Loading
      </Button>
      <Button isLoading showTextWhileLoading color="primary">
        Saving...
      </Button>
    </div>
  ),
};

export const Disabled: StoryObj = {
  render: () => (
    <div style={{ display: 'flex', gap: 8 }}>
      <Button isDisabled color="primary">
        Disabled
      </Button>
      <Button isDisabled color="secondary">
        Disabled
      </Button>
      <Button isDisabled color="tertiary">
        Disabled
      </Button>
    </div>
  ),
};

export const LinkColors: StoryObj = {
  parameters: { theme: 'both' },
  render: () => (
    <div style={{ display: 'flex', gap: 16 }}>
      <Button color="link-gray">Link Gray</Button>
      <Button color="link-primary">Link Primary</Button>
      <Button color="link-color">Link Color</Button>
      <Button color="link-destructive">Link Destructive</Button>
    </div>
  ),
};

export const LinkColorWithTrailingIcon: StoryObj = {
  render: () => (
    <Button color="link-color" iconTrailing={Plus}>
      Learn more
    </Button>
  ),
};

export const BoxedLink: StoryObj = {
  render: () => (
    <div className="tw:flex tw:items-center tw:gap-3">
      <Button color="link-color" size="md">
        Back
      </Button>
      <Button boxed color="link-color" size="md">
        Back
      </Button>
      <Button color="primary" size="md">
        Create
      </Button>
    </div>
  ),
};

export const Pill: StoryObj = {
  render: () => (
    <div className="tw:flex tw:items-center tw:gap-3 tw:rounded-full tw:border tw:border-utility-warning-300 tw:bg-utility-warning-50 tw:py-2 tw:pr-2 tw:pl-4">
      <span className="tw:text-sm tw:font-semibold">
        Priya Raman asked you to review v1.1.0
      </span>
      <Button pill color="secondary-warning-outline" size="sm">
        Review
      </Button>
    </div>
  ),
};

export const AsLink: StoryObj = {
  render: () => (
    <div style={{ display: 'flex', flexDirection: 'column', gap: 16 }}>
      <div style={{ display: 'flex', gap: 8, alignItems: 'center' }}>
        <Button
          color="primary"
          href="https://open-metadata.org"
          target="_blank">
          Primary Link
        </Button>
        <Button
          color="secondary"
          href="https://open-metadata.org"
          target="_blank">
          Secondary Link
        </Button>
        <Button
          color="tertiary"
          href="https://open-metadata.org"
          target="_blank">
          Tertiary Link
        </Button>
      </div>
      <div style={{ display: 'flex', gap: 8, alignItems: 'center' }}>
        <Button
          color="primary"
          href="https://open-metadata.org"
          iconLeading={Plus}
          target="_blank">
          With Icon
        </Button>
        <ButtonUtility
          href="https://open-metadata.org"
          icon={Plus}
          target="_blank"
          tooltip="Open link"
        />
      </div>
      <div style={{ display: 'flex', gap: 8, alignItems: 'center' }}>
        <Button isDisabled color="primary" href="https://open-metadata.org">
          Disabled Link
        </Button>
      </div>
    </div>
  ),
};

export const AllVariants: Story = {
  parameters: { theme: 'both' },
  render: () => (
    <div style={{ display: 'flex', flexDirection: 'column', gap: 16 }}>
      <div>
        <h3 style={{ marginBottom: 8, fontSize: 14, fontWeight: 600 }}>
          Colors
        </h3>
        <div style={{ display: 'flex', gap: 8, flexWrap: 'wrap' }}>
          <Button color="primary">Primary</Button>
          <Button color="secondary">Secondary</Button>
          <Button color="tertiary">Tertiary</Button>
        </div>
      </div>
      <div>
        <h3 style={{ marginBottom: 8, fontSize: 14, fontWeight: 600 }}>
          Sizes
        </h3>
        <div style={{ display: 'flex', gap: 8, alignItems: 'center' }}>
          <Button color="primary" size="sm">
            Small
          </Button>
          <Button color="primary" size="md">
            Medium
          </Button>
          <Button color="primary" size="lg">
            Large
          </Button>
        </div>
      </div>
      <div>
        <h3 style={{ marginBottom: 8, fontSize: 14, fontWeight: 600 }}>
          States
        </h3>
        <div style={{ display: 'flex', gap: 8 }}>
          <Button isLoading color="primary">
            Loading
          </Button>
          <Button isDisabled color="primary">
            Disabled
          </Button>
        </div>
      </div>
    </div>
  ),
};
