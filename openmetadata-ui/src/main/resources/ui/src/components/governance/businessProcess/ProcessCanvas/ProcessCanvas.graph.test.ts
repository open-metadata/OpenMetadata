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
import { toFlowGraph } from './bpmnFlow.utils';
import { parseBpmnXml } from './bpmnParse.utils';
import { resizedShape } from './ProcessCanvas.graph';
import { COLLABORATION_XML } from './ProcessCanvas.mock';

describe('resizedShape', () => {
  it('stores the absolute bounds of a shape resized inside a sub-process, a lane and a pool', () => {
    const result = parseBpmnXml(COLLABORATION_XML);
    if (!result.ok) {
      throw new Error(result.error);
    }
    const { nodes } = toFlowGraph(result.model, result.model.diagrams[0]);

    expect(
      resizedShape('innerTask', { x: 70, y: 40, width: 110, height: 90 }, nodes)
    ).toEqual({
      id: 'innerTask',
      bounds: { x: 210, y: 170, width: 110, height: 90 },
    });
  });
});
