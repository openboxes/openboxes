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

// Focus inside the filters is deliberately not a blocker: the filter form is not re-rendered
// by a data swap, and a refresh uses the applied filters, not what is being typed. Blocking
// on it would latch, because submitting with Enter or choosing a select option leaves focus
// in the field.

// The page-jump box in TablePagination; a remount would wipe what the user is typing
const PAGE_JUMP_SELECTOR = '.table-pagination__current-page input';

const isRefreshBlocked = (root = document) => {
  if (root.querySelector(BLOCKING_SELECTORS)) {
    return true;
  }
  const { activeElement } = root;
  return !!(activeElement && activeElement.matches && activeElement.matches(PAGE_JUMP_SELECTOR));
};

export default isRefreshBlocked;
