import React from 'react';

import { act, renderHook } from '@testing-library/react-hooks';
import { Provider } from 'react-redux';
import { createStore } from 'redux';

import useAutoRefresh from 'hooks/list-pages/useAutoRefresh';
import { resetQuietErrorGuard } from 'utils/apiClient';

jest.mock('utils/apiClient', () => ({
  __esModule: true,
  default: { get: jest.fn() },
  resetQuietErrorGuard: jest.fn(),
}));

const AUTO_REFRESH_INTERVAL_MS = 30000;
// The list is called stale after two refreshes in a row were skipped
const AUTO_REFRESH_STALE_AFTER_MS = 2 * AUTO_REFRESH_INTERVAL_MS;

let visibility = 'visible';
let consoleErrorSpy;
let store;

const createTestStore = () => createStore(
  (state, action) => (action.type === 'SET_ONLINE'
    ? { ...state, connection: { online: action.online } }
    : state),
  { session: { autoRefreshInterval: AUTO_REFRESH_INTERVAL_MS }, connection: { online: true } },
);

const setOnline = (online) => {
  act(() => {
    store.dispatch({ type: 'SET_ONLINE', online });
  });
};

// eslint-disable-next-line react/prop-types
const wrapper = ({ children }) => React.createElement(Provider, { store }, children);

const setVisibility = (value) => {
  visibility = value;
  act(() => {
    document.dispatchEvent(new Event('visibilitychange'));
  });
};

const flushPromises = async () => {
  for (let i = 0; i < 10; i += 1) {
    // eslint-disable-next-line no-await-in-loop
    await Promise.resolve();
  }
};

// React 16.8 has no async act(), so promise continuations are flushed with the
// state updates they trigger wrapped in a sync act().
const advance = async (ms) => {
  act(() => {
    jest.advanceTimersByTime(ms);
  });
  await flushPromises();
};

const renderAutoRefresh = (initialProps) => renderHook(
  (props) => useAutoRefresh(props),
  {
    wrapper,
    initialProps: {
      enabled: true,
      refresh: jest.fn().mockResolvedValue({ ok: true }),
      isBlocked: () => false,
      ...initialProps,
    },
  },
);

describe('useAutoRefresh', () => {
  beforeEach(() => {
    jest.useFakeTimers('modern');
    jest.setSystemTime(new Date('2026-01-01T10:00:00Z'));
    visibility = 'visible';
    store = createTestStore();
    Object.defineProperty(document, 'visibilityState', {
      configurable: true,
      get: () => visibility,
    });
    resetQuietErrorGuard.mockClear();
    // React 16.8 cannot wrap promise continuations in act(), so the hook's
    // updates after an awaited refresh trigger this one known warning.
    const { error } = console;
    consoleErrorSpy = jest.spyOn(console, 'error').mockImplementation((...args) => {
      if (!String(args[0]).includes('not wrapped in act')) {
        error(...args);
      }
    });
  });

  afterEach(() => {
    consoleErrorSpy.mockRestore();
    jest.useRealTimers();
    delete document.visibilityState;
  });

  it('ticks every 30 s when enabled', async () => {
    const refresh = jest.fn().mockResolvedValue({ ok: true });
    renderAutoRefresh({ refresh });
    expect(refresh).not.toHaveBeenCalled();
    await advance(AUTO_REFRESH_INTERVAL_MS);
    expect(refresh).toHaveBeenCalledTimes(1);
    await advance(AUTO_REFRESH_INTERVAL_MS);
    expect(refresh).toHaveBeenCalledTimes(2);
  });

  it('does not tick when disabled', async () => {
    const refresh = jest.fn().mockResolvedValue({ ok: true });
    renderAutoRefresh({ enabled: false, refresh });
    await advance(AUTO_REFRESH_INTERVAL_MS * 3);
    expect(refresh).not.toHaveBeenCalled();
  });

  it('stops ticking when disabled after being enabled', async () => {
    const refresh = jest.fn().mockResolvedValue({ ok: true });
    const { rerender } = renderAutoRefresh({ refresh });
    rerender({
      enabled: false, refresh, isBlocked: () => false,
    });
    await advance(AUTO_REFRESH_INTERVAL_MS * 2);
    expect(refresh).not.toHaveBeenCalled();
  });

  it('skips a tick while isBlocked() is true and ticks on the next interval once it is false', async () => {
    const refresh = jest.fn().mockResolvedValue({ ok: true });
    let blocked = true;
    renderAutoRefresh({ refresh, isBlocked: () => blocked });
    await advance(AUTO_REFRESH_INTERVAL_MS);
    expect(refresh).not.toHaveBeenCalled();
    blocked = false;
    await advance(AUTO_REFRESH_INTERVAL_MS);
    expect(refresh).toHaveBeenCalledTimes(1);
  });

  it('skips a tick while a refresh is in flight', async () => {
    let resolveRefresh;
    const refresh = jest.fn().mockImplementation(() => new Promise((resolve) => {
      resolveRefresh = resolve;
    }));
    renderAutoRefresh({ refresh });
    await advance(AUTO_REFRESH_INTERVAL_MS);
    await advance(AUTO_REFRESH_INTERVAL_MS);
    expect(refresh).toHaveBeenCalledTimes(1);
    resolveRefresh({ ok: true });
    await flushPromises();
    await advance(AUTO_REFRESH_INTERVAL_MS);
    expect(refresh).toHaveBeenCalledTimes(2);
  });

  it('pauses while hidden and refreshes at once on visible', async () => {
    const refresh = jest.fn().mockResolvedValue({ ok: true });
    renderAutoRefresh({ refresh });
    setVisibility('hidden');
    await advance(AUTO_REFRESH_INTERVAL_MS * 4);
    expect(refresh).not.toHaveBeenCalled();
    setVisibility('visible');
    await flushPromises();
    expect(refresh).toHaveBeenCalledTimes(1);
    await advance(AUTO_REFRESH_INTERVAL_MS);
    expect(refresh).toHaveBeenCalledTimes(2);
  });

  it('does not refresh on visible while blocked', async () => {
    const refresh = jest.fn().mockResolvedValue({ ok: true });
    renderAutoRefresh({ refresh, isBlocked: () => true });
    setVisibility('hidden');
    setVisibility('visible');
    await flushPromises();
    expect(refresh).not.toHaveBeenCalled();
  });

  it('sets lastUpdated on success', async () => {
    const { result } = renderAutoRefresh();
    expect(result.current.lastUpdated).toBeNull();
    await advance(AUTO_REFRESH_INTERVAL_MS);
    expect(result.current.lastUpdated).toEqual(new Date('2026-01-01T10:00:30Z'));
    expect(result.current.failure).toBeNull();
  });

  it('leaves lastUpdated and failure alone when the refresh was skipped', async () => {
    const refresh = jest.fn().mockResolvedValue({ ok: true, skipped: true });
    const { result } = renderAutoRefresh({ refresh });
    await advance(AUTO_REFRESH_INTERVAL_MS);
    expect(refresh).toHaveBeenCalledTimes(1);
    expect(result.current.lastUpdated).toBeNull();
    expect(result.current.failure).toBeNull();
  });

  it('on failure sets failure other and keeps ticking', async () => {
    const refresh = jest.fn().mockResolvedValue({ ok: false, status: 500 });
    const { result } = renderAutoRefresh({ refresh });
    await advance(AUTO_REFRESH_INTERVAL_MS);
    expect(result.current.failure).toBe('other');
    await advance(AUTO_REFRESH_INTERVAL_MS);
    await advance(AUTO_REFRESH_INTERVAL_MS);
    expect(refresh).toHaveBeenCalledTimes(3);
    expect(result.current.failure).toBe('other');
  });

  it('sets failure auth on a 401', async () => {
    const refresh = jest.fn().mockResolvedValue({ ok: false, status: 401 });
    const { result } = renderAutoRefresh({ refresh });
    await advance(AUTO_REFRESH_INTERVAL_MS);
    expect(result.current.failure).toBe('auth');
  });

  it('sets failure other on a network error', async () => {
    const refresh = jest.fn().mockResolvedValue({ ok: false, status: null });
    const { result } = renderAutoRefresh({ refresh });
    await advance(AUTO_REFRESH_INTERVAL_MS);
    expect(result.current.failure).toBe('other');
  });

  it('treats a rejected refresh as a failure and keeps working', async () => {
    const refresh = jest.fn().mockRejectedValue(new Error('boom'));
    const { result } = renderAutoRefresh({ refresh });
    await advance(AUTO_REFRESH_INTERVAL_MS);
    expect(result.current.failure).toBe('other');
    await advance(AUTO_REFRESH_INTERVAL_MS);
    expect(refresh).toHaveBeenCalledTimes(2);
  });

  it('treats a throwing refresh as a failure', async () => {
    const refresh = jest.fn().mockImplementation(() => { throw new Error('boom'); });
    const { result } = renderAutoRefresh({ refresh });
    await advance(AUTO_REFRESH_INTERVAL_MS);
    expect(result.current.failure).toBe('other');
    await advance(AUTO_REFRESH_INTERVAL_MS);
    expect(refresh).toHaveBeenCalledTimes(2);
  });

  it('refreshes on visible after a failure', async () => {
    const refresh = jest.fn().mockResolvedValue({ ok: false, status: 500 });
    renderAutoRefresh({ refresh });
    await advance(AUTO_REFRESH_INTERVAL_MS);
    setVisibility('hidden');
    setVisibility('visible');
    await flushPromises();
    expect(refresh).toHaveBeenCalledTimes(2);
  });

  it('recovers from a failure without user input: the next tick clears failure and resets the guard', async () => {
    const refresh = jest.fn()
      .mockResolvedValueOnce({ ok: false, status: 500 })
      .mockResolvedValue({ ok: true });
    const { result } = renderAutoRefresh({ refresh });
    await advance(AUTO_REFRESH_INTERVAL_MS);
    expect(result.current.failure).toBe('other');
    resetQuietErrorGuard.mockClear();
    await advance(AUTO_REFRESH_INTERVAL_MS);
    expect(refresh).toHaveBeenCalledTimes(2);
    expect(result.current.failure).toBeNull();
    expect(resetQuietErrorGuard).toHaveBeenCalledTimes(1);
  });

  it('turning enabled off and on clears failure, resets the guard and ticks again', async () => {
    const refresh = jest.fn().mockResolvedValue({ ok: false, status: 500 });
    const props = { isBlocked: () => false };
    const { result, rerender } = renderAutoRefresh({ refresh });
    await advance(AUTO_REFRESH_INTERVAL_MS);
    expect(result.current.failure).toBe('other');
    rerender({ enabled: false, refresh, ...props });
    expect(result.current.failure).toBeNull();
    rerender({ enabled: true, refresh, ...props });
    expect(result.current.failure).toBeNull();
    expect(resetQuietErrorGuard).toHaveBeenCalled();
    await advance(AUTO_REFRESH_INTERVAL_MS);
    expect(refresh).toHaveBeenCalledTimes(2);
  });

  it('does not fetch at once when enabled', async () => {
    const refresh = jest.fn().mockResolvedValue({ ok: true });
    const props = { isBlocked: () => false };
    const { rerender } = renderAutoRefresh({ enabled: false, refresh });
    rerender({ enabled: true, refresh, ...props });
    await flushPromises();
    expect(refresh).not.toHaveBeenCalled();
  });

  it('clears a failure when resumeSignal changes and keeps ticking', async () => {
    const refresh = jest.fn().mockResolvedValue({ ok: false, status: 500 });
    const props = { isBlocked: () => false };
    const { result, rerender } = renderAutoRefresh({ refresh, resumeSignal: 'a' });
    await advance(AUTO_REFRESH_INTERVAL_MS);
    expect(result.current.failure).toBe('other');
    resetQuietErrorGuard.mockClear();
    rerender({
      enabled: true, refresh, resumeSignal: 'b', ...props,
    });
    expect(result.current.failure).toBeNull();
    expect(resetQuietErrorGuard).toHaveBeenCalledTimes(1);
    await advance(AUTO_REFRESH_INTERVAL_MS);
    expect(refresh).toHaveBeenCalledTimes(2);
  });

  it('marks the data fresh on a resumeSignal change without restarting the interval or refreshing', async () => {
    const refresh = jest.fn().mockResolvedValue({ ok: true });
    const props = { isBlocked: () => false };
    const { result, rerender } = renderAutoRefresh({ refresh, resumeSignal: 'a' });
    await advance(AUTO_REFRESH_INTERVAL_MS - 1000);
    rerender({
      enabled: true, refresh, resumeSignal: 'b', ...props,
    });
    expect(refresh).not.toHaveBeenCalled();
    expect(result.current.lastUpdated).toEqual(new Date('2026-01-01T10:00:29Z'));
    // The interval was not restarted, so the tick still lands on schedule.
    await advance(1000);
    expect(refresh).toHaveBeenCalledTimes(1);
  });

  it('restarts the stale clock when resumeSignal changes', async () => {
    const refresh = jest.fn().mockResolvedValue({ ok: true, skipped: true });
    const props = { isBlocked: () => false };
    const { result, rerender } = renderAutoRefresh({ refresh, resumeSignal: 'a' });
    await advance(AUTO_REFRESH_STALE_AFTER_MS - 1000);
    act(() => {
      rerender({
        enabled: true, refresh, resumeSignal: 'b', ...props,
      });
    });
    await advance(1000);
    expect(result.current.isStale).toBe(false);
    await advance(AUTO_REFRESH_INTERVAL_MS);
    expect(result.current.isStale).toBe(true);
  });

  it('is no longer stale or failed after a manual fetch', async () => {
    const refresh = jest.fn().mockResolvedValue({ ok: false, status: 500 });
    const props = { isBlocked: () => false };
    const { result, rerender } = renderAutoRefresh({ refresh, resumeSignal: 'a' });
    await advance(AUTO_REFRESH_STALE_AFTER_MS);
    expect(result.current.failure).toBe('other');
    act(() => {
      rerender({
        enabled: true, refresh, resumeSignal: 'b', ...props,
      });
    });
    expect(result.current.failure).toBeNull();
    expect(result.current.isStale).toBe(false);
    expect(result.current.lastUpdated).toEqual(new Date('2026-01-01T10:01:00Z'));
  });

  it('ignores a resumeSignal change while disabled', () => {
    const refresh = jest.fn().mockResolvedValue({ ok: true });
    const props = { isBlocked: () => false };
    const { result, rerender } = renderAutoRefresh({ enabled: false, refresh, resumeSignal: 'a' });
    rerender({
      enabled: false, refresh, resumeSignal: 'b', ...props,
    });
    expect(result.current.lastUpdated).toBeNull();
  });

  it('forgets the last update time when turned off and on again', async () => {
    const refresh = jest.fn().mockResolvedValue({ ok: true });
    const props = { isBlocked: () => false };
    const { result, rerender } = renderAutoRefresh({ refresh });
    await advance(AUTO_REFRESH_INTERVAL_MS);
    expect(result.current.lastUpdated).not.toBeNull();
    rerender({ enabled: false, refresh, ...props });
    rerender({ enabled: true, refresh, ...props });
    expect(result.current.lastUpdated).toBeNull();
  });

  it('asks refresh to drop the response once the hook is disabled', async () => {
    let resolveRefresh;
    const refresh = jest.fn().mockImplementation(() => new Promise((resolve) => {
      resolveRefresh = resolve;
    }));
    const props = { isBlocked: () => false };
    const { rerender } = renderAutoRefresh({ refresh });
    await advance(AUTO_REFRESH_INTERVAL_MS);
    const [{ shouldApply }] = refresh.mock.calls[0];
    expect(shouldApply()).toBe(true);
    rerender({ enabled: false, refresh, ...props });
    expect(shouldApply()).toBe(false);
    resolveRefresh({ ok: true, skipped: true });
    await flushPromises();
  });

  it('asks refresh to drop the response once something blocks it', async () => {
    let blocked = false;
    const refresh = jest.fn().mockImplementation(() => new Promise(() => {}));
    renderAutoRefresh({ refresh, isBlocked: () => blocked });
    await advance(AUTO_REFRESH_INTERVAL_MS);
    const [{ shouldApply }] = refresh.mock.calls[0];
    expect(shouldApply()).toBe(true);
    blocked = true;
    expect(shouldApply()).toBe(false);
  });

  describe('while the browser is offline', () => {
    beforeEach(() => {
      setOnline(false);
    });

    it('skips the tick without recording a failure and ticks again once online', async () => {
      const refresh = jest.fn().mockResolvedValue({ ok: false, status: null });
      const { result } = renderAutoRefresh({ refresh });
      await advance(AUTO_REFRESH_INTERVAL_MS * 3);
      expect(refresh).not.toHaveBeenCalled();
      expect(result.current.failure).toBeNull();
      setOnline(true);
      refresh.mockResolvedValue({ ok: true });
      await advance(AUTO_REFRESH_INTERVAL_MS);
      expect(refresh).toHaveBeenCalledTimes(1);
    });

    it('reports stale after two skipped ticks', async () => {
      const { result } = renderAutoRefresh();
      await advance(AUTO_REFRESH_INTERVAL_MS);
      expect(result.current.isStale).toBe(false);
      await advance(AUTO_REFRESH_INTERVAL_MS);
      expect(result.current.isStale).toBe(true);
    });
  });

  it('raises a configured interval below 5 s to 5 s', async () => {
    store = createStore((state) => state, {
      session: { autoRefreshInterval: 500 },
      connection: { online: true },
    });
    const refresh = jest.fn().mockResolvedValue({ ok: true });
    renderAutoRefresh({ refresh });
    await advance(4999);
    expect(refresh).not.toHaveBeenCalled();
    await advance(1);
    expect(refresh).toHaveBeenCalledTimes(1);
  });

  it.each([[0], [undefined]])('uses 30 s when the app configuration gives no interval (configured %p)', async (configured) => {
    store = createStore((state) => state, {
      session: { autoRefreshInterval: configured },
      connection: { online: true },
    });
    const refresh = jest.fn().mockResolvedValue({ ok: true });
    renderAutoRefresh({ refresh });
    await advance(AUTO_REFRESH_INTERVAL_MS - 1);
    expect(refresh).not.toHaveBeenCalled();
    await advance(1);
    expect(refresh).toHaveBeenCalledTimes(1);
  });

  it('follows the interval from the app configuration', async () => {
    store = createStore((state) => state, {
      session: { autoRefreshInterval: 5000 },
      connection: { online: true },
    });
    const refresh = jest.fn().mockResolvedValue({ ok: true });
    renderAutoRefresh({ refresh });
    await advance(5000);
    expect(refresh).toHaveBeenCalledTimes(1);
    await advance(5000);
    expect(refresh).toHaveBeenCalledTimes(2);
  });

  it('keeps the interval when refresh and isBlocked change identity on every render', async () => {
    const calls = jest.fn().mockResolvedValue({ ok: true });
    const { rerender } = renderHook(
      (n) => useAutoRefresh({
        enabled: true,
        refresh: () => calls(n),
        isBlocked: () => false,
      }),
      { wrapper, initialProps: 0 },
    );
    await advance(AUTO_REFRESH_INTERVAL_MS - 1000);
    rerender(1);
    rerender(2);
    await advance(1000);
    expect(calls).toHaveBeenCalledTimes(1);
    expect(calls).toHaveBeenCalledWith(2);
  });

  it('does not update state when a refresh resolves after unmount', async () => {
    consoleErrorSpy.mockClear();
    let resolveRefresh;
    const refresh = jest.fn().mockImplementation(() => new Promise((resolve) => {
      resolveRefresh = resolve;
    }));
    const { unmount } = renderAutoRefresh({ refresh });
    await advance(AUTO_REFRESH_INTERVAL_MS);
    unmount();
    resolveRefresh({ ok: true });
    await flushPromises();
    expect(consoleErrorSpy).not.toHaveBeenCalled();
  });

  it('isStale is true after 60 s with no success while visible and false after a success', async () => {
    const refresh = jest.fn().mockResolvedValue({ ok: true, skipped: true });
    const { result } = renderAutoRefresh({ refresh });
    await advance(AUTO_REFRESH_STALE_AFTER_MS - 1);
    expect(result.current.isStale).toBe(false);
    await advance(1);
    expect(result.current.isStale).toBe(true);
    refresh.mockResolvedValue({ ok: true });
    await advance(AUTO_REFRESH_INTERVAL_MS);
    expect(result.current.isStale).toBe(false);
  });

  describe('while a refresh is in flight', () => {
    let resolveRefresh;
    let refresh;

    beforeEach(() => {
      refresh = jest.fn().mockImplementation(() => new Promise((resolve) => {
        resolveRefresh = resolve;
      }));
    });

    it('never reports stale when a slow refresh succeeds', async () => {
      const seen = [];
      const { result } = renderHook((props) => {
        const state = useAutoRefresh(props);
        seen.push(state.isStale);
        return state;
      }, {
        wrapper,
        initialProps: {
          enabled: true, refresh, isBlocked: () => false,
        },
      });

      await advance(AUTO_REFRESH_INTERVAL_MS * 2);
      resolveRefresh({ ok: true });
      await flushPromises();

      expect(refresh).toHaveBeenCalledTimes(1);
      expect(result.current.isStale).toBe(false);
      expect(seen).not.toContain(true);
    });

    it('reports stale when the request stalls for two more ticks', async () => {
      const { result } = renderAutoRefresh({ refresh });

      await advance(AUTO_REFRESH_INTERVAL_MS * 2);
      expect(result.current.isStale).toBe(false);
      await advance(AUTO_REFRESH_INTERVAL_MS);

      expect(refresh).toHaveBeenCalledTimes(1);
      expect(result.current.isStale).toBe(true);
    });
  });

  it('does not count time spent hidden as stale', async () => {
    const refresh = jest.fn().mockResolvedValue({ ok: true, skipped: true });
    const { result } = renderAutoRefresh({ refresh });
    await advance(AUTO_REFRESH_INTERVAL_MS);
    setVisibility('hidden');
    await advance(AUTO_REFRESH_STALE_AFTER_MS * 5);
    expect(refresh).toHaveBeenCalledTimes(1);
    expect(result.current.isStale).toBe(false);
    refresh.mockResolvedValue({ ok: true });
    setVisibility('visible');
    await flushPromises();
    expect(refresh).toHaveBeenCalledTimes(2);
    expect(result.current.isStale).toBe(false);
  });

  it('isStale is false when disabled', async () => {
    const { result } = renderAutoRefresh({ enabled: false });
    await advance(AUTO_REFRESH_STALE_AFTER_MS * 2);
    expect(result.current.isStale).toBe(false);
  });
});
