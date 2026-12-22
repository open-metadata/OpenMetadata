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
import { renderHook } from '@testing-library/react';
import { ReactNode } from 'react';
import { MemoryRouter } from 'react-router-dom';
import { useRouterHref } from './useRouterHref';

const hrefIn = (href: string) => {
  const wrapper = ({ children }: { children: ReactNode }) => (
    <MemoryRouter basename="/app" initialEntries={['/app/table/orders']}>
      {children}
    </MemoryRouter>
  );

  return renderHook(() => useRouterHref(href), { wrapper }).result.current;
};

describe('useRouterHref', () => {
  it('prefixes an app path with the router basename', () => {
    expect(hrefIn('/explore')).toBe('/app/explore');
  });

  it.each([
    'https://example.com/table/source',
    '//cdn.example.com/a.png',
    'mailto:team@example.com',
    '#section',
  ])('leaves %s untouched', (href) => {
    expect(hrefIn(href)).toBe(href);
  });
});
