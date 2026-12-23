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
import { getTracedNodeIds } from './LineageProvider.utils';

const nodes = ['a', 'b', 'c', 'd', 'e', 'x'].map((id) => ({ id }));

describe('getTracedNodeIds', () => {
  it('collects upstream and downstream chains but not siblings', () => {
    // a -> b -> c -> d, and e -> c: tracing b reaches a, c, d, not e.
    const edges = [
      { source: 'a', target: 'b' },
      { source: 'b', target: 'c' },
      { source: 'c', target: 'd' },
      { source: 'e', target: 'c' },
    ];

    expect(getTracedNodeIds('b', nodes, edges)).toEqual(
      new Set(['a', 'b', 'c', 'd'])
    );
  });

  it('terminates on cycles and tolerates duplicate edges', () => {
    const edges = [
      { source: 'a', target: 'b' },
      { source: 'a', target: 'b' },
      { source: 'b', target: 'c' },
      { source: 'c', target: 'a' },
    ];

    expect(getTracedNodeIds('a', nodes, edges)).toEqual(
      new Set(['a', 'b', 'c'])
    );
  });

  it('walks downstream past nodes the upstream walk already reached', () => {
    // a -> b -> c -> a is a cycle; b -> d hangs off it downstream of a.
    const edges = [
      { source: 'a', target: 'b' },
      { source: 'b', target: 'c' },
      { source: 'c', target: 'a' },
      { source: 'b', target: 'd' },
    ];

    expect(getTracedNodeIds('a', nodes, edges)).toEqual(
      new Set(['a', 'b', 'c', 'd'])
    );
  });

  it('ignores edges to nodes that are not drawn', () => {
    const edges = [
      { source: 'a', target: 'missing' },
      { source: 'missing', target: 'd' },
    ];

    expect(getTracedNodeIds('a', nodes, edges)).toEqual(new Set(['a']));
  });
});
