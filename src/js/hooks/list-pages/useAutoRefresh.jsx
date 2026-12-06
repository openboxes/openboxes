import { useEffect, useRef, useState } from 'react';

import { AUTO_REFRESH_INTERVAL_MS, AUTO_REFRESH_STALE_AFTER_MS } from 'consts/autoRefresh';
import { resetQuietErrorGuard } from 'utils/apiClient';

const isVisible = () => document.visibilityState !== 'hidden';
// Every request would fail while offline and back the timer off for good
const isOffline = () => typeof navigator !== 'undefined' && navigator.onLine === false;

const useAutoRefresh = ({
  enabled,
  refresh,
  isBlocked,
  retryOnError,
  resumeSignal,
}) => {
  const [lastUpdated, setLastUpdated] = useState(null);
  const [failure, setFailure] = useState(null);
  const [isStale, setIsStale] = useState(false);

  // The caller passes fresh closures on every render; reading them through
  // refs keeps the interval from being torn down each time.
  const refreshRef = useRef(refresh);
  const isBlockedRef = useRef(isBlocked);
  const retryOnErrorRef = useRef(retryOnError);
  refreshRef.current = refresh;
  isBlockedRef.current = isBlocked;
  retryOnErrorRef.current = retryOnError;

  const failureRef = useRef(null);
  const controlRef = useRef(null);
  const wasEnabledRef = useRef(false);

  useEffect(() => {
    if (!enabled) {
      if (wasEnabledRef.current) {
        wasEnabledRef.current = false;
        resetQuietErrorGuard();
      }
      failureRef.current = null;
      setFailure(null);
      setIsStale(false);
      return undefined;
    }
    if (!wasEnabledRef.current) {
      // An update time from before the switch was last turned off says nothing about now
      setLastUpdated(null);
    }
    wasEnabledRef.current = true;

    let cancelled = false;
    let inFlight = false;
    let backedOff = false;
    let intervalId = null;
    let staleTimeoutId = null;
    // Set when the stale threshold passed while a refresh was in flight
    let staleDue = false;
    let visibleElapsed = 0;
    let visibleSince = null;

    const stopInterval = () => {
      if (intervalId !== null) {
        clearInterval(intervalId);
        intervalId = null;
      }
    };

    const scheduleStale = () => {
      clearTimeout(staleTimeoutId);
      staleTimeoutId = null;
      staleDue = false;
      if (visibleSince === null) {
        return;
      }
      const remaining = Math.max(
        0,
        AUTO_REFRESH_STALE_AFTER_MS - visibleElapsed - (Date.now() - visibleSince),
      );
      staleTimeoutId = setTimeout(() => {
        if (cancelled) {
          return;
        }
        // The threshold is two intervals, so it often falls due together with a tick; let the
        // request decide instead of flashing "Paused" while it runs.
        if (inFlight) {
          staleDue = true;
          return;
        }
        setIsStale(true);
      }, remaining);
    };

    const settleStale = () => {
      if (staleDue) {
        staleDue = false;
        setIsStale(true);
      }
    };

    // Restarts the stale clock; only time spent visible counts.
    const markFresh = () => {
      visibleElapsed = 0;
      visibleSince = isVisible() ? Date.now() : null;
      setIsStale(false);
      scheduleStale();
    };

    const run = async () => {
      if (inFlight) {
        return;
      }
      inFlight = true;
      let result;
      try {
        // The response is dropped if the hook was turned off or the user started something
        // while it was in flight
        result = await refreshRef.current({
          shouldApply: () => !cancelled && !isBlockedRef.current(),
        });
      } catch (e) {
        result = { ok: false, status: null };
      }
      inFlight = false;
      if (cancelled) {
        return;
      }
      if (!result) {
        settleStale();
        return;
      }
      if (result.ok) {
        if (result.skipped) {
          settleStale();
          return;
        }
        if (failureRef.current) {
          failureRef.current = null;
          setFailure(null);
          resetQuietErrorGuard();
        }
        setLastUpdated(new Date());
        markFresh();
        return;
      }
      settleStale();
      failureRef.current = result.status === 401 ? 'auth' : 'other';
      setFailure(failureRef.current);
      if (!retryOnErrorRef.current) {
        backedOff = true;
        stopInterval();
      }
    };

    const tick = () => {
      if (!isVisible() || backedOff || isOffline() || isBlockedRef.current()) {
        return;
      }
      run();
    };

    const startInterval = () => {
      stopInterval();
      if (isVisible() && !backedOff) {
        intervalId = setInterval(tick, AUTO_REFRESH_INTERVAL_MS);
      }
    };

    const onVisibilityChange = () => {
      if (!isVisible()) {
        if (visibleSince !== null) {
          visibleElapsed += Date.now() - visibleSince;
          visibleSince = null;
        }
        clearTimeout(staleTimeoutId);
        staleTimeoutId = null;
        stopInterval();
        return;
      }
      if (visibleSince === null) {
        visibleSince = Date.now();
        scheduleStale();
      }
      if (!backedOff) {
        tick();
        startInterval();
      }
    };

    controlRef.current = {
      resume: () => {
        backedOff = false;
        startInterval();
      },
      markFresh,
    };

    document.addEventListener('visibilitychange', onVisibilityChange);
    markFresh();
    startInterval();

    return () => {
      cancelled = true;
      stopInterval();
      clearTimeout(staleTimeoutId);
      document.removeEventListener('visibilitychange', onVisibilityChange);
      controlRef.current = null;
    };
  }, [enabled]);

  const previousResumeSignal = useRef(resumeSignal);
  useEffect(() => {
    if (previousResumeSignal.current === resumeSignal) {
      return;
    }
    previousResumeSignal.current = resumeSignal;
    if (!enabled || !controlRef.current) {
      return;
    }
    // New data arrived through a foreground fetch
    setLastUpdated(new Date());
    controlRef.current.markFresh();
    if (failureRef.current) {
      failureRef.current = null;
      setFailure(null);
      resetQuietErrorGuard();
      controlRef.current.resume();
    }
  }, [resumeSignal]);

  return { lastUpdated, failure, isStale: enabled && isStale };
};

export default useAutoRefresh;
