/*
 *  Copyright 2023 Collate.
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
import { fireEvent, render } from '@testing-library/react';
import { act, renderHook } from '@testing-library/react-hooks';
import { useState } from 'react';
import { useElementInView } from './useElementInView';

describe('useElementInView', () => {
  it('should return an array with a ref callback and a boolean', () => {
    const { result } = renderHook(() => useElementInView({}));
    const [ref, isInView] = result.current;

    expect(typeof ref).toBe('function');
    expect(typeof isInView).toBe('boolean');
  });

  it('takes the latest entry when the observer batches several', () => {
    window.IntersectionObserver = jest.fn(() => ({
      observe: jest.fn(),
      unobserve: jest.fn(),
      disconnect: jest.fn(),
    })) as unknown as typeof IntersectionObserver;

    const { result } = renderHook(() => useElementInView({}));
    act(() => result.current[0](document.createElement('div')));
    const calls = jest.mocked(window.IntersectionObserver).mock.calls;
    const [notify] = calls[calls.length - 1];

    act(() =>
      notify(
        [
          { isIntersecting: false },
          { isIntersecting: true },
        ] as IntersectionObserverEntry[],
        {} as IntersectionObserver
      )
    );

    expect(result.current[1]).toBe(true);
  });

  // Regression: the sentinel in ActivityThreadPanelBody is conditionally
  // unmounted (detail view) and remounted (Back to list) while the hook itself
  // stays mounted with a stable `observerOptions` constant. The observer must
  // be re-attached to the *new* DOM node, or infinite-scroll pagination stays
  // dead for the rest of the drawer session.
  it('re-observes when the sentinel is unmounted and then remounted', () => {
    // Module-level constant, exactly as ActivityThreadPanelBody uses it.
    const stableOptions: IntersectionObserverInit = {};

    const observe = jest.fn();
    const unobserve = jest.fn();
    const disconnect = jest.fn();
    window.IntersectionObserver = jest.fn(() => ({
      observe,
      unobserve,
      disconnect,
    })) as unknown as typeof IntersectionObserver;

    const Test = () => {
      const [show, setShow] = useState(true);
      const [ref] = useElementInView(stableOptions);

      return (
        <div>
          <button onClick={() => setShow((s) => !s)}>toggle</button>
          {show ? <div ref={ref} /> : null}
        </div>
      );
    };

    const { getByText } = render(<Test />);

    // The initial sentinel node is observed on mount.
    expect(observe).toHaveBeenCalledTimes(1);

    const firstNode = observe.mock.calls[0][0];

    // Unmount the sentinel (e.g. open a task/conversation detail view).
    fireEvent.click(getByText('toggle'));

    // Remount a brand-new sentinel (e.g. press Back to the list).
    fireEvent.click(getByText('toggle'));

    expect(observe).toHaveBeenCalledTimes(2);

    const secondNode = observe.mock.calls[1][0];

    // The remounted node is a different DOM element and is observed too.
    expect(secondNode).not.toBe(firstNode);
    // The previous observer is torn down rather than left dangling.
    expect(disconnect).toHaveBeenCalled();
  });

  it('resets isInView when a visible sentinel is unmounted', () => {
    window.IntersectionObserver = jest.fn(() => ({
      observe: jest.fn(),
      unobserve: jest.fn(),
      disconnect: jest.fn(),
    })) as unknown as typeof IntersectionObserver;

    const Test = () => {
      const [show, setShow] = useState(true);
      const [ref, isInView] = useElementInView({});

      return (
        <div>
          <button onClick={() => setShow((s) => !s)}>toggle</button>
          <span data-testid="in-view">{String(isInView)}</span>
          {show ? <div ref={ref} /> : null}
        </div>
      );
    };

    const { getByTestId, getByText } = render(<Test />);
    const calls = jest.mocked(window.IntersectionObserver).mock.calls;
    const [notify] = calls[calls.length - 1];

    act(() =>
      notify(
        [{ isIntersecting: true }] as IntersectionObserverEntry[],
        {} as IntersectionObserver
      )
    );

    expect(getByTestId('in-view')).toHaveTextContent('true');

    fireEvent.click(getByText('toggle'));

    expect(getByTestId('in-view')).toHaveTextContent('false');
  });
});
