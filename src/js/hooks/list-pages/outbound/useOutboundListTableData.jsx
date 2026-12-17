import _ from 'lodash';
import { confirmAlert } from 'react-confirm-alert';
import { getTranslate } from 'react-localize-redux';
import { useDispatch, useSelector } from 'react-redux';
import Alert from 'react-s-alert';

import {
  hideSpinner,
  showSpinner,
} from 'actions';
import stockMovementApi from 'api/services/StockMovementApi';
import { STOCK_MOVEMENT_API, STOCK_MOVEMENT_PENDING_SHIPMENT_ITEMS } from 'api/urls';
import notification from 'components/Layout/notifications/notification';
import NotificationType from 'consts/notificationTypes';
import RequisitionStatus from 'consts/requisitionStatus';
import useTableData from 'hooks/list-pages/useTableData';
import exportFileFromAPI from 'utils/file-download-util';
import { translateWithDefaultMessage } from 'utils/Translate';

const useOutboundListTableData = (filterParams) => {
  const errorMessageId = 'react.stockMovement.outbound.fetching.error';
  const defaultErrorMessage = 'Unable to fetch outbound movements';

  const getParams = ({
    offset,
    state,
    sortingParams,
  }) => {
    const {
      requisitionStatusCode,
      requestType,
      origin,
      destination,
      requestedBy,
      picker,
      createdBy,
      updatedBy,
      shipmentType,
      approver,
      priorityLevel,
      deliveryTypeCode,
      fulfillmentPolicy,
    } = filterParams;
    return _.omitBy({
      ...filterParams,
      offset: `${offset}`,
      max: `${state.pageSize}`,
      requisitionStatusCode: requisitionStatusCode && requisitionStatusCode.map(({ id }) => id),
      requestType: requestType?.value,
      origin: origin?.id,
      destination: destination?.id,
      requestedBy: requestedBy?.id,
      picker: picker?.id,
      createdBy: createdBy?.id,
      updatedBy: updatedBy?.id,
      shipmentType: shipmentType?.map?.(({ id }) => id),
      approver: approver?.map?.(({ id }) => id),
      priorityLevel: priorityLevel?.map?.(({ id }) => id),
      deliveryTypeCode: deliveryTypeCode?.map?.(({ id }) => id),
      fulfillmentPolicy: fulfillmentPolicy?.map?.(({ id }) => id),
      ...sortingParams,
    }, (value) => {
      if (typeof value === 'object' && _.isEmpty(value)) return true;
      return !value;
    });
  };
  const {
    tableRef,
    fireFetchData,
    loading,
    tableData,
    onFetchHandler,
    refreshInBackground,
  } = useTableData({
    filterParams,
    url: STOCK_MOVEMENT_API,
    errorMessageId,
    defaultErrorMessage,
    getParams,
  });

  const dispatch = useDispatch();
  const { translate } = useSelector((state) => ({
    translate: translateWithDefaultMessage(getTranslate(state.localize)),
  }));

  const exportStockMovements = () => {
    exportFileFromAPI({
      url: STOCK_MOVEMENT_API,
      params: tableData.currentParams,
    });
  };

  const exportPendingShipmentItems = () => {
    exportFileFromAPI({
      url: STOCK_MOVEMENT_PENDING_SHIPMENT_ITEMS,
      params: tableData.currentParams,
    });
  };

  const deleteStockMovement = async (id) => {
    dispatch(showSpinner());
    try {
      const { status } = await stockMovementApi.deleteStockMovement(id);
      if (status === 204) {
        const successMessage = translate(
          'react.stockMovement.deleted.success.message.label',
          'Stock Movement has been deleted successfully',
        );
        Alert.success(successMessage);
        fireFetchData();
      }
    } finally {
      dispatch(hideSpinner());
    }
  };

  const deleteConfirmAlert = (id, identifier) => {
    const question = translate(
      'react.stockMovement.areYouSure.label',
      'Are you sure you want to delete this Stock Movement?',
    );
    const confirmButton = {
      label: translate('react.default.yes.label', 'Yes'),
      onClick: () => deleteStockMovement(id),
    };
    const cancelButton = {
      label: translate('react.default.no.label', 'No'),
    };
    confirmAlert({
      title: translate('react.default.areYouSure.label', 'Are you sure?'),
      // Names the movement, so a row that moved under the cursor cannot be deleted unnoticed
      message: identifier ? `${question} (${identifier})` : question,
      buttons: [confirmButton, cancelButton],
    });
  };

  const approveRequest = async (id, identifier) => {
    dispatch(showSpinner());
    try {
      await stockMovementApi.updateStatus(id, { status: RequisitionStatus.APPROVED });
      notification(NotificationType.SUCCESS)({
        message: `You have successfully Approved the request ${identifier}`,
      });
      fireFetchData();
    } finally {
      dispatch(hideSpinner());
    }
  };

  const rejectRequest = (id, identifier) => async ({ sender, recipient, comment }) => {
    dispatch(showSpinner());
    try {
      await stockMovementApi.rejectRequest({
        id,
        sender: sender?.id,
        recipient: recipient?.id,
        comment,
      });
      notification(NotificationType.SUCCESS)({
        message: `You have successfully Rejected the request ${identifier}`,
      });
      fireFetchData();
    } finally {
      dispatch(hideSpinner());
    }
  };

  const rollbackRequest = async (id) => {
    dispatch(showSpinner());
    try {
      await stockMovementApi.rollbackApproval(id);
      notification(NotificationType.SUCCESS)({
        message: 'Successfully rolled back approval',
      });
      fireFetchData();
    } finally {
      dispatch(hideSpinner());
    }
  };

  return {
    tableData,
    tableRef,
    loading,
    onFetchHandler,
    refreshInBackground,
    exportStockMovements,
    exportPendingShipmentItems,
    deleteConfirmAlert,
    approveRequest,
    rejectRequest,
    rollbackRequest,
  };
};

export default useOutboundListTableData;
