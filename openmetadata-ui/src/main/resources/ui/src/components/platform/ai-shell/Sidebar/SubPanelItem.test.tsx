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

import { render, screen } from '@testing-library/react';
import userEvent from '@testing-library/user-event';
import { MemoryRouter } from 'react-router-dom';
import { Intent } from '../AppModule.types';
import SubPanelItem, { SubPanelItemProps } from './SubPanelItem';

const user = userEvent.setup({ advanceTimers: jest.advanceTimersByTime });
const onAction = jest.fn();
const onToggle = jest.fn();

const renderItem = (props: Partial<SubPanelItemProps> = {}) =>
  render(
    <MemoryRouter>
      <ul>
        <SubPanelItem
          href="/context-center/articles"
          isActive={false}
          item={{ key: 'articles', labelKey: 'label.article-plural' }}
          onAction={onAction}
          {...props}
        />
      </ul>
    </MemoryRouter>
  );

describe('SubPanelItem', () => {
  beforeEach(() => jest.clearAllMocks());

  it('is a link to its page, with its count and no arrow', () => {
    renderItem({ count: 0 });

    expect(screen.getByRole('link')).toHaveAttribute(
      'href',
      '/context-center/articles'
    );
    expect(screen.getByText('0')).toBeInTheDocument();
    expect(screen.queryByRole('button')).not.toBeInTheDocument();
  });

  it('is a button when it runs an action instead of opening a page', async () => {
    const item = {
      key: 'upload',
      labelKey: 'label.upload-file',
      intent: Intent.UploadFile,
    };
    renderItem({ item });
    await user.click(screen.getByRole('button'));

    expect(onAction).toHaveBeenCalledWith(item);
  });

  it('shows its tree only while the tree is open', () => {
    const tree = { content: <p>rows</p>, isOpen: false, onToggle };
    const { unmount } = renderItem({ tree });

    expect(screen.queryByText('rows')).not.toBeInTheDocument();

    unmount();
    renderItem({ tree: { ...tree, isOpen: true } });

    expect(screen.getByText('rows')).toBeInTheDocument();
  });

  it.each([
    { shown: 'its own page', hasActiveRow: false, isMarked: true },
    { shown: 'a row of its tree', hasActiveRow: true, isMarked: false },
  ])(
    'is marked as the open page: $isMarked, when $shown is open',
    ({ hasActiveRow, isMarked }) => {
      renderItem({
        isActive: true,
        tree: { content: null, isOpen: true, hasActiveRow, onToggle },
      });

      expect(
        screen
          .getByRole('link')
          .classList.contains('ask-sub-panel__item--active')
      ).toBe(isMarked);
    }
  );

  it('opens the tree with the arrow without following the link', async () => {
    renderItem({ tree: { content: null, isOpen: false, onToggle } });
    const arrow = screen.getByTestId('ask-sub-panel-item-articles-toggle');

    expect(arrow).toHaveAttribute('aria-expanded', 'false');

    await user.click(arrow);

    expect(onToggle).toHaveBeenCalledTimes(1);
    expect(onAction).not.toHaveBeenCalled();
  });
});
