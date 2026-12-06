export const AUTO_REFRESH_STORAGE_KEY = 'outboundList.autoRefresh';

// Storage can be missing or throw (private mode, blocked site data); the switch then
// simply starts off and the choice is not remembered.
export const readAutoRefreshPreference = () => {
  try {
    return window.localStorage.getItem(AUTO_REFRESH_STORAGE_KEY) === 'true';
  } catch (e) {
    return false;
  }
};

export const writeAutoRefreshPreference = (on) => {
  try {
    window.localStorage.setItem(AUTO_REFRESH_STORAGE_KEY, on ? 'true' : 'false');
  } catch (e) {
    // The choice only lasts for this page view.
  }
};
