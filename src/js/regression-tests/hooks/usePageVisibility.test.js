import { act, renderHook } from '@testing-library/react-hooks';

import usePageVisibility from 'hooks/usePageVisibility';

describe('usePageVisibility', () => {
  let visibility;

  const setVisibility = (value) => {
    visibility = value;
    act(() => {
      document.dispatchEvent(new Event('visibilitychange'));
    });
  };

  beforeEach(() => {
    visibility = 'visible';
    Object.defineProperty(document, 'visibilityState', {
      configurable: true,
      get: () => visibility,
    });
  });

  afterEach(() => {
    delete document.visibilityState;
  });

  it('starts with the current visibility of the tab', () => {
    expect(renderHook(() => usePageVisibility()).result.current).toBe(true);

    visibility = 'hidden';

    expect(renderHook(() => usePageVisibility()).result.current).toBe(false);
  });

  it('follows the tab being hidden and shown again', () => {
    const { result } = renderHook(() => usePageVisibility());

    setVisibility('hidden');
    expect(result.current).toBe(false);

    setVisibility('visible');
    expect(result.current).toBe(true);
  });

  it('stops listening on unmount', () => {
    const removeSpy = jest.spyOn(document, 'removeEventListener');
    const { unmount } = renderHook(() => usePageVisibility());

    unmount();

    expect(removeSpy).toHaveBeenCalledWith('visibilitychange', expect.any(Function));
    removeSpy.mockRestore();
  });
});
