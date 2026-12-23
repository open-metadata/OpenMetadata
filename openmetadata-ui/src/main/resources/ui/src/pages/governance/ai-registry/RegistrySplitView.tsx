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

import { Box, ButtonUtility, Card } from '@openmetadata/ui-core-components';
import { ChevronDown, ChevronUp } from '@openmetadata/ui-core-components/icons';
import classNames from 'classnames';
import type { ComponentType, ReactNode } from 'react';
import {
  Header,
  ListBox,
  ListBoxItem,
  ListBoxSection,
} from 'react-aria-components';

export interface RegistrySplitItem {
  id: string;
  // Consecutive items with the same group share one strip above them.
  group?: string;
  icon: ComponentType<{ className?: string }>;
  iconLabel?: string;
  tile: string;
  title: string;
  subtitle?: string;
  end?: string;
  endNote?: string;
}

interface RegistrySplitViewProps {
  label: string;
  header: ReactNode;
  items: RegistrySplitItem[];
  selectedId: string;
  onSelect: (id: string) => void;
  title: string;
  badge?: ReactNode;
  subtitle?: string;
  previousLabel: string;
  nextLabel: string;
  children: ReactNode;
}

const MONO = 'tw:font-mono';

function groupItems(items: RegistrySplitItem[]) {
  const groups: { name?: string; items: RegistrySplitItem[] }[] = [];
  items.forEach((item) => {
    const last = groups[groups.length - 1];
    if (last && last.name === item.group) {
      last.items.push(item);
    } else {
      groups.push({ name: item.group, items: [item] });
    }
  });

  return groups;
}

function SplitRow({ item }: { item: RegistrySplitItem }) {
  const Icon = item.icon;

  return (
    <ListBoxItem
      className={({ isSelected, isFocusVisible }) =>
        classNames(
          'tw:flex tw:min-h-16 tw:cursor-pointer tw:items-center tw:gap-3 tw:border-b tw:border-secondary tw:px-5 tw:py-2.5 tw:text-sm tw:outline-none tw:transition-colors',
          isSelected ? 'tw:bg-brand-primary' : 'tw:hover:bg-secondary',
          {
            'tw:outline-2 tw:-outline-offset-2 tw:outline-focus-ring':
              isFocusVisible,
          }
        )
      }
      id={item.id}
      textValue={[item.title, item.subtitle, item.endNote]
        .filter(Boolean)
        .join(' ')}>
      <span
        aria-hidden={item.iconLabel ? undefined : true}
        aria-label={item.iconLabel}
        className={`tw:flex tw:size-8 tw:shrink-0 tw:items-center tw:justify-center tw:rounded-lg ${item.tile}`}
        role={item.iconLabel ? 'img' : undefined}>
        <Icon className="tw:size-4" />
      </span>
      <span className="tw:min-w-0 tw:flex-1">
        <span className="tw:block tw:truncate tw:font-medium tw:text-primary tw:tabular-nums">
          {item.title}
        </span>
        {item.subtitle && (
          <span className="tw:block tw:truncate tw:text-xs tw:text-tertiary">
            {item.subtitle}
          </span>
        )}
      </span>
      <span className="tw:flex tw:shrink-0 tw:flex-col tw:items-end tw:text-secondary tw:tabular-nums">
        {item.end && <span>{item.end}</span>}
        {item.endNote && (
          <span className={`tw:text-xs tw:text-quaternary ${MONO}`}>
            {item.endNote}
          </span>
        )}
      </span>
    </ListBoxItem>
  );
}

export default function RegistrySplitView({
  label,
  header,
  items,
  selectedId,
  onSelect,
  title,
  badge,
  subtitle,
  previousLabel,
  nextLabel,
  children,
}: RegistrySplitViewProps) {
  const index = items.findIndex((item) => item.id === selectedId);
  const previous = items[index - 1];
  const next = items[index + 1];

  return (
    <Card className="tw:@container tw:shadow-xs" size="sm">
      <Box className="tw:@max-[800px]:flex-col" direction="row">
        <div className="tw:w-80 tw:shrink-0 tw:border-r tw:border-secondary tw:@max-[800px]:w-full tw:@max-[800px]:border-r-0">
          <Box
            align="center"
            className="tw:h-18 tw:border-b tw:border-secondary tw:px-5"
            gap={2}>
            {header}
          </Box>
          <ListBox
            disallowEmptySelection
            aria-label={label}
            selectedKeys={[selectedId]}
            selectionMode="single"
            onSelectionChange={(keys) => {
              const [key] = [...keys];
              if (key != null) {
                onSelect(String(key));
              }
            }}>
            {groupItems(items).map((group) =>
              group.name ? (
                <ListBoxSection
                  id={`${group.name}-${group.items[0].id}`}
                  key={`${group.name}-${group.items[0].id}`}>
                  <Header className="tw:truncate tw:border-b tw:border-secondary tw:bg-secondary tw:px-5 tw:text-xs/[35px] tw:font-medium tw:text-tertiary">
                    {group.name}
                  </Header>
                  {group.items.map((item) => (
                    <SplitRow item={item} key={item.id} />
                  ))}
                </ListBoxSection>
              ) : (
                group.items.map((item) => (
                  <SplitRow item={item} key={item.id} />
                ))
              )
            )}
          </ListBox>
        </div>
        <section aria-label={title} className="tw:min-w-0 tw:flex-1">
          <Box
            align="center"
            className="tw:h-18 tw:border-b tw:border-secondary tw:pr-4 tw:pl-6"
            gap={2}>
            <div className="tw:min-w-0 tw:flex-1">
              <Box align="center" gap={2}>
                <h2 className="tw:m-0 tw:truncate tw:text-lg tw:font-semibold tw:text-primary">
                  {title}
                </h2>
                {badge}
              </Box>
              {subtitle && (
                <p
                  className={`tw:m-0 tw:truncate tw:text-xs tw:text-tertiary ${MONO}`}>
                  {subtitle}
                </p>
              )}
            </div>
            <ButtonUtility
              color="tertiary"
              icon={ChevronUp}
              isDisabled={!previous}
              size="sm"
              tooltip={previousLabel}
              onClick={() => previous && onSelect(previous.id)}
            />
            <ButtonUtility
              color="tertiary"
              icon={ChevronDown}
              isDisabled={!next}
              size="sm"
              tooltip={nextLabel}
              onClick={() => next && onSelect(next.id)}
            />
          </Box>
          <div className="tw:px-6 tw:pt-5 tw:pb-6">{children}</div>
        </section>
      </Box>
    </Card>
  );
}
