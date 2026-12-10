// Storage can be missing or throw (private mode, blocked site data); the switch then
// simply starts off and the choice is not remembered.
export const readAutoRefreshPreference = (storageKey) => {
  try {
    return window.localStorage.getItem(storageKey) === 'true';
  } catch (e) {
    return false;
  }
};

export const writeAutoRefreshPreference = (storageKey, on) => {
  try {
    window.localStorage.setItem(storageKey, on ? 'true' : 'false');
  } catch (e) {
    // The choice only lasts for this page view.
  }
};
