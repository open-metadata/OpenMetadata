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

import { Button, Card } from '@openmetadata/ui-core-components';
import { useTranslation } from 'react-i18next';
import { useStoreApi } from 'reactflow';
import { Point } from './bpmn.types';
import { AddKind, PALETTE_ITEMS } from './bpmnEdit.constants';

interface ProcessPaletteProps {
  onAdd: (kind: AddKind, at: Point) => void;
}

/** Adds an element at the middle of what the canvas currently shows. */
const ProcessPalette = ({ onAdd }: ProcessPaletteProps) => {
  const { t } = useTranslation();
  const store = useStoreApi();

  const handleAdd = (kind: AddKind) => {
    const {
      width,
      height,
      transform: [x, y, zoom],
    } = store.getState();
    onAdd(kind, { x: (width / 2 - x) / zoom, y: (height / 2 - y) / zoom });
  };

  return (
    <Card
      className="tw:absolute tw:top-3 tw:left-3 tw:z-10 tw:flex tw:max-h-[90%] tw:flex-col tw:overflow-y-auto tw:p-1"
      data-testid="process-palette">
      {PALETTE_ITEMS.map(({ kind, label }) => (
        <Button
          color="tertiary"
          data-testid={`palette-${kind}`}
          key={kind}
          size="sm"
          onPress={() => handleAdd(kind)}>
          {t(label)}
        </Button>
      ))}
    </Card>
  );
};

export default ProcessPalette;
