import isRefreshBlocked from 'utils/isRefreshBlocked';

describe('isRefreshBlocked', () => {
  afterEach(() => {
    document.body.innerHTML = '';
  });

  it('is false on a bare page', () => {
    document.body.innerHTML = '<div id="root"><table></table></div>';

    expect(isRefreshBlocked()).toBe(false);
  });

  it('is true while a row context menu is open', () => {
    document.body.innerHTML = '<button data-context-menu-open="true"></button>';

    expect(isRefreshBlocked()).toBe(true);
  });

  it('is false for a context menu that is closed', () => {
    document.body.innerHTML = '<button data-testid="dropdown-toggle"></button>';

    expect(isRefreshBlocked()).toBe(false);
  });

  it('is true while a confirmation alert is shown', () => {
    document.body.innerHTML = '<div class="react-confirm-alert-overlay"><div class="react-confirm-alert"></div></div>';

    expect(isRefreshBlocked()).toBe(true);
  });

  it('is true while a modal dialog is open', () => {
    document.body.innerHTML = '<div class="ReactModalPortal"><div class="ReactModal__Overlay--after-open"><div role="dialog" class="modal-content"></div></div></div>';

    expect(isRefreshBlocked()).toBe(true);
  });

  it('is true while a bootstrap modal is shown', () => {
    document.body.innerHTML = '<div class="modal show"></div>';

    expect(isRefreshBlocked()).toBe(true);
  });

  it('is true while focus is inside the filters', () => {
    document.body.innerHTML = '<div class="list-page-filters"><input id="search" /></div><button id="other"></button>';

    document.getElementById('search').focus();
    expect(isRefreshBlocked()).toBe(true);

    document.getElementById('other').focus();
    expect(isRefreshBlocked()).toBe(false);
  });

  it('is true while a filter dropdown or date picker is open outside the filters', () => {
    document.body.innerHTML = '<div id="root"><div class="filter-select__dropdown"></div></div>';
    expect(isRefreshBlocked()).toBe(true);

    document.body.innerHTML = '<div class="react-datepicker-popper"></div>';
    expect(isRefreshBlocked()).toBe(true);
  });

  it('is true while the export dropdown is open', () => {
    document.body.innerHTML = '<div class="list-page-list-section"><div class="dropdown-menu show"></div></div>';

    expect(isRefreshBlocked()).toBe(true);
  });

  it('is false for a closed export dropdown', () => {
    document.body.innerHTML = '<div class="list-page-list-section"><div class="dropdown-menu"></div></div>';

    expect(isRefreshBlocked()).toBe(false);
  });

  it('queries the root it is given', () => {
    const root = document.implementation.createHTMLDocument('x');
    root.body.innerHTML = '<div class="react-confirm-alert"></div>';

    expect(isRefreshBlocked(root)).toBe(true);
    expect(isRefreshBlocked()).toBe(false);
  });
});
