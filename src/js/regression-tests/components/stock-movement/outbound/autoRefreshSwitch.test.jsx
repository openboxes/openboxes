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

/* eslint-disable import/first,import/order */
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
    useAutoRefresh.mockImplementation(() => hookState);
    useOutboundListTableData.mockImplementation(() => tableHook());
  });

  afterEach(() => {
    jest.restoreAllMocks();
    jest.clearAllMocks();
  });

  const lastHookArgs = () => useAutoRefresh.mock.calls[useAutoRefresh.mock.calls.length - 1][0];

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

  it('wires the hook to the background refresh without retrying on error', () => {
    renderTable();

    const args = lastHookArgs();
    expect(args.refresh).toBe(refreshInBackground);
    expect(args.retryOnError).toBe(false);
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

  it('blocks the refresh while a manual fetch is loading', () => {
    renderTable();
    const { isBlocked } = lastHookArgs();
    expect(isBlocked()).toBe(false);

    loading = true;
    act(() => {
      fireEvent.click(screen.getByTestId('auto-refresh-switch'));
    });

    expect(isBlocked()).toBe(true);
  });

  it('shows nothing about updates before the first successful refresh', () => {
    window.localStorage.setItem(STORAGE_KEY, 'true');

    renderTable();

    expect(screen.queryByText(/Updated/)).toBeNull();
    expect(screen.queryByText('Not updating')).toBeNull();
  });

  it('shows when the list was last updated while the switch is on', () => {
    window.localStorage.setItem(STORAGE_KEY, 'true');
    hookState = { lastUpdated: new Date(2026, 11, 5, 9, 10, 5), failure: null, isStale: false };

    renderTable();

    expect(screen.getByText('Updated 09:10:05 AM')).toBeInTheDocument();
  });

  it('uses a 12-hour clock with AM/PM for the afternoon', () => {
    window.localStorage.setItem(STORAGE_KEY, 'true');
    hookState = { lastUpdated: new Date(2026, 11, 5, 15, 4, 9), failure: null, isStale: false };

    renderTable();

    expect(screen.getByText('Updated 03:04:09 PM')).toBeInTheDocument();
  });

  it('hides the label while the switch is off', () => {
    hookState = { lastUpdated: new Date(2026, 11, 5, 9, 10, 5), failure: null, isStale: false };

    renderTable();

    expect(screen.queryByText(/Updated/)).toBeNull();
  });

  it('says it is not updating when the refresh has backed off', () => {
    window.localStorage.setItem(STORAGE_KEY, 'true');
    hookState = { lastUpdated: new Date(2026, 11, 5, 9, 10, 5), failure: 'other', isStale: false };

    renderTable();

    expect(screen.getByText('Not updating')).toBeInTheDocument();
    expect(screen.queryByText(/Updated/)).toBeNull();
  });

  it('says it is paused when the list has not been refreshed for a while', () => {
    window.localStorage.setItem(STORAGE_KEY, 'true');
    hookState = { lastUpdated: new Date(2026, 11, 5, 9, 10, 5), failure: null, isStale: true };

    renderTable();

    expect(screen.getByTestId('auto-refresh-status')).toHaveTextContent(/^Paused$/);
  });

  it('says paused even before the first refresh', () => {
    window.localStorage.setItem(STORAGE_KEY, 'true');
    hookState = { lastUpdated: null, failure: null, isStale: true };

    renderTable();

    expect(screen.getByText('Paused')).toBeInTheDocument();
  });

  it('prefers not updating over paused', () => {
    window.localStorage.setItem(STORAGE_KEY, 'true');
    hookState = { lastUpdated: new Date(2026, 11, 5, 9, 10, 5), failure: 'other', isStale: true };

    renderTable();

    expect(screen.getByTestId('auto-refresh-status')).toHaveTextContent(/^Not updating$/);
  });

  it('hides paused while the switch is off', () => {
    hookState = { lastUpdated: null, failure: null, isStale: true };

    renderTable();

    expect(screen.queryByText('Paused')).toBeNull();
  });

  it('announces the status in one live region', () => {
    window.localStorage.setItem(STORAGE_KEY, 'true');
    hookState = { lastUpdated: new Date(2026, 11, 5, 9, 10, 5), failure: null, isStale: false };

    renderTable();

    const status = screen.getAllByTestId('auto-refresh-status');
    expect(status).toHaveLength(1);
    expect(status[0]).toHaveAttribute('role', 'status');
    expect(status[0]).toHaveTextContent('Updated 09:10:05 AM');
  });
});
