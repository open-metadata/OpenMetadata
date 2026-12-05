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
import type { Meta, StoryObj } from '@storybook/react';
import { type ReactNode, useState } from 'react';
import {
  SlideoutMenu,
  type SlideoutMenuVariant,
} from '../components/application/slideout-menus/slideout-menu';
import { Button } from '../components/base/buttons/button';
import { ButtonUtility } from '../components/base/buttons/button-utility';
import { Card } from '../components/base/card/card';
import { Dropdown } from '../components/base/dropdown/dropdown';
import { Input } from '../components/base/input/input';
import {
  RadioButton,
  RadioGroup,
} from '../components/base/radio-buttons/radio-buttons';
import { Select } from '../components/base/select/select';
import { SelectItem } from '../components/base/select/select-item';
import { TextArea } from '../components/base/textarea/textarea';
import { FeaturedIcon } from '../components/foundations/featured-icon/featured-icon';
import { Typography } from '../components/foundations/typography';
import {
  BookOpen01,
  Lightbulb01,
  Lock01,
  MessageChatSquare,
  RefreshCw01,
  Table,
} from '../icons';

const meta = {
  title: 'Components/SlideoutMenu',
  component: SlideoutMenu,
  parameters: {
    layout: 'centered',
  },
  tags: ['autodocs'],
} satisfies Meta<typeof SlideoutMenu>;

export default meta;
type Story = StoryObj;

export const Default: Story = {
  render: () => (
    <SlideoutMenu.Trigger>
      <Button color="secondary">Open Panel</Button>
      <SlideoutMenu>
        <SlideoutMenu.Header onClose={() => {}}>
          <h2 className="tw:text-lg tw:font-semibold tw:text-primary">
            Panel Title
          </h2>
          <p className="tw:text-sm tw:text-tertiary tw:mt-1">
            A brief description of this panel.
          </p>
        </SlideoutMenu.Header>
        <SlideoutMenu.Content>
          <p className="tw:text-sm tw:text-secondary">
            This is the main content area of the slideout panel. You can place
            any content here.
          </p>
        </SlideoutMenu.Content>
      </SlideoutMenu>
    </SlideoutMenu.Trigger>
  ),
};

export const WithFooter: Story = {
  render: () => (
    <SlideoutMenu.Trigger>
      <Button color="primary">Open with Footer</Button>
      <SlideoutMenu>
        {({ close }) => (
          <>
            <SlideoutMenu.Header onClose={close}>
              <h2 className="tw:text-lg tw:font-semibold tw:text-primary">
                Edit Details
              </h2>
              <p className="tw:text-sm tw:text-tertiary tw:mt-1">
                Make changes and save when done.
              </p>
            </SlideoutMenu.Header>
            <SlideoutMenu.Content>
              <div className="tw:flex tw:flex-col tw:gap-4">
                <div className="tw:flex tw:flex-col tw:gap-1">
                  <label className="tw:text-sm tw:font-medium tw:text-secondary">
                    Name
                  </label>
                  <input
                    className="tw:w-full tw:rounded-lg tw:border tw:border-primary tw:px-3 tw:py-2 tw:text-sm tw:text-primary tw:outline-hidden tw:focus:border-brand"
                    defaultValue="My Dataset"
                    type="text"
                  />
                </div>
                <div className="tw:flex tw:flex-col tw:gap-1">
                  <label className="tw:text-sm tw:font-medium tw:text-secondary">
                    Description
                  </label>
                  <textarea
                    className="tw:w-full tw:rounded-lg tw:border tw:border-primary tw:px-3 tw:py-2 tw:text-sm tw:text-primary tw:outline-hidden tw:resize-none tw:focus:border-brand"
                    defaultValue="A sample dataset for demonstration purposes."
                    rows={4}
                  />
                </div>
              </div>
            </SlideoutMenu.Content>
            <SlideoutMenu.Footer>
              <div className="tw:flex tw:justify-end tw:gap-3">
                <Button color="secondary" size="sm" onPress={close}>
                  Cancel
                </Button>
                <Button color="primary" size="sm" onPress={close}>
                  Save Changes
                </Button>
              </div>
            </SlideoutMenu.Footer>
          </>
        )}
      </SlideoutMenu>
    </SlideoutMenu.Trigger>
  ),
};

export const WithRichContent: Story = {
  render: () => (
    <SlideoutMenu.Trigger>
      <Button color="secondary">View Details</Button>
      <SlideoutMenu>
        {({ close }) => (
          <>
            <SlideoutMenu.Header onClose={close}>
              <h2 className="tw:text-lg tw:font-semibold tw:text-primary">
                Table: orders
              </h2>
              <p className="tw:text-sm tw:text-tertiary tw:mt-1">
                Schema: public · Database: analytics_db
              </p>
            </SlideoutMenu.Header>
            <SlideoutMenu.Content>
              <div className="tw:flex tw:flex-col tw:gap-6">
                <section className="tw:flex tw:flex-col tw:gap-2">
                  <h3 className="tw:text-sm tw:font-semibold tw:text-primary">
                    Description
                  </h3>
                  <p className="tw:text-sm tw:text-secondary">
                    Contains all customer orders including order status, totals,
                    and timestamps.
                  </p>
                </section>
                <section className="tw:flex tw:flex-col tw:gap-2">
                  <h3 className="tw:text-sm tw:font-semibold tw:text-primary">
                    Columns
                  </h3>
                  <div className="tw:flex tw:flex-col tw:divide-y tw:divide-[var(--color-border-secondary)]">
                    {[
                      { name: 'order_id', type: 'BIGINT', desc: 'Primary key' },
                      {
                        name: 'customer_id',
                        type: 'BIGINT',
                        desc: 'FK to customers table',
                      },
                      { name: 'status', type: 'VARCHAR', desc: 'Order status' },
                      {
                        name: 'total_amount',
                        type: 'DECIMAL',
                        desc: 'Total order value',
                      },
                      {
                        name: 'created_at',
                        type: 'TIMESTAMP',
                        desc: 'Order creation time',
                      },
                    ].map((col) => (
                      <div
                        className="tw:flex tw:items-start tw:gap-3 tw:py-3"
                        key={col.name}>
                        <span className="tw:font-mono tw:text-sm tw:text-primary tw:w-28 tw:shrink-0">
                          {col.name}
                        </span>
                        <span className="tw:text-xs tw:text-tertiary tw:bg-secondary tw:rounded tw:px-1.5 tw:py-0.5 tw:shrink-0">
                          {col.type}
                        </span>
                        <span className="tw:text-sm tw:text-secondary">
                          {col.desc}
                        </span>
                      </div>
                    ))}
                  </div>
                </section>
                <section className="tw:flex tw:flex-col tw:gap-2">
                  <h3 className="tw:text-sm tw:font-semibold tw:text-primary">
                    Tags
                  </h3>
                  <div className="tw:flex tw:flex-wrap tw:gap-2">
                    {['PII', 'Sensitive', 'Orders'].map((tag) => (
                      <span
                        className="tw:rounded-full tw:border tw:border-primary tw:px-3 tw:py-0.5 tw:text-xs tw:font-medium tw:text-secondary"
                        key={tag}>
                        {tag}
                      </span>
                    ))}
                  </div>
                </section>
              </div>
            </SlideoutMenu.Content>
            <SlideoutMenu.Footer>
              <div className="tw:flex tw:justify-end">
                <Button color="secondary" size="sm" onPress={close}>
                  Close
                </Button>
              </div>
            </SlideoutMenu.Footer>
          </>
        )}
      </SlideoutMenu>
    </SlideoutMenu.Trigger>
  ),
};

export const CustomWidth: Story = {
  render: () => (
    <div className="tw:flex tw:gap-4">
      <SlideoutMenu.Trigger>
        <Button color="secondary" size="sm">
          Narrow (320px)
        </Button>
        <SlideoutMenu width={320}>
          {({ close }) => (
            <>
              <SlideoutMenu.Header onClose={close}>
                <h2 className="tw:text-lg tw:font-semibold tw:text-primary">
                  Narrow Panel
                </h2>
              </SlideoutMenu.Header>
              <SlideoutMenu.Content>
                <p className="tw:text-sm tw:text-secondary">
                  This panel is 320px wide.
                </p>
              </SlideoutMenu.Content>
            </>
          )}
        </SlideoutMenu>
      </SlideoutMenu.Trigger>

      <SlideoutMenu.Trigger>
        <Button color="secondary" size="sm">
          Wide (640px)
        </Button>
        <SlideoutMenu width={640}>
          {({ close }) => (
            <>
              <SlideoutMenu.Header onClose={close}>
                <h2 className="tw:text-lg tw:font-semibold tw:text-primary">
                  Wide Panel
                </h2>
              </SlideoutMenu.Header>
              <SlideoutMenu.Content>
                <p className="tw:text-sm tw:text-secondary">
                  This panel is 640px wide.
                </p>
              </SlideoutMenu.Content>
            </>
          )}
        </SlideoutMenu>
      </SlideoutMenu.Trigger>

      <SlideoutMenu.Trigger>
        <Button color="secondary" size="sm">
          CSS value (50vw)
        </Button>
        <SlideoutMenu width="50vw">
          {({ close }) => (
            <>
              <SlideoutMenu.Header onClose={close}>
                <h2 className="tw:text-lg tw:font-semibold tw:text-primary">
                  Half Viewport
                </h2>
              </SlideoutMenu.Header>
              <SlideoutMenu.Content>
                <p className="tw:text-sm tw:text-secondary">
                  This panel is 50vw wide.
                </p>
              </SlideoutMenu.Content>
            </>
          )}
        </SlideoutMenu>
      </SlideoutMenu.Trigger>
    </div>
  ),
};

export const WithRenderProps: Story = {
  render: () => (
    <SlideoutMenu.Trigger>
      <Button color="secondary">Render Props Pattern</Button>
      <SlideoutMenu>
        {({ close, isEntering, isExiting }) => (
          <>
            <SlideoutMenu.Header onClose={close}>
              <h2 className="tw:text-lg tw:font-semibold tw:text-primary">
                Render Props
              </h2>
              <p className="tw:text-sm tw:text-tertiary tw:mt-1">
                State:{' '}
                {isEntering ? 'entering' : isExiting ? 'exiting' : 'open'}
              </p>
            </SlideoutMenu.Header>
            <SlideoutMenu.Content>
              <p className="tw:text-sm tw:text-secondary">
                The SlideoutMenu supports a render-props pattern, giving you
                access to{' '}
                <code className="tw:font-mono tw:text-xs tw:bg-secondary tw:rounded tw:px-1">
                  close
                </code>
                ,{' '}
                <code className="tw:font-mono tw:text-xs tw:bg-secondary tw:rounded tw:px-1">
                  isEntering
                </code>
                , and{' '}
                <code className="tw:font-mono tw:text-xs tw:bg-secondary tw:rounded tw:px-1">
                  isExiting
                </code>{' '}
                animation states from the children function.
              </p>
            </SlideoutMenu.Content>
            <SlideoutMenu.Footer>
              <Button color="primary" size="sm" onPress={close}>
                Done
              </Button>
            </SlideoutMenu.Footer>
          </>
        )}
      </SlideoutMenu>
    </SlideoutMenu.Trigger>
  ),
};

const CLASSIFICATIONS = [
  { id: 'pii', label: 'PII' },
  { id: 'tier', label: 'Tier' },
  { id: 'certification', label: 'Certification' },
];

export const WithSelect: Story = {
  render: () => (
    <SlideoutMenu.Trigger>
      <Button color="secondary">Open with Select</Button>
      <SlideoutMenu>
        {({ close }) => (
          <>
            <SlideoutMenu.Header onClose={close}>
              <h2 className="tw:text-lg tw:font-semibold tw:text-primary">
                Classification
              </h2>
            </SlideoutMenu.Header>
            <SlideoutMenu.Content>
              <Select
                items={CLASSIFICATIONS}
                label="Classification"
                placeholder="Select a classification">
                {(item) => (
                  <Select.Item
                    id={item.id}
                    key={item.id}
                    textValue={item.label}>
                    {item.label}
                  </Select.Item>
                )}
              </Select>
            </SlideoutMenu.Content>
          </>
        )}
      </SlideoutMenu>
    </SlideoutMenu.Trigger>
  ),
};

// ---- Creation drawer (side drawer guide): `variant="floating" | "attached"` ----

const TABLES = [
  { id: 'orders', label: 'ecommerce.orders' },
  { id: 'customers', label: 'ecommerce.customers' },
];

const PERMISSIONS = [
  { id: 'read', label: 'Read' },
  { id: 'write', label: 'Write' },
  { id: 'admin', label: 'Admin' },
];

const AccessRequestFields = () => (
  <>
    <Select
      isRequired
      items={TABLES}
      label="Dataset"
      placeholder="Pick a table">
      {(item) => <SelectItem id={item.id}>{item.label}</SelectItem>}
    </Select>
    <RadioGroup defaultValue="full" label="Access type">
      <RadioButton
        hint="Every column in the table."
        label="Full table"
        value="full"
      />
      <RadioButton
        hint="Only the columns you pick."
        label="Column level"
        value="column"
      />
      <RadioButton
        hint="Sensitive values stay hidden."
        label="Masked"
        value="masked"
      />
    </RadioGroup>
    <Select
      defaultSelectedKey="read"
      items={PERMISSIONS}
      label="Permission level">
      {(item) => <SelectItem id={item.id}>{item.label}</SelectItem>}
    </Select>
    <TextArea
      isRequired
      hint="Say what you will build and who it is for."
      label="Reason for access"
      placeholder="e.g. Weekly revenue dashboard for the finance team"
      rows={4}
    />
  </>
);

interface CreationDrawerDemoProps {
  triggerLabel: string;
  variant: SlideoutMenuVariant;
  icon?: typeof Lock01;
  title?: string;
  subtitle?: string;
  headerActions?: ReactNode;
  aside?: ReactNode;
  children?: ReactNode;
}

const CreationDrawerDemo = ({
  triggerLabel,
  variant,
  icon = Lock01,
  title = 'Request data access',
  subtitle = 'Ask the data owner for access to a dataset',
  headerActions,
  aside,
  children,
}: CreationDrawerDemoProps) => {
  const [isOpen, setIsOpen] = useState(false);
  const close = () => setIsOpen(false);

  return (
    <>
      <Button onPress={() => setIsOpen(true)}>{triggerLabel}</Button>
      <SlideoutMenu
        aria-labelledby="creation-drawer-title"
        isOpen={isOpen}
        variant={variant}
        width={aside ? 980 : undefined}
        onOpenChange={setIsOpen}>
        <SlideoutMenu.Header onClose={close}>
          <FeaturedIcon color="gray" icon={icon} size="sm" theme="modern" />
          <div className="tw:flex tw:min-w-0 tw:flex-1 tw:flex-col">
            <Typography
              id="creation-drawer-title"
              size="text-md"
              weight="medium">
              {title}
            </Typography>
            <Typography ellipsis as="p" color="secondary" size="text-sm">
              {subtitle}
            </Typography>
          </div>
          {headerActions}
        </SlideoutMenu.Header>
        <SlideoutMenu.Content>
          {children ?? <AccessRequestFields />}
        </SlideoutMenu.Content>
        <SlideoutMenu.Footer>
          <div className="tw:min-w-0 tw:flex-1">
            <Typography ellipsis as="p" color="quaternary" size="text-xs">
              Add a reason to continue
            </Typography>
          </div>
          <Button color="secondary" onPress={close}>
            Cancel
          </Button>
          <Button onPress={close}>Request access</Button>
        </SlideoutMenu.Footer>
      </SlideoutMenu>
    </>
  );
};

/** Creation drawer default: inset 12px, radius 16, light scrim. A scrim click does not close it. */
export const Floating: Story = {
  render: () => (
    <CreationDrawerDemo
      triggerLabel="Open floating drawer"
      variant="floating"
    />
  ),
};

/** Docked edge to edge over the dark scrim, for long or multi-step forms. */
export const Attached: Story = {
  render: () => (
    <CreationDrawerDemo
      triggerLabel="Open attached drawer"
      variant="attached"
    />
  ),
};

/** Hint toggle and ⋯ menu sit before the built-in close button. */
export const FloatingWithHeaderActions: Story = {
  render: () => {
    const HeaderActionsDemo = () => {
      const [hints, setHints] = useState(true);

      return (
        <CreationDrawerDemo
          headerActions={
            <div className="tw:flex tw:items-center tw:gap-1">
              <ButtonUtility
                color="tertiary"
                icon={Lightbulb01}
                isSelected={hints}
                size="lg"
                tooltip="Show hints"
                onPress={() => setHints((value) => !value)}
              />
              <Dropdown.Root>
                <Dropdown.DotsButton />
                <Dropdown.Popover>
                  <Dropdown.Menu aria-label="More actions">
                    <Dropdown.Item icon={RefreshCw01} label="Reset form" />
                    <Dropdown.Item
                      icon={BookOpen01}
                      label="View documentation"
                    />
                    <Dropdown.Item
                      icon={MessageChatSquare}
                      label="Send feedback"
                    />
                  </Dropdown.Menu>
                </Dropdown.Popover>
              </Dropdown.Root>
            </div>
          }
          triggerLabel="Open with header actions"
          variant="floating"
        />
      );
    };

    return <HeaderActionsDemo />;
  },
};

/** Header and footer shadows appear while the body hides content above or below. */
export const FloatingLongForm: Story = {
  render: () => (
    <CreationDrawerDemo triggerLabel="Open long form" variant="floating">
      <AccessRequestFields />
      {Array.from({ length: 8 }, (_, index) => (
        <Input
          key={index}
          label={`Extra field ${index + 1}`}
          placeholder="Optional"
        />
      ))}
    </CreationDrawerDemo>
  ),
};

/** A docked hint panel beside the form; the drawer widens to 980px while it shows. */
export const FloatingWithDockedHint: Story = {
  render: () => {
    const DockedHintDemo = () => {
      const [hints, setHints] = useState(true);
      const [isOpen, setIsOpen] = useState(false);
      const close = () => setIsOpen(false);

      return (
        <>
          <Button onPress={() => setIsOpen(true)}>Open with docked hint</Button>
          <SlideoutMenu
            aria-labelledby="docked-hint-title"
            className={({ isEntering, isExiting }) =>
              !isEntering && !isExiting
                ? 'tw:transition-[max-width] tw:duration-240'
                : undefined
            }
            isOpen={isOpen}
            variant="floating"
            width={hints ? 980 : 560}
            onOpenChange={setIsOpen}>
            <SlideoutMenu.Header onClose={close}>
              <FeaturedIcon
                color="gray"
                icon={Table}
                size="sm"
                theme="modern"
              />
              <div className="tw:flex tw:min-w-0 tw:flex-1 tw:flex-col">
                <Typography
                  id="docked-hint-title"
                  size="text-md"
                  weight="medium">
                  Add test case
                </Typography>
                <Typography ellipsis as="p" color="secondary" size="text-sm">
                  Check data quality on a table or column
                </Typography>
              </div>
              <ButtonUtility
                color="tertiary"
                icon={Lightbulb01}
                isSelected={hints}
                size="lg"
                tooltip="Show hints"
                onPress={() => setHints((value) => !value)}
              />
            </SlideoutMenu.Header>
            <SlideoutMenu.Content className="tw:flex-row tw:gap-0 tw:p-0 tw:md:px-0">
              <div className="tw:flex tw:min-w-0 tw:flex-1 tw:flex-col tw:gap-6 tw:overflow-y-auto tw:p-6">
                <AccessRequestFields />
              </div>
              {hints && (
                <aside className="tw:hidden tw:w-105 tw:shrink-0 tw:flex-col tw:overflow-y-auto tw:border-l tw:border-secondary tw:bg-secondary tw:py-5 tw:pr-5 tw:pl-4 tw:md:flex">
                  <Card>
                    <Card.Header title="ecommerce.orders" />
                    <Card.Content>
                      <Typography as="p" color="secondary" size="text-sm">
                        Customer orders placed through the storefront. 13
                        columns, refreshed hourly. Owned by the Commerce team.
                      </Typography>
                    </Card.Content>
                  </Card>
                </aside>
              )}
            </SlideoutMenu.Content>
            <SlideoutMenu.Footer>
              <Button className="tw:ml-auto" color="secondary" onPress={close}>
                Cancel
              </Button>
              <Button onPress={close}>Create test case</Button>
            </SlideoutMenu.Footer>
          </SlideoutMenu>
        </>
      );
    };

    return <DockedHintDemo />;
  },
};
