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
import { act } from 'react';
import { removeArticleIfUntouched } from '../utils/NewArticle.utils';
import { useContextCenterMenuStore } from './useContextCenterMenuStore';
import { useNewArticleCleanup } from './useNewArticleCleanup';

jest.mock('../utils/NewArticle.utils', () => ({
  removeArticleIfUntouched: jest.fn(),
}));

const NEW_ARTICLE = { id: 'new-id', fqn: 'new', ownersAndDomains: [] };

const open = (fqn: string, isEnabled = true) =>
  renderHook((props) => useNewArticleCleanup(props.fqn, props.isEnabled), {
    initialProps: { fqn, isEnabled },
  });

const settle = () => act(() => jest.runAllTimers());

describe('useNewArticleCleanup', () => {
  beforeEach(() => {
    jest.useFakeTimers();
    (removeArticleIfUntouched as jest.Mock).mockClear();
    useContextCenterMenuStore.setState(
      {
        ...useContextCenterMenuStore.getInitialState(),
        newArticle: NEW_ARTICLE,
      },
      true
    );
  });

  afterEach(() => jest.useRealTimers());

  it('checks the new article when another one opens in its place', () => {
    const { rerender } = open('new');
    rerender({ fqn: 'other', isEnabled: true });
    settle();

    expect(removeArticleIfUntouched).toHaveBeenCalledWith(NEW_ARTICLE);
  });

  it('checks the new article when its page closes', () => {
    open('new').unmount();
    settle();

    expect(removeArticleIfUntouched).toHaveBeenCalledWith(NEW_ARTICLE);
  });

  it('leaves the article alone when its page is only mounted again', () => {
    open('new').unmount();
    open('new');
    settle();

    expect(removeArticleIfUntouched).not.toHaveBeenCalled();
  });

  it('leaves an article alone that was not created just now', () => {
    open('older').unmount();
    settle();

    expect(removeArticleIfUntouched).not.toHaveBeenCalled();
  });

  it('does nothing where it is turned off', () => {
    open('new', false).unmount();
    settle();

    expect(removeArticleIfUntouched).not.toHaveBeenCalled();
  });
});
