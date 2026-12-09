import React from 'react';

import {
  act, fireEvent, render, screen,
} from '@testing-library/react';
import { Provider } from 'react-redux';
import { MemoryRouter } from 'react-router-dom';
import { sessionStore } from 'regression-tests/__mocks__/screenHarness';

import '@testing-library/jest-dom';

// eslint-disable-next-line global-require
jest.mock('utils/apiClient', () => require('regression-tests/__mocks__/screenApiClient').default());
jest.mock('react-icons/all', () => new Proxy({}, { get: () => () => null }));
jest.mock('hooks/list-pages/outbound/useOutboundListTableData', () => jest.fn());
jest.mock('hooks/list-pages/useAutoRefresh', () => jest.fn());
// Counts table renders; everything else is the real data table
jest.mock('components/DataTable', () => {
  const actual = jest.requireActual('components/DataTable');
  // eslint-disable-next-line global-require
  const ReactActual = require('react');
  const renders = jest.fn();
  const CountingDataTable = ReactActual.forwardRef((props, ref) => {
    renders();
    return ReactActual.createElement(actual.default, { ...props, ref });
  });
  CountingDataTable.renders = renders;
  return { __esModule: true, default: CountingDataTable, TableCell: actual.TableCell };
});

/* eslint-disable import/first,import/order */
import DataTable from 'components/DataTable';
import StockMovementOutboundTable from 'components/stock-movement/outbound/StockMovementOutboundTable';
import useOutboundListTableData from 'hooks/list-pages/outbound/useOutboundListTableData';
import useAutoRefresh from 'hooks/list-pages/useAutoRefresh';
/* eslint-enable import/first,import/order */

const STORAGE_KEY = 'outboundList.autoRefresh';

const renderTable = () => render(
  <Provider store={sessionStore()}>
    <MemoryRouter>
      <StockMovementOutboundTable
        filterParams={{ direction: 'OUTBOUND' }}
        isRequestsOpen={false}
      />
    </MemoryRouter>
  </Provider>,
);

describe('Outbound list auto-refresh switch', () => {
  let tableData;
  let refreshInBackground;
  let hookState;
  let setHookState;
  let loading;

  const tableHook = () => ({
    tableData,
    tableRef: { current: null },
    loading,
    onFetchHandler: jest.fn(),
    refreshInBackground,
    exportStockMovements: jest.fn(),
    exportPendingShipmentItems: jest.fn(),
    deleteConfirmAlert: jest.fn(),
    approveRequest: jest.fn(),
    rejectRequest: jest.fn(),
    rollbackRequest: jest.fn(),
  });

  beforeEach(() => {
    window.localStorage.clear();
    tableData = { data: [], pages: 1, totalCount: 0 };
    refreshInBackground = jest.fn();
    loading = false;
    hookState = { lastUpdated: null, failure: null, isStale: false };
    // Holds the status in state of whichever component calls the hook, as the real hook does
    useAutoRefresh.mockImplementation(() => {
      const [state, setState] = React.useState(hookState);
      setHookState = setState;
      return state;
    });
    useOutboundListTableData.mockImplementation(() => tableHook());
  });

  afterEach(() => {
    jest.restoreAllMocks();
    jest.clearAllMocks();
  });

  const lastHookArgs = () => useAutoRefresh.mock.calls[useAutoRefresh.mock.calls.length - 1][0];
  const status = () => screen.getByTestId('auto-refresh-status');

  it('renders the switch off by default, next to its label', () => {
    renderTable();

    expect(screen.getByTestId('auto-refresh-switch')).not.toBeChecked();
    expect(screen.getByLabelText('Auto-refresh')).toBe(screen.getByTestId('auto-refresh-switch'));
    expect(lastHookArgs().enabled).toBe(false);
  });

  it('stores the choice when the switch is toggled', () => {
    renderTable();

    fireEvent.click(screen.getByTestId('auto-refresh-switch'));

    expect(screen.getByTestId('auto-refresh-switch')).toBeChecked();
    expect(window.localStorage.getItem(STORAGE_KEY)).toBe('true');
    expect(lastHookArgs().enabled).toBe(true);

    fireEvent.click(screen.getByTestId('auto-refresh-switch'));

    expect(window.localStorage.getItem(STORAGE_KEY)).toBe('false');
    expect(lastHookArgs().enabled).toBe(false);
  });

  it('reads the stored choice on mount', () => {
    window.localStorage.setItem(STORAGE_KEY, 'true');

    renderTable();

    expect(screen.getByTestId('auto-refresh-switch')).toBeChecked();
    expect(lastHookArgs().enabled).toBe(true);
  });

  it('renders off and keeps working when localStorage throws', () => {
    const original = Object.getOwnPropertyDescriptor(window, 'localStorage');
    const denied = () => { throw new Error('denied'); };
    Object.defineProperty(window, 'localStorage', {
      configurable: true,
      value: { getItem: denied, setItem: denied },
    });

    try {
      renderTable();
      expect(screen.getByTestId('auto-refresh-switch')).not.toBeChecked();

      fireEvent.click(screen.getByTestId('auto-refresh-switch'));
      expect(screen.getByTestId('auto-refresh-switch')).toBeChecked();
    } finally {
      Object.defineProperty(window, 'localStorage', original);
    }
  });

  it('wires the hook to the background refresh', () => {
    renderTable();

    const args = lastHookArgs();
    expect(args.refresh).toBe(refreshInBackground);
    expect(args.resumeSignal).toBe(tableData);
    expect(args.isBlocked()).toBe(false);

    const openMenu = document.createElement('button');
    openMenu.setAttribute('data-context-menu-open', 'true');
    document.body.appendChild(openMenu);
    try {
      expect(args.isBlocked()).toBe(true);
    } finally {
      openMenu.remove();
    }
    expect(args.isBlocked()).toBe(false);
  });

  it('blocks the refresh for 2 s after the pointer was used over the rows', () => {
    const now = jest.spyOn(Date, 'now').mockReturnValue(100000);
    renderTable();
    expect(lastHookArgs().isBlocked()).toBe(false);

    fireEvent.pointerMove(screen.getByTestId('outbound-list-rows'));
    expect(lastHookArgs().isBlocked()).toBe(true);
    now.mockReturnValue(101999);
    expect(lastHookArgs().isBlocked()).toBe(true);
    now.mockReturnValue(102000);
    expect(lastHookArgs().isBlocked()).toBe(false);

    fireEvent.wheel(screen.getByTestId('outbound-list-rows'));
    expect(lastHookArgs().isBlocked()).toBe(true);
  });

  it('blocks the refresh while the pointer is pressed over the rows and for 2 s after', () => {
    const now = jest.spyOn(Date, 'now').mockReturnValue(100000);
    renderTable();
    const rows = screen.getByTestId('outbound-list-rows');

    fireEvent.pointerDown(rows);
    now.mockReturnValue(110000);
    expect(lastHookArgs().isBlocked()).toBe(true);

    fireEvent.pointerUp(rows);
    now.mockReturnValue(111999);
    expect(lastHookArgs().isBlocked()).toBe(true);
    now.mockReturnValue(112000);
    expect(lastHookArgs().isBlocked()).toBe(false);

    fireEvent.pointerDown(rows);
    fireEvent.pointerLeave(rows);
    now.mockReturnValue(114000);
    expect(lastHookArgs().isBlocked()).toBe(false);
  });

  it('blocks the refresh while a manual fetch is loading', () => {
    const { rerender } = renderTable();
    expect(lastHookArgs().isBlocked()).toBe(false);

    loading = true;
    rerender(
      <Provider store={sessionStore()}>
        <MemoryRouter>
          <StockMovementOutboundTable
            filterParams={{ direction: 'OUTBOUND' }}
            isRequestsOpen={false}
          />
        </MemoryRouter>
      </Provider>,
    );

    expect(lastHookArgs().isBlocked()).toBe(true);
  });

  it('does not re-render the table when the refresh status changes', () => {
    window.localStorage.setItem(STORAGE_KEY, 'true');
    renderTable();
    const rendersBefore = DataTable.renders.mock.calls.length;
    expect(rendersBefore).toBeGreaterThan(0);

    act(() => {
      setHookState({ lastUpdated: new Date(2026, 11, 5, 9, 10, 5), failure: null, isStale: false });
    });
    expect(status()).toHaveTextContent('Updated 9:10 am');
    act(() => {
      setHookState({ lastUpdated: new Date(2026, 11, 5, 9, 10, 5), failure: null, isStale: true });
    });
    expect(status()).toHaveTextContent('Paused');
    act(() => {
      setHookState({ lastUpdated: null, failure: 'other', isStale: true });
    });
    expect(status()).toHaveTextContent('Not updating');

    expect(DataTable.renders.mock.calls.length).toBe(rendersBefore);
  });

  it('shows nothing about updates before the first successful refresh', () => {
    window.localStorage.setItem(STORAGE_KEY, 'true');

    renderTable();

    expect(screen.queryByText(/Updated/)).toBeNull();
    expect(screen.queryByText('Not updating')).toBeNull();
    expect(screen.queryByText('Paused')).toBeNull();
  });

  it('shows when the list was last updated while the switch is on, outside the live region', () => {
    window.localStorage.setItem(STORAGE_KEY, 'true');
    hookState = { lastUpdated: new Date(2026, 11, 5, 9, 10, 5), failure: null, isStale: false };

    renderTable();

    expect(screen.getAllByTestId('auto-refresh-status')).toHaveLength(1);
    expect(status()).toHaveTextContent(/^Updated 9:10 am$/);
    expect(status()).not.toHaveAttribute('role');
    expect(screen.getByRole('status')).toHaveTextContent(/^$/);
  });

  it('uses a 12-hour clock without a leading zero or seconds, with pm for the afternoon', () => {
    window.localStorage.setItem(STORAGE_KEY, 'true');
    hookState = { lastUpdated: new Date(2026, 11, 5, 15, 4, 9), failure: null, isStale: false };

    renderTable();

    expect(screen.getByText('Updated 3:04 pm')).toBeInTheDocument();
  });

  it('hides the label while the switch is off', () => {
    hookState = { lastUpdated: new Date(2026, 11, 5, 9, 10, 5), failure: 'other', isStale: true };

    renderTable();

    expect(screen.queryByTestId('auto-refresh-status')).toBeNull();
    expect(screen.queryByText(/Updated/)).toBeNull();
    expect(screen.queryByText('Paused')).toBeNull();
    expect(screen.queryByText('Not updating')).toBeNull();
  });

  it('announces that it is not updating when the last refresh failed', () => {
    window.localStorage.setItem(STORAGE_KEY, 'true');
    hookState = { lastUpdated: new Date(2026, 11, 5, 9, 10, 5), failure: 'other', isStale: false };

    renderTable();

    expect(screen.getAllByTestId('auto-refresh-status')).toHaveLength(1);
    expect(status()).toHaveTextContent(/^Not updating$/);
    expect(status()).toHaveAttribute('role', 'status');
    expect(screen.queryByText(/Updated/)).toBeNull();
  });

  it('announces that it is paused when the list has not been refreshed for a while', () => {
    window.localStorage.setItem(STORAGE_KEY, 'true');
    hookState = { lastUpdated: new Date(2026, 11, 5, 9, 10, 5), failure: null, isStale: true };

    renderTable();

    expect(screen.getAllByTestId('auto-refresh-status')).toHaveLength(1);
    expect(status()).toHaveTextContent(/^Paused$/);
    expect(status()).toHaveAttribute('role', 'status');
  });

  it('says paused even before the first refresh', () => {
    window.localStorage.setItem(STORAGE_KEY, 'true');
    hookState = { lastUpdated: null, failure: null, isStale: true };

    renderTable();

    expect(status()).toHaveTextContent(/^Paused$/);
  });

  it('prefers not updating over paused', () => {
    window.localStorage.setItem(STORAGE_KEY, 'true');
    hookState = { lastUpdated: new Date(2026, 11, 5, 9, 10, 5), failure: 'other', isStale: true };

    renderTable();

    expect(status()).toHaveTextContent(/^Not updating$/);
  });
});
