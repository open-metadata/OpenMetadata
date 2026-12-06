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
import { fireEvent, render, screen } from '@testing-library/react';
import { createRef } from 'react';
import { EditorContentRef } from '../../common/RichTextEditor/RichTextEditor.interface';
import ActivityFeedEditorNew from './ActivityFeedEditorNew';

jest.mock('../FeedEditor/FeedEditor', () => {
  const { forwardRef, useImperativeHandle, useState } =
    jest.requireActual('react');

  return {
    FeedEditor: forwardRef((_: unknown, ref: unknown) => {
      const [value, setValue] = useState('');
      useImperativeHandle(ref, () => ({
        getEditorContent: () => value,
        clearEditorContent: () => setValue(''),
        setEditorContent: setValue,
      }));

      return (
        <input
          data-testid="feed-editor"
          value={value}
          onChange={(event) => setValue(event.target.value)}
        />
      );
    }),
  };
});

describe('ActivityFeedEditorNew', () => {
  it('reads the text typed since its own last render', async () => {
    const ref = createRef<EditorContentRef>();
    render(<ActivityFeedEditorNew ref={ref} />);

    const input = await screen.findByTestId('feed-editor');
    fireEvent.change(input, { target: { value: 'H' } });
    fireEvent.change(input, { target: { value: 'Hello world' } });

    expect(ref.current?.getEditorContent()).toBe('Hello world');
  });
});
