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
import { FC, useRef } from 'react';
import { useCloseOutside } from './useCloseOutside';

const Menu: FC<{ isOpen: boolean; onClose: () => void }> = ({
  isOpen,
  onClose,
}) => {
  const ref = useRef<HTMLDivElement>(null);
  useCloseOutside(ref, isOpen, onClose);

  return (
    <>
      <div ref={ref}>
        <button type="button">inside</button>
      </div>
      <button type="button">outside</button>
    </>
  );
};

describe('useCloseOutside', () => {
  it('closes an open menu when something outside it is pressed', () => {
    const onClose = jest.fn();
    render(<Menu isOpen onClose={onClose} />);

    fireEvent.pointerDown(screen.getByText('inside'));

    expect(onClose).not.toHaveBeenCalled();

    fireEvent.pointerDown(screen.getByText('outside'));

    expect(onClose).toHaveBeenCalledTimes(1);
  });

  it('leaves a closed menu alone', () => {
    const onClose = jest.fn();
    render(<Menu isOpen={false} onClose={onClose} />);

    fireEvent.pointerDown(screen.getByText('outside'));

    expect(onClose).not.toHaveBeenCalled();
  });
});
