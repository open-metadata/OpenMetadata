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
import { act, renderHook } from '@testing-library/react';
import { useContextCenterMenuStore } from '../../../../hooks/useContextCenterMenuStore';
import { PageHierarchy } from '../../../../interface/knowledge-center.interface';
import { usePageName } from './usePageName';

const page = (name: string, displayName?: string) =>
  ({ displayName, fullyQualifiedName: name, name } as PageHierarchy);

const typeTitle = (fqn: string, title: string) =>
  act(() => useContextCenterMenuStore.getState().setTypedTitle(fqn, title));

describe('usePageName', () => {
  beforeEach(() => useContextCenterMenuStore.getState().clearTypedTitle());

  it('follows the title of the open article as it is typed, and no other', () => {
    const open = renderHook(() => usePageName(page('refunds', 'Refunds')));
    const other = renderHook(() => usePageName(page('limits', 'Limits')));

    typeTitle('refunds', 'Refund rules');

    expect(open.result.current).toBe('Refund rules');
    expect(other.result.current).toBe('Limits');
  });

  it('shows a later rename once the typed title has been saved', () => {
    const { result, rerender } = renderHook(usePageName, {
      initialProps: page('refunds', 'Refunds'),
    });
    typeTitle('refunds', 'Refund rules');

    rerender(page('refunds', 'Refund rules'));
    rerender(page('refunds', 'Renamed elsewhere'));

    expect(result.current).toBe('Renamed elsewhere');
  });

  it('keeps the typed title when another page without a title is in the menu', () => {
    const open = renderHook(() => usePageName(page('refunds', 'Refunds')));
    typeTitle('refunds', 'Refund rules');

    renderHook(() => usePageName(page('limits')));

    expect(open.result.current).toBe('Refund rules');
  });

  it('calls an article without a title untitled', () => {
    const { result } = renderHook(() => usePageName(page('refunds', '')));

    expect(result.current).toBe('label.untitled');
  });
});
