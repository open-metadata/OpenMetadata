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

import { Box, Button, Typography } from '@openmetadata/ui-core-components';
import {
  ChevronDown,
  ChevronRight,
} from '@openmetadata/ui-core-components/icons';
import { getSchema } from '@tiptap/core';
import VirtualList, { ListRef } from 'rc-virtual-list';
import { FC, useMemo, useRef, useState } from 'react';
import { useTranslation } from 'react-i18next';
import blockEditorExtensionsClassBase from '../../../../../utils/BlockEditorExtensionsClassBase';
import {
  ComparedRow,
  compareInRows,
} from '../../../context-center/ArticlePage/documentDiff.utils';
import { toDocument } from '../../../context-center/ArticlePage/versions.utils';
import {
  BEFORE_CLASS,
  AFTER_CLASS,
  COMPARISON_HEIGHT,
  ESTIMATED_ROW_HEIGHT,
  VIRTUAL_ROW_THRESHOLD,
} from './TextChange.constants';
import ComparedChangeText from './ComparedChangeText';
import { TextChangeProps, TextChangeView } from './TextChange.types';

interface RowProps {
  row: ComparedRow;
  view: TextChangeView;
}

const RowText: FC<RowProps> = ({ row, view }) =>
  view === 'inline' ? (
    <div className="tw:px-3.5 tw:py-1.5">
      <ComparedChangeText text={row.combined} />
    </div>
  ) : (
    <Box className="tw:divide-x tw:divide-secondary">
      <div className={BEFORE_CLASS} data-testid="text-change-before">
        {row.before && <ComparedChangeText text={row.before} />}
      </div>
      <div className={AFTER_CLASS} data-testid="text-change-after">
        {row.after && <ComparedChangeText text={row.after} />}
      </div>
    </Box>
  );

/** Text that stayed the same, folded away until it is asked for. */
const UnchangedRow: FC<
  RowProps & { isOpen: boolean; onToggle: () => void }
> = ({ row, view, isOpen, onToggle }) => {
  const { t } = useTranslation();

  return (
    <>
      <Box className="tw:border-y tw:border-secondary tw:px-3.5 tw:py-1">
        <Button
          aria-expanded={isOpen}
          color="link-gray"
          data-testid="text-change-unchanged"
          iconLeading={isOpen ? ChevronDown : ChevronRight}
          size="sm"
          onPress={onToggle}>
          {t('message.unchanged-blocks', {
            blocks: t('message.block-with-count', { count: row.blockCount }),
          })}
        </Button>
      </Box>
      {isOpen && <RowText row={row} view={view} />}
    </>
  );
};

/** Two texts, side by side or as one, with what changed between them marked. */
const TextChangeDiff: FC<
  TextChangeProps & { view: TextChangeView; label: string }
> = ({ before, after, label, view }) => {
  const { t } = useTranslation();
  const list = useRef<ListRef>(null);
  const [expanded, setExpanded] = useState<Record<string, boolean>>({});
  const rows = useMemo(() => {
    const schema = getSchema(blockEditorExtensionsClassBase.getExtensions());

    return compareInRows(
      toDocument(schema, before),
      toDocument(schema, after)
    ).map((row, index) => ({ ...row, key: `${index}-${row.blockCount}` }));
  }, [after, before]);

  if (!rows.some(({ isChanged }) => isChanged)) {
    return (
      <Box className="tw:px-3.5 tw:py-3">
        <Typography color="secondary" size="text-sm">
          {t('message.no-text-changes')}
        </Typography>
      </Box>
    );
  }

  const renderRow = (row: (typeof rows)[number]) => (
    <div key={row.key}>
      {row.isFarFromChanges ? (
        <UnchangedRow
          isOpen={Boolean(expanded[row.key])}
          row={row}
          view={view}
          onToggle={() =>
            setExpanded((open) => ({ ...open, [row.key]: !open[row.key] }))
          }
        />
      ) : (
        <RowText row={row} view={view} />
      )}
    </div>
  );

  return (
    <div data-testid={`text-change-${view}`}>
      {view === 'split' && (
        <Box className="tw:divide-x tw:divide-secondary">
          {[
            { title: t('label.existing'), className: BEFORE_CLASS },
            { title: t('label.suggested'), className: AFTER_CLASS },
          ].map(({ title, className }) => (
            <div className={className} key={title}>
              <Typography color="secondary" size="text-xs" weight="medium">
                {title}
              </Typography>
            </div>
          ))}
        </Box>
      )}
      {rows.length > VIRTUAL_ROW_THRESHOLD ? (
        <section aria-label={label}>
          <VirtualList
            data={rows}
            data-testid="text-change-scroll"
            height={COMPARISON_HEIGHT}
            itemHeight={ESTIMATED_ROW_HEIGHT}
            itemKey="key"
            ref={list}
            tabIndex={0}
            onKeyDown={(event) => {
              if (event.target !== event.currentTarget || !list.current) {
                return;
              }
              const { y } = list.current.getScrollInfo();
              const positions: Record<string, number> = {
                Home: 0,
                End: Number.MAX_SAFE_INTEGER,
                PageUp: y - COMPARISON_HEIGHT,
                PageDown: y + COMPARISON_HEIGHT,
                ArrowUp: y - ESTIMATED_ROW_HEIGHT,
                ArrowDown: y + ESTIMATED_ROW_HEIGHT,
              };
              if (Object.hasOwn(positions, event.key)) {
                event.preventDefault();
                list.current.scrollTo(positions[event.key]);
              }
            }}>
            {renderRow}
          </VirtualList>
        </section>
      ) : (
        rows.map(renderRow)
      )}
    </div>
  );
};

export default TextChangeDiff;
