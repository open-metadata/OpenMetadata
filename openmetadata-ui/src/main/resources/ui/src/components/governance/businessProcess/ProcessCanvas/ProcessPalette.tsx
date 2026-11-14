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

import { Input, Tooltip, Typography } from '@openmetadata/ui-core-components';
import { Search } from '@openmetadata/ui-core-components/icons';
import { DragEvent, useMemo, useState } from 'react';
import { useTranslation } from 'react-i18next';
import { AddKind, PaletteItem, PALETTE_GROUPS } from './bpmnEdit.constants';
import PaletteIcon from './PaletteIcon';
import { filterPalette, paletteGlyph } from './ProcessPalette.utils';

export const PALETTE_DRAG_TYPE = 'application/x-bpmn-kind';

interface ProcessPaletteProps {
  onAdd: (kind: AddKind) => void;
}

const PaletteEntry = ({
  item,
  onAdd,
}: {
  item: PaletteItem;
  onAdd: ProcessPaletteProps['onAdd'];
}) => {
  const { t } = useTranslation();
  const handleDragStart = (event: DragEvent<HTMLButtonElement>) => {
    event.dataTransfer.setData(PALETTE_DRAG_TYPE, item.kind);
    event.dataTransfer.effectAllowed = 'copy';
  };

  return (
    // Native button: react-aria's Button drops `draggable`, and the entry is both a click and a drag source.
    <Tooltip
      excludeTriggerFromTabOrder
      title={t('message.bpmn-palette-entry-hint')}
      triggerClassName="tw:block">
      <button
        draggable
        className={`tw:flex tw:w-full tw:cursor-grab tw:items-center tw:gap-2.5 tw:rounded-lg tw:p-1.5 tw:text-left
          tw:outline-focus-ring tw:hover:bg-secondary tw:focus-visible:outline-2 tw:focus-visible:outline-offset-2`}
        data-testid={`palette-${item.kind}`}
        type="button"
        onClick={() => onAdd(item.kind)}
        onDragStart={handleDragStart}>
        <span className="tw:flex tw:size-8 tw:shrink-0 tw:items-center tw:justify-center tw:rounded-lg tw:border tw:border-secondary tw:bg-primary">
          <PaletteIcon glyph={paletteGlyph(item.kind)} />
        </span>
        <span className="tw:flex tw:min-w-0 tw:flex-col">
          <span className="tw:text-sm tw:leading-[normal] tw:font-medium tw:text-secondary">
            {t(item.label)}
          </span>
          <Typography
            ellipsis
            as="span"
            className="tw:leading-[normal]"
            color="quaternary"
            size="text-xs">
            {t(item.hint)}
          </Typography>
        </span>
      </button>
    </Tooltip>
  );
};

/** The element list on the left of the canvas: click adds at the view center, drag drops where released. */
const ProcessPalette = ({ onAdd }: ProcessPaletteProps) => {
  const { t } = useTranslation();
  const [query, setQuery] = useState('');
  const groups = useMemo(
    () => filterPalette(PALETTE_GROUPS, query, t),
    [query, t]
  );

  return (
    <aside
      aria-label={t('label.palette')}
      className="tw:flex tw:w-[clamp(196px,18vw,232px)] tw:shrink-0 tw:flex-col tw:border-r tw:border-secondary tw:bg-primary"
      data-testid="process-palette">
      <div className="tw:px-3.5 tw:pt-3.5 tw:pb-2.5">
        <Input
          aria-label={t('label.search-elements')}
          autoComplete="off"
          icon={Search}
          inputDataTestId="process-palette-search"
          placeholder={t('label.search-elements')}
          value={query}
          onChange={setQuery}
        />
      </div>
      <div className="tw:flex tw:min-h-0 tw:flex-1 tw:flex-col tw:gap-3.5 tw:overflow-y-auto tw:px-2.5 tw:pb-3.5">
        {groups.map((group) => (
          <section
            aria-label={t(group.title)}
            className="tw:flex tw:flex-col tw:gap-0.5"
            key={group.title}>
            {/* not-prose: Typography wraps a heading in .prose, whose h3 size and colour
                would override the props. */}
            <Typography
              as="h3"
              className="not-prose tw:m-0 tw:px-1.5 tw:pt-1.5 tw:pb-1 tw:leading-[normal]"
              color="secondary"
              size="text-xs"
              weight="semibold">
              {t(group.title)}
            </Typography>
            {group.items.map((item) => (
              <PaletteEntry item={item} key={item.kind} onAdd={onAdd} />
            ))}
          </section>
        ))}
      </div>
    </aside>
  );
};

export default ProcessPalette;
