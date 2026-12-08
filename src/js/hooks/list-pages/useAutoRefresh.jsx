import { useEffect, useRef, useState } from 'react';

import { useSelector } from 'react-redux';
import { getAutoRefreshInterval, getOnline } from 'selectors';

import {
  AUTO_REFRESH_DEFAULT_INTERVAL_MS,
  AUTO_REFRESH_MIN_INTERVAL_MS,
  AUTO_REFRESH_MISSED_TICKS_BEFORE_PAUSED,
} from 'consts/autoRefresh';
import usePageVisibility from 'hooks/usePageVisibility';
import { resetQuietErrorGuard } from 'utils/apiClient';

const FAILED_REFRESH = { ok: false, status: null };

const getFailureType = (status) => (status === 401 ? 'auth' : 'other');

const useAutoRefresh = ({
  enabled,
  refresh,
  isBlocked,
  resumeSignal,
}) => {
  const configuredInterval = useSelector(getAutoRefreshInterval);
  const interval = Math.max(
    configuredInterval || AUTO_REFRESH_DEFAULT_INTERVAL_MS,
    AUTO_REFRESH_MIN_INTERVAL_MS,
  );
  const online = useSelector(getOnline);
  const isVisible = usePageVisibility();

  const [lastUpdated, setLastUpdated] = useState(null);
  const [failure, setFailure] = useState(null);
  const [missedTicks, setMissedTicks] = useState(0);

  // A failed refresh does not stop the timer: an unattended screen has to recover by itself
  // once the server is back. The requests are quiet, so retrying raises no notifications.
  const isRunning = enabled && isVisible;

  // The timer outlives the render that started it, so it reads the current values from here
  const latestRef = useRef({});
  latestRef.current = {
    enabled, isRunning, refresh, isBlocked, online,
  };
  const mountedRef = useRef(true);
  const inFlightRef = useRef(false);
  const wasHiddenRef = useRef(false);
  const previousResumeSignalRef = useRef(resumeSignal);

  const isActive = () => mountedRef.current && latestRef.current.enabled;

  const markFresh = () => {
    setLastUpdated(new Date());
    setMissedTicks(0);
    setFailure(null);
    resetQuietErrorGuard();
  };

  const markMissed = () => setMissedTicks((count) => count + 1);

  const canRefresh = () => {
    const { online: isOnline, isBlocked: isUserBusy } = latestRef.current;
    return !inFlightRef.current && isOnline && !isUserBusy();
  };

  // The response is dropped when the hook was turned off or the user started something while
  // the request was in flight
  const shouldApply = () => isActive() && !latestRef.current.isBlocked();

  const requestRefresh = async () => {
    inFlightRef.current = true;
    try {
      return (await latestRef.current.refresh({ shouldApply })) ?? { ok: true, skipped: true };
    } catch (e) {
      return FAILED_REFRESH;
    } finally {
      inFlightRef.current = false;
    }
  };

  const tick = async () => {
    if (!latestRef.current.isRunning) {
      return;
    }
    if (!canRefresh()) {
      markMissed();
      return;
    }
    const result = await requestRefresh();
    if (!isActive()) {
      return;
    }
    if (!result.ok) {
      setFailure(getFailureType(result.status));
      return;
    }
    if (result.skipped) {
      markMissed();
      return;
    }
    markFresh();
  };

  useEffect(() => () => {
    mountedRef.current = false;
  }, []);

  useEffect(() => {
    if (enabled) {
      // An update time from before the switch was last turned off says nothing about now
      setLastUpdated(null);
      resetQuietErrorGuard();
    } else {
      setFailure(null);
      setMissedTicks(0);
    }
  }, [enabled]);

  useEffect(() => {
    if (!isRunning) {
      return undefined;
    }
    const intervalId = setInterval(tick, interval);
    return () => clearInterval(intervalId);
  }, [isRunning, interval]);

  // Coming back to the tab refreshes at once instead of waiting for the next tick
  useEffect(() => {
    if (!isVisible) {
      wasHiddenRef.current = true;
      return;
    }
    if (wasHiddenRef.current && isRunning) {
      tick();
    }
    wasHiddenRef.current = false;
  }, [isVisible]);

  // New data arrived through a foreground fetch
  useEffect(() => {
    if (previousResumeSignalRef.current === resumeSignal) {
      return;
    }
    previousResumeSignalRef.current = resumeSignal;
    if (enabled) {
      markFresh();
    }
  }, [resumeSignal]);

  return {
    lastUpdated,
    failure,
    isStale: enabled && missedTicks >= AUTO_REFRESH_MISSED_TICKS_BEFORE_PAUSED,
  };
};

export default useAutoRefresh;
