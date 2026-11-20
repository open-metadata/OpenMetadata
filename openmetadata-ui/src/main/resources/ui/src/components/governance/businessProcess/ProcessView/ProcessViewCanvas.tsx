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

import { noop } from 'lodash';
import { lazy, useMemo } from 'react';
import { BusinessProcessLinks } from '../../../../generated/api/data/businessProcessLinks';
import withSuspenseFallback, {
  TAB_CONTENT_FALLBACK,
} from '../../../AppRouter/withSuspenseFallback';
import BusinessProcessEmpty from '../BusinessProcessDiagram/BusinessProcessEmpty';
import { LinkedDataLegend } from '../ProcessCanvas/LinkedDataMark';
import { countLinksByElement } from '../ProcessDesigner/ProcessDesigner.utils';
import { LinkedAsset, marksByElement } from './linkedAssets.utils';

const ProcessCanvas = withSuspenseFallback(
  lazy(() => import('../ProcessCanvas/ProcessCanvas')),
  TAB_CONTENT_FALLBACK
);

interface ProcessViewCanvasProps {
  xml?: string;
  links?: BusinessProcessLinks;
  assets?: readonly LinkedAsset[];
  selectedId?: string;
  onSelect: (elementId?: string) => void;
}

/** The diagram read-only, each step ringed by the health of the data it links; or the empty state. */
const ProcessViewCanvas = ({
  xml,
  links,
  assets,
  selectedId,
  onSelect,
}: ProcessViewCanvasProps) => {
  const marks = useMemo(() => marksByElement(assets ?? []), [assets]);
  const linkCounts = useMemo(() => countLinksByElement(links), [links]);

  return (
    <div className="tw:relative tw:min-w-0" data-testid="process-view-canvas">
      {xml ? (
        <>
          <ProcessCanvas
            linkCounts={linkCounts}
            linkedData={marks}
            selectedElementId={selectedId}
            xml={xml}
            onSelectElement={onSelect}
          />
          <LinkedDataLegend />
        </>
      ) : (
        <BusinessProcessEmpty
          canEdit={false}
          onDraw={noop}
          onSelectFile={noop}
        />
      )}
    </div>
  );
};

export default ProcessViewCanvas;
