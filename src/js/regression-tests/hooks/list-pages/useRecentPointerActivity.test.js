import { renderHook } from '@testing-library/react-hooks';

import useRecentPointerActivity from 'hooks/list-pages/useRecentPointerActivity';

describe('useRecentPointerActivity', () => {
  let now;

  beforeEach(() => {
    now = jest.spyOn(Date, 'now').mockReturnValue(50000);
  });

  afterEach(() => {
    now.mockRestore();
  });

  it('is not active before the pointer was used', () => {
    const { result } = renderHook(() => useRecentPointerActivity(2000));
    expect(result.current.isPointerActive()).toBe(false);
  });

  it('is active until the quiet time has passed since the last activity', () => {
    const { result } = renderHook(() => useRecentPointerActivity(2000));

    result.current.markPointerActivity();
    expect(result.current.isPointerActive()).toBe(true);
    now.mockReturnValue(51999);
    expect(result.current.isPointerActive()).toBe(true);
    now.mockReturnValue(52000);
    expect(result.current.isPointerActive()).toBe(false);
  });

  it('starts the quiet time again on further activity', () => {
    const { result } = renderHook(() => useRecentPointerActivity(2000));

    result.current.markPointerActivity();
    now.mockReturnValue(51500);
    result.current.markPointerActivity();
    now.mockReturnValue(53000);
    expect(result.current.isPointerActive()).toBe(true);
    now.mockReturnValue(53500);
    expect(result.current.isPointerActive()).toBe(false);
  });

  it('keeps its answer across renders', () => {
    const { result, rerender } = renderHook(() => useRecentPointerActivity(2000));

    result.current.markPointerActivity();
    rerender();
    expect(result.current.isPointerActive()).toBe(true);
  });

  it('stays active for as long as the pointer is pressed', () => {
    const { result } = renderHook(() => useRecentPointerActivity(2000));

    result.current.markPointerDown();
    now.mockReturnValue(60000);
    expect(result.current.isPointerActive()).toBe(true);
  });

  it('starts the quiet time when the press ends', () => {
    const { result } = renderHook(() => useRecentPointerActivity(2000));

    result.current.markPointerDown();
    now.mockReturnValue(60000);
    result.current.markPointerUp();
    now.mockReturnValue(61999);
    expect(result.current.isPointerActive()).toBe(true);
    now.mockReturnValue(62000);
    expect(result.current.isPointerActive()).toBe(false);
  });
});
