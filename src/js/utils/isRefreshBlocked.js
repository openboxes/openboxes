// Anything in this list means the user is in the middle of something that a silent
// data swap would disturb. Each selector was checked against what the component renders.
const BLOCKING_SELECTORS = [
  // ContextMenu trigger while its popover is open
  '[data-context-menu-open="true"]',
  // confirmAlert and the login modal (react-confirm-alert)
  '.react-confirm-alert',
  '.react-confirm-alert-overlay',
  // react-modal content (RejectRequestModal) and bootstrap modals
  '[role="dialog"]',
  '.ReactModal__Overlay--after-open',
  '.modal.show',
  // FilterSelectField renders its menu in a portal under #root, outside the filters
  '.filter-select__dropdown',
  // react-datepicker renders its popper in a portal
  '.react-datepicker-popper',
  // bootstrap Export dropdown
  '.list-page-list-section .dropdown-menu.show',
].join(', ');

const FILTERS_SELECTOR = '.list-page-filters';

const isRefreshBlocked = (root = document) => {
  if (root.querySelector(BLOCKING_SELECTORS)) {
    return true;
  }
  const { activeElement } = root;
  return !!(activeElement && activeElement.closest && activeElement.closest(FILTERS_SELECTOR));
};

export default isRefreshBlocked;
