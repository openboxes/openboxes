import {
  useCallback, useEffect, useRef, useState,
} from 'react';

import { CancelToken, isCancel } from 'axios';
import _ from 'lodash';
import queryString from 'query-string';
import { getTranslate } from 'react-localize-redux';
import { useSelector } from 'react-redux';

import { AUTO_REFRESH_REQUEST_TIMEOUT_MS } from 'consts/autoRefresh';
import apiClient from 'utils/apiClient';
import { translateWithDefaultMessage } from 'utils/Translate';

const buildParams = (tableState, {
  currentLocation, getParams, defaultSorting,
}) => {
  const offset = tableState.page > 0 ? (tableState.page) * tableState.pageSize : 0;
  const sortingParams = (tableState.sorted?.length > 0 ? {
    sort: tableState.sorted[0].id,
    order: tableState.sorted[0].desc ? 'desc' : 'asc',
  } : defaultSorting);
  return getParams({
    offset,
    currentLocation,
    state: tableState,
    sortingParams,
  });
};

const paramsSerializer = (parameters) => queryString.stringify(parameters);

// Hook for managing data which is later populated in data table component.
const useTableData = ({
  filterParams,
  url,
  errorMessageId,
  defaultErrorMessage,
  getParams,
  onFetchedData,
  defaultSorting,
}) => {
  // Util ref for react-table to force the fetch of data
  const tableRef = useRef(null);
  // Cancel token/signal for fetching data
  const sourceRef = useRef(CancelToken.source());

  // Cancel token/signal for background refreshes, kept apart from the foreground one
  const backgroundSourceRef = useRef(CancelToken.source());
  // Bumped whenever a foreground fetch starts or the filters or location change, so that a
  // slower background response can tell it is out of date
  const requestSeqRef = useRef(0);
  // Latest inputs, so a refresh fired from a timer never reads a stale closure
  const latestRef = useRef({});

  const [loading, setLoading] = useState(false);
  const [tableData, setTableData] = useState({
    data: [],
    pages: -1,
    totalCount: 0,
    currentParams: {},
  });

  const {
    currentLocation,
    translate,
  } = useSelector((state) => ({
    currentLocation: state.session.currentLocation,
    translate: translateWithDefaultMessage(getTranslate(state.localize)),
  }));

  latestRef.current = {
    filterParams, url, getParams, defaultSorting, onFetchedData, currentLocation,
  };

  const fireFetchData = () => {
    // Each time we fetch, we want to 'reset' the token/signal
    sourceRef.current = CancelToken.source();
    // reset pagination on each search execution
    if (tableRef.current?.state?.page > 0) {
      // onPageChange(pageIndex) triggers fireFetchData() when pageIndex !== currenPage
      // which is why we are calling onPageChange(0) and fireFetchData() separately
      // by doing that we are trying to avoid double fetching
      tableRef.current.onPageChange(0);
    } else {
      tableRef.current.fireFetchData();
    }
  };

  const onFetchHandler = useCallback((tableState) => {
    if (!_.isEmpty(filterParams)) {
      requestSeqRef.current += 1;
      const params = buildParams(tableState, { currentLocation, getParams, defaultSorting });
      // Fetch data
      setLoading(true);
      apiClient.get(url, {
        params,
        paramsSerializer,
        cancelToken: sourceRef.current?.token,
      })
        .then((res) => {
          setTableData({
            data: res.data.data,
            totalCount: res.data.totalCount,
            pages: Math.ceil(res.data.totalCount / tableState.pageSize),
            currentParams: params,
          });
          if (onFetchedData) {
            onFetchedData(res.data);
          }
        })
        .catch(() => Promise.reject(new Error(translate(errorMessageId, defaultErrorMessage))))
        .finally(() => setLoading(false));
    }
  }, [filterParams]);

  // Re-fetches the page the user is looking at without touching the loading state or showing
  // errors. Never rejects. `shouldApply`, when given, is asked once the response is in; returning
  // false drops it (the user may have started something while the request was in flight).
  const refreshInBackground = useCallback(async ({ shouldApply } = {}) => {
    const latest = latestRef.current;
    const tableState = tableRef.current?.state;
    if (!tableState || _.isEmpty(latest.filterParams)) {
      return { ok: true, skipped: true };
    }
    const seq = requestSeqRef.current;
    const { token } = backgroundSourceRef.current;
    try {
      const params = buildParams(tableState, latest);
      const res = await apiClient.get(latest.url, {
        params,
        paramsSerializer,
        cancelToken: token,
        quietErrors: true,
        timeout: AUTO_REFRESH_REQUEST_TIMEOUT_MS,
      });
      if (seq !== requestSeqRef.current || token.reason) {
        return { ok: true, skipped: true };
      }
      if (shouldApply && !shouldApply()) {
        return { ok: true, skipped: true };
      }
      const pages = Math.ceil(res.data.totalCount / tableState.pageSize);
      if (tableState.page > 0 && tableState.page >= Math.max(pages, 1)) {
        // The page the user was on no longer exists: let the table fetch the last one (the
        // first one when nothing is left). Nothing was refreshed yet; that fetch reports its
        // own outcome.
        tableRef.current.onPageChange(Math.max(pages - 1, 0));
        return { ok: true, skipped: true };
      }
      setTableData({
        data: res.data.data,
        totalCount: res.data.totalCount,
        pages,
        currentParams: params,
      });
      if (latest.onFetchedData) {
        latest.onFetchedData(res.data);
      }
      return { ok: true };
    } catch (error) {
      // A failure that something newer has already superseded says nothing about the list
      if (isCancel(error) || seq !== requestSeqRef.current || token.reason) {
        return { ok: true, skipped: true };
      }
      return { ok: false, status: error?.response?.status ?? null };
    }
  }, []);

  // If filterParams change, refetch the data with applied filters
  useEffect(() => {
    requestSeqRef.current += 1;
    fireFetchData();
  }, [filterParams]);

  useEffect(() => () => {
    if (currentLocation?.id) {
      sourceRef.current.cancel('Fetching canceled');
    }
    requestSeqRef.current += 1;
  }, [currentLocation?.id]);

  useEffect(() => () => {
    backgroundSourceRef.current.cancel('Fetching canceled');
  }, []);

  return {
    sourceRef,
    tableRef,
    fireFetchData,
    loading,
    setLoading,
    tableData,
    setTableData,
    onFetchHandler,
    refreshInBackground,
  };
};

export default useTableData;
