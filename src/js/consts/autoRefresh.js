// How many refreshes in a row may be skipped before the list is reported as paused
export const AUTO_REFRESH_MISSED_TICKS_BEFORE_PAUSED = 2;

// Used when the app configuration gives no interval
export const AUTO_REFRESH_DEFAULT_INTERVAL_MS = 30000;

// The list query is not cheap, so a configured interval never goes below this
export const AUTO_REFRESH_MIN_INTERVAL_MS = 5000;

// How long after the pointer last moved over the rows a refresh may swap them again
export const AUTO_REFRESH_POINTER_QUIET_MS = 2000;

// A background refresh that got no answer in this time counts as failed, so a request that
// hangs cannot hold back the following ones
export const AUTO_REFRESH_REQUEST_TIMEOUT_MS = 25000;
