import { act, renderHook } from '@testing-library/react-hooks';
import queryString from 'query-string';
import { useSelector } from 'react-redux';

import useTableData from 'hooks/list-pages/useTableData';
import apiClient from 'utils/apiClient';

jest.mock('react-redux', () => ({
  useSelector: jest.fn(),
}));
jest.mock('utils/apiClient', () => ({
  __esModule: true,
  default: { get: jest.fn() },
}));

const URL = '/api/stockMovements';

const flushPromises = async () => {
  for (let i = 0; i < 10; i += 1) {
    // eslint-disable-next-line no-await-in-loop
    await Promise.resolve();
  }
};

describe('useTableData', () => {
  let session;
  let table;
  let getParams;
  let onFetchedData;

  // The data table normally attaches itself to tableRef before the hook's effects run;
  // attach a stub during render to reproduce that.
  const renderTableData = (overrides = {}) => renderHook((props) => {
    const hook = useTableData(props);
    if (!hook.tableRef.current) {
      hook.tableRef.current = table;
    }
    return hook;
  }, {
    initialProps: {
      filterParams: { status: 'PENDING' },
      url: URL,
      errorMessageId: 'react.error.label',
      defaultErrorMessage: 'Unable to fetch',
      getParams,
      onFetchedData,
      defaultSorting: { sort: 'dateCreated', order: 'desc' },
      ...overrides,
    },
  });

  beforeEach(() => {
    jest.clearAllMocks();
    session = { currentLocation: { id: 'loc-1', name: 'Main' } };
    useSelector.mockImplementation((selector) => selector({
      session,
      localize: { languages: [], translations: {}, options: {} },
    }));
    table = { state: { page: 0 }, fireFetchData: jest.fn(), onPageChange: jest.fn() };
    getParams = jest.fn(({ offset, sortingParams }) => ({ offset, ...sortingParams }));
    onFetchedData = jest.fn();
    apiClient.get.mockResolvedValue({ data: { data: [{ id: 'a' }], totalCount: 25 } });
  });

  it('starts empty and asks the table to fetch on mount', () => {
    const { result } = renderTableData();

    expect(result.current.loading).toBe(false);
    expect(result.current.tableData).toEqual({
      data: [], pages: -1, totalCount: 0, currentParams: {},
    });
    expect(table.fireFetchData).toHaveBeenCalledTimes(1);
    expect(table.onPageChange).not.toHaveBeenCalled();
  });

  it('resets the table to the first page instead of fetching when it is past page 0', () => {
    table.state.page = 3;
    renderTableData();

    expect(table.onPageChange).toHaveBeenCalledWith(0);
    expect(table.fireFetchData).not.toHaveBeenCalled();
  });

  it('refetches when filter params change and replaces the cancel token', () => {
    const { result, rerender } = renderTableData();
    const firstSource = result.current.sourceRef.current;

    rerender({
      filterParams: { status: 'SHIPPED' },
      url: URL,
      getParams,
      defaultSorting: {},
    });

    expect(table.fireFetchData).toHaveBeenCalledTimes(2);
    expect(result.current.sourceRef.current).not.toBe(firstSource);
  });

  it('fetches with offset, table sorting and the current location, then stores the page', async () => {
    const { result } = renderTableData();

    result.current.onFetchHandler({ page: 2, pageSize: 10, sorted: [{ id: 'name', desc: true }] });
    expect(result.current.loading).toBe(true);
    await flushPromises();

    expect(getParams).toHaveBeenCalledWith({
      offset: 20,
      currentLocation: session.currentLocation,
      state: { page: 2, pageSize: 10, sorted: [{ id: 'name', desc: true }] },
      sortingParams: { sort: 'name', order: 'desc' },
    });
    const [url, config] = apiClient.get.mock.calls[0];
    expect(url).toBe(URL);
    expect(config.params).toEqual({ offset: 20, sort: 'name', order: 'desc' });
    expect(config.cancelToken).toBe(result.current.sourceRef.current.token);
    expect(config.paramsSerializer({ a: [1, 2] })).toBe(queryString.stringify({ a: [1, 2] }));
    expect(result.current.tableData).toEqual({
      data: [{ id: 'a' }],
      totalCount: 25,
      pages: 3,
      currentParams: { offset: 20, sort: 'name', order: 'desc' },
    });
    expect(onFetchedData).toHaveBeenCalledWith({ data: [{ id: 'a' }], totalCount: 25 });
    expect(result.current.loading).toBe(false);
  });

  it('uses ascending order for an ascending column and the default sorting when unsorted', async () => {
    const { result } = renderTableData({ onFetchedData: undefined });

    result.current.onFetchHandler({ page: 0, pageSize: 5, sorted: [{ id: 'code', desc: false }] });
    result.current.onFetchHandler({ page: 0, pageSize: 5, sorted: [] });
    await flushPromises();

    expect(getParams.mock.calls[0][0].sortingParams).toEqual({ sort: 'code', order: 'asc' });
    expect(getParams.mock.calls[0][0].offset).toBe(0);
    expect(getParams.mock.calls[1][0].sortingParams).toEqual({ sort: 'dateCreated', order: 'desc' });
    expect(result.current.tableData.pages).toBe(5);
  });

  it('does not fetch while there are no filter params', () => {
    const { result } = renderTableData({ filterParams: {} });

    result.current.onFetchHandler({ page: 0, pageSize: 10 });

    expect(apiClient.get).not.toHaveBeenCalled();
    expect(result.current.loading).toBe(false);
  });

  it('rejects with the translated default message when the request fails', async () => {
    // The rejection is not returned to the caller (nothing can handle it), so capture it where
    // it is created and hand back a settled promise to keep the run free of unhandled rejections
    const rejections = [];
    const originalReject = Promise.reject.bind(Promise);
    apiClient.get.mockImplementation(() => originalReject(new Error('boom')));
    const rejectSpy = jest.spyOn(Promise, 'reject').mockImplementation((reason) => {
      rejections.push(reason);
      return Promise.resolve();
    });
    const { result } = renderTableData();

    result.current.onFetchHandler({ page: 0, pageSize: 10 });
    await flushPromises();
    rejectSpy.mockRestore();

    expect(result.current.loading).toBe(false);
    expect(result.current.tableData.data).toEqual([]);
    expect(onFetchedData).not.toHaveBeenCalled();
    expect(rejections.map((error) => error.message)).toEqual(['Unable to fetch']);
  });

  it('cancels the pending request on unmount when a location is set', () => {
    const { result, unmount } = renderTableData();
    const cancel = jest.spyOn(result.current.sourceRef.current, 'cancel');

    unmount();

    expect(cancel).toHaveBeenCalledWith('Fetching canceled');
  });

  it('does not cancel on unmount without a current location', () => {
    session.currentLocation = null;
    const { result, unmount } = renderTableData();
    const cancel = jest.spyOn(result.current.sourceRef.current, 'cancel');

    unmount();

    expect(cancel).not.toHaveBeenCalled();
  });
  describe('refreshInBackground', () => {
    const tableState = (overrides = {}) => ({
      page: 2, pageSize: 10, sorted: [{ id: 'identifier', desc: true }], ...overrides,
    });
    const refresh = async (result) => {
      const outcome = await result.current.refreshInBackground();
      await flushPromises();
      return outcome;
    };

    it('keeps page, pageSize and sort', async () => {
      table.state = tableState();
      const { result } = renderTableData();

      const outcome = await refresh(result);

      expect(outcome).toEqual({ ok: true });
      const [url, config] = apiClient.get.mock.calls[0];
      expect(url).toBe(URL);
      expect(config.params).toEqual({ offset: 20, sort: 'identifier', order: 'desc' });
      expect(config.quietErrors).toBe(true);
      expect(config.timeout).toBe(25000);
      expect(config.paramsSerializer({ a: [1, 2] })).toBe(queryString.stringify({ a: [1, 2] }));
      expect(result.current.tableData).toEqual({
        data: [{ id: 'a' }],
        totalCount: 25,
        pages: 3,
        currentParams: { offset: 20, sort: 'identifier', order: 'desc' },
      });
      expect(onFetchedData).toHaveBeenCalledWith({ data: [{ id: 'a' }], totalCount: 25 });
    });

    it('does not set loading', async () => {
      table.state = tableState();
      const seen = [];
      const { result } = renderHook(() => {
        const hook = useTableData({
          filterParams: { status: 'PENDING' },
          url: URL,
          getParams,
          defaultSorting: {},
        });
        hook.tableRef.current = table;
        seen.push(hook.loading);
        return hook;
      });

      await result.current.refreshInBackground();
      await flushPromises();

      expect(seen.every((value) => value === false)).toBe(true);
      expect(result.current.loading).toBe(false);
    });

    it('uses the default sorting when the table is unsorted', async () => {
      table.state = tableState({ page: 0, sorted: [] });
      const { result } = renderTableData();

      await refresh(result);

      expect(apiClient.get.mock.calls[0][1].params).toEqual({ offset: 0, sort: 'dateCreated', order: 'desc' });
    });

    it('uses the current filter params and getParams after a rerender', async () => {
      table.state = tableState({ page: 0 });
      const { result, rerender } = renderTableData();
      const newGetParams = jest.fn(() => ({ fresh: true }));

      rerender({
        filterParams: { status: 'SHIPPED' },
        url: URL,
        getParams: newGetParams,
        defaultSorting: {},
      });
      await refresh(result);

      expect(getParams).not.toHaveBeenCalled();
      expect(apiClient.get.mock.calls[0][1].params).toEqual({ fresh: true });
    });

    it('clamps a vanished page and leaves the rows and freshness to the follow-up fetch', async () => {
      table.state = tableState();
      const { result } = renderTableData();
      act(() => { result.current.onFetchHandler(tableState()); });
      await flushPromises();
      const before = result.current.tableData;
      expect(before.data).toEqual([{ id: 'a' }]);
      onFetchedData.mockClear();
      table.onPageChange.mockClear();
      apiClient.get.mockResolvedValue({ data: { data: [], totalCount: 15 } });

      const outcome = await refresh(result);

      expect(outcome).toEqual({ ok: true, skipped: true });
      expect(table.onPageChange).toHaveBeenCalledTimes(1);
      expect(table.onPageChange).toHaveBeenCalledWith(1);
      expect(result.current.tableData).toBe(before);
      expect(onFetchedData).not.toHaveBeenCalled();
    });

    it('moves to the first page when nothing is left while on a later page', async () => {
      table.state = tableState();
      const { result } = renderTableData();
      act(() => { result.current.onFetchHandler(tableState()); });
      await flushPromises();
      const before = result.current.tableData;
      onFetchedData.mockClear();
      table.onPageChange.mockClear();
      apiClient.get.mockResolvedValue({ data: { data: [], totalCount: 0 } });

      const outcome = await refresh(result);

      expect(outcome).toEqual({ ok: true, skipped: true });
      expect(table.onPageChange).toHaveBeenCalledTimes(1);
      expect(table.onPageChange).toHaveBeenCalledWith(0);
      expect(result.current.tableData).toBe(before);
      expect(onFetchedData).not.toHaveBeenCalled();
    });

    it('swaps in empty data when nothing is left on the first page', async () => {
      table.state = tableState({ page: 0 });
      apiClient.get.mockResolvedValue({ data: { data: [], totalCount: 0 } });
      const { result } = renderTableData();
      table.onPageChange.mockClear();

      const outcome = await refresh(result);

      expect(outcome).toEqual({ ok: true });
      expect(table.onPageChange).not.toHaveBeenCalled();
      expect(result.current.tableData).toEqual({
        data: [],
        totalCount: 0,
        pages: 0,
        currentParams: { offset: 0, sort: 'identifier', order: 'desc' },
      });
    });

    it('resolves { ok: false, status: 401 } on a 401 and leaves tableData unchanged', async () => {
      table.state = tableState();
      apiClient.get.mockRejectedValue({ response: { status: 401 } });
      const { result } = renderTableData();
      const before = result.current.tableData;

      const outcome = await refresh(result);

      expect(outcome).toEqual({ ok: false, status: 401 });
      expect(result.current.tableData).toBe(before);
      expect(onFetchedData).not.toHaveBeenCalled();
    });

    it('resolves { ok: false, status: null } on a network error', async () => {
      table.state = tableState();
      apiClient.get.mockRejectedValue(new Error('Network Error'));
      const { result } = renderTableData();

      expect(await refresh(result)).toEqual({ ok: false, status: null });
    });

    it('skips without a request when the table is not attached or there are no filter params', async () => {
      const detached = renderTableData();
      detached.result.current.tableRef.current = null;
      const detachedOutcome = await detached.result.current.refreshInBackground();
      expect(detachedOutcome).toEqual({ ok: true, skipped: true });

      const second = renderTableData({ filterParams: {} });
      expect(await refresh(second.result)).toEqual({ ok: true, skipped: true });
      expect(apiClient.get).not.toHaveBeenCalled();
    });

    it('discards the response when a manual fetch started after it', async () => {
      table.state = tableState();
      let resolveBackground;
      apiClient.get.mockImplementationOnce(() => new Promise((resolve) => {
        resolveBackground = resolve;
      }));
      const { result } = renderTableData();

      const pending = result.current.refreshInBackground();
      apiClient.get.mockResolvedValueOnce({ data: { data: [{ id: 'manual' }], totalCount: 1 } });
      result.current.onFetchHandler(tableState({ page: 0 }));
      await flushPromises();
      resolveBackground({ data: { data: [{ id: 'stale' }], totalCount: 25 } });
      await flushPromises();

      expect(await pending).toEqual({ ok: true, skipped: true });
      expect(result.current.tableData.data).toEqual([{ id: 'manual' }]);
      expect(onFetchedData).toHaveBeenCalledTimes(1);
    });

    it('discards the response when the filter params changed after it started', async () => {
      table.state = tableState();
      let resolveBackground;
      apiClient.get.mockImplementationOnce(() => new Promise((resolve) => {
        resolveBackground = resolve;
      }));
      const { result, rerender } = renderTableData();

      const pending = result.current.refreshInBackground();
      rerender({
        filterParams: { status: 'SHIPPED' }, url: URL, getParams, defaultSorting: {},
      });
      resolveBackground({ data: { data: [{ id: 'stale' }], totalCount: 25 } });
      await flushPromises();

      expect(await pending).toEqual({ ok: true, skipped: true });
      expect(result.current.tableData.data).toEqual([]);
    });

    it('discards a failure when a manual fetch started after it', async () => {
      table.state = tableState();
      let rejectBackground;
      apiClient.get.mockImplementationOnce(() => new Promise((resolve, reject) => {
        rejectBackground = reject;
      }));
      const { result } = renderTableData();

      const pending = result.current.refreshInBackground();
      apiClient.get.mockResolvedValueOnce({ data: { data: [{ id: 'manual' }], totalCount: 1 } });
      act(() => { result.current.onFetchHandler(tableState({ page: 0 })); });
      await flushPromises();
      rejectBackground({ response: { status: 500 } });
      await flushPromises();

      expect(await pending).toEqual({ ok: true, skipped: true });
      expect(result.current.tableData.data).toEqual([{ id: 'manual' }]);
    });

    it('discards the response when shouldApply says no', async () => {
      table.state = tableState();
      const { result } = renderTableData();
      const before = result.current.tableData;
      table.onPageChange.mockClear();
      const shouldApply = jest.fn(() => false);

      const outcome = await result.current.refreshInBackground({ shouldApply });
      await flushPromises();

      expect(outcome).toEqual({ ok: true, skipped: true });
      expect(shouldApply).toHaveBeenCalledTimes(1);
      expect(result.current.tableData).toBe(before);
      expect(onFetchedData).not.toHaveBeenCalled();
      expect(table.onPageChange).not.toHaveBeenCalled();
    });

    it('does not move to another page when shouldApply says no', async () => {
      table.state = tableState();
      apiClient.get.mockResolvedValue({ data: { data: [], totalCount: 15 } });
      const { result } = renderTableData();
      table.onPageChange.mockClear();

      const outcome = await result.current.refreshInBackground({ shouldApply: () => false });
      await flushPromises();

      expect(outcome).toEqual({ ok: true, skipped: true });
      expect(table.onPageChange).not.toHaveBeenCalled();
    });

    it('applies the response when shouldApply says yes', async () => {
      table.state = tableState();
      const { result } = renderTableData();

      const outcome = await result.current.refreshInBackground({ shouldApply: () => true });
      await flushPromises();

      expect(outcome).toEqual({ ok: true });
      expect(result.current.tableData.data).toEqual([{ id: 'a' }]);
    });

    it('discards the response when the location changed after it started', async () => {
      table.state = tableState();
      let resolveBackground;
      apiClient.get.mockImplementationOnce(() => new Promise((resolve) => {
        resolveBackground = resolve;
      }));
      const { result, rerender } = renderTableData();
      const fetchesBefore = table.fireFetchData.mock.calls.length;

      const pending = result.current.refreshInBackground();
      session = { currentLocation: { id: 'loc-2', name: 'Other' } };
      rerender();
      resolveBackground({ data: { data: [{ id: 'stale' }], totalCount: 25 } });
      await flushPromises();

      // Same filter params, so only the location change can have invalidated the request
      expect(table.fireFetchData.mock.calls.length).toBe(fetchesBefore);
      expect(await pending).toEqual({ ok: true, skipped: true });
      expect(result.current.tableData.data).toEqual([]);
    });

    it('is canceled on unmount and resolves as skipped', async () => {
      table.state = tableState();
      apiClient.get.mockImplementationOnce((url, config) => new Promise((resolve, reject) => {
        config.cancelToken.promise.then((reason) => reject(reason));
      }));
      const { result, unmount } = renderTableData();

      const pending = result.current.refreshInBackground();
      unmount();

      expect(apiClient.get.mock.calls[0][1].cancelToken).toBeDefined();
      expect(await pending).toEqual({ ok: true, skipped: true });
    });
  });
});
