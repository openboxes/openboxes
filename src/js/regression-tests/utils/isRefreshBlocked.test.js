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
    document.body.innerHTML = '<div class="ReactModalPortal"><div class="ReactModal__Overlay ReactModal__Overlay--after-open"><div role="dialog" class="ReactModal__Content"></div></div></div>';

    expect(isRefreshBlocked()).toBe(true);
  });

  it('is false for a role="dialog" element outside an open modal', () => {
    // Third-party widgets can keep a collapsed dialog container in the page
    document.body.innerHTML = '<div id="beacon-container"><div role="dialog" aria-hidden="true"></div></div>';

    expect(isRefreshBlocked()).toBe(false);
  });

  it('is true while a bootstrap modal is shown', () => {
    document.body.innerHTML = '<div class="modal show"></div>';

    expect(isRefreshBlocked()).toBe(true);
  });

  it('is false while focus is in a field inside the filters', () => {
    // The filters are not re-rendered by a data swap, and a refresh uses the applied filters
    document.body.innerHTML = `<div class="list-page-filters">
      <input id="search" />
      <textarea id="notes"></textarea>
      <select id="status"><option>A</option></select>
      <div class="filter-select__control"><input id="select-input" type="text" /></div>
      <button id="search-button" type="submit">Search</button>
    </div>`;

    ['search', 'notes', 'status', 'select-input', 'search-button'].forEach((id) => {
      document.getElementById(id).focus();
      expect(document.activeElement.id).toBe(id);
      expect(isRefreshBlocked()).toBe(false);
    });
  });

  it('is true while a filter dropdown is open, even with focus in the filters', () => {
    document.body.innerHTML = `<div class="list-page-filters"><input id="search" /></div>
      <div id="root"><div class="filter-select__dropdown"></div></div>`;

    document.getElementById('search').focus();
    expect(isRefreshBlocked()).toBe(true);
  });

  describe('pagination', () => {
    // Mirrors TablePagination: a page-jump number input and a react-select page-size picker
    // whose menu is only rendered while open
    const pagination = (menuOpen) => `<div class="table-pagination d-flex">
      <div class="d-flex pages-selector">
        <nav>
          <button type="button" class="table-pagination__btn-previous"></button>
          <span class="table-pagination__current-page mx-2"><input id="page" type="number" min="1" max="3" value="1" /></span>
          <button type="button" id="next" class="table-pagination__btn-next"></button>
        </nav>
        <div class="d-flex ml-3">
          <div class="table-pagination-select css-2b097c-container">
            <div class="table-pagination-select__control">
              <div class="table-pagination-select__value-container">
                <div class="table-pagination-select__input"><input id="page-size" type="text" /></div>
              </div>
            </div>
            ${menuOpen ? '<div class="table-pagination-select__menu"><div class="table-pagination-select__menu-list"></div></div>' : ''}
          </div>
        </div>
      </div>
    </div>`;

    it('is true while the page-size menu is open', () => {
      document.body.innerHTML = pagination(true);

      expect(isRefreshBlocked()).toBe(true);
    });

    it('is false while the page-size menu is closed, even with focus on its input', () => {
      document.body.innerHTML = pagination(false);

      document.getElementById('page-size').focus();
      expect(isRefreshBlocked()).toBe(false);
    });

    it('is true while focus is in the page-jump box', () => {
      document.body.innerHTML = pagination(false);

      document.getElementById('page').focus();
      expect(isRefreshBlocked()).toBe(true);

      document.getElementById('next').focus();
      expect(isRefreshBlocked()).toBe(false);
    });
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
