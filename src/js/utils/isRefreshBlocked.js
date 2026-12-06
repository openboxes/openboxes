// Anything in this list means the user is in the middle of something that a silent
// data swap would disturb. Each selector was checked against what the component renders.
const BLOCKING_SELECTORS = [
  // ContextMenu trigger while its popover is open
  '[data-context-menu-open="true"]',
  // confirmAlert and the login modal (react-confirm-alert)
  '.react-confirm-alert',
  '.react-confirm-alert-overlay',
  // react-modal (RejectRequestModal) and bootstrap modals. A bare [role="dialog"] is not enough:
  // third-party widgets keep collapsed dialog containers in the page.
  '.ReactModal__Overlay--after-open',
  '.modal.show',
  // FilterSelectField renders its menu in a portal under #root, outside the filters
  '.filter-select__dropdown',
  // react-datepicker renders its popper in a portal
  '.react-datepicker-popper',
  // bootstrap Export dropdown
  '.list-page-list-section .dropdown-menu.show',
  // TablePagination page-size select (react-select renders its menu only while open). The
  // pagination bar is remounted on every table render, which would close it.
  '.table-pagination-select__menu',
].join(', ');

// Text-entry controls a data swap could interrupt. Focus resting on a button (Search, Clear)
// after the user applied a filter must not hold the refresh back.
const TEXT_ENTRY_SELECTOR = [
  'input:not([type="button"]):not([type="submit"]):not([type="reset"]):not([type="checkbox"]):not([type="radio"])',
  'textarea',
  'select',
  '[contenteditable="true"]',
].join(', ');

const FILTERS_SELECTOR = '.list-page-filters';

// The page-jump box in TablePagination; a remount would wipe what the user is typing
const PAGE_JUMP_SELECTOR = '.table-pagination__current-page input';

const isRefreshBlocked = (root = document) => {
  if (root.querySelector(BLOCKING_SELECTORS)) {
    return true;
  }
  const { activeElement } = root;
  if (!activeElement || !activeElement.closest) {
    return false;
  }
  if (activeElement.matches(PAGE_JUMP_SELECTOR)) {
    return true;
  }
  return !!activeElement.closest(FILTERS_SELECTOR) && activeElement.matches(TEXT_ENTRY_SELECTOR);
};

export default isRefreshBlocked;
