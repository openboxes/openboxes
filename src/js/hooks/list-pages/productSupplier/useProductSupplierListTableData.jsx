import _ from 'lodash';

import { PRODUCT_SUPPLIER_API } from 'api/urls';
import useTableData from 'hooks/list-pages/useTableData';

const useProductSupplierListTableData = (filterParams) => {
  const errorMessageId = 'react.productSupplier.error.productSupplierList.label';
  const defaultErrorMessage = 'Unable to fetch product sources';

  const defaultSorting = {
    sort: 'dateCreated',
    order: 'desc',
  };

  const getParams = ({
    offset,
    state,
    sortingParams,
  }) => {
    // The API expects descending sorts to be prefixed with '-' (ex: "sort=-dateCreated")
    // instead of being given a separate "order" param.
    const { sort, order } = sortingParams ?? {};
    const sortParam = sort && order === 'desc' ? `-${sort}` : sort;
    const {
      product,
      supplier,
      defaultPreferenceTypes,
    } = filterParams;
    return _.omitBy({
      offset: `${offset}`,
      max: `${state.pageSize}`,
      sort: sortParam,
      ...filterParams,
      product: product?.id,
      supplier: supplier?.id,
      defaultPreferenceTypes: defaultPreferenceTypes?.map?.(({ id }) => id),
    }, (val) => {
      if (typeof val === 'boolean') {
        return !val;
      }
      return _.isEmpty(val);
    });
  };

  const {
    tableRef,
    loading,
    onFetchHandler,
    tableData,
    fireFetchData,
  } = useTableData({
    filterParams,
    url: PRODUCT_SUPPLIER_API,
    errorMessageId,
    defaultErrorMessage,
    defaultSorting,
    getParams,
  });

  return {
    tableData,
    loading,
    tableRef,
    onFetchHandler,
    fireFetchData,
  };
};

export default useProductSupplierListTableData;
