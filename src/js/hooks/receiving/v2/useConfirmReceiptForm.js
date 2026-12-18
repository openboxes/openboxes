import { useEffect, useMemo } from 'react';

import { zodResolver } from '@hookform/resolvers/zod';
import { useForm, useWatch } from 'react-hook-form';
import { useDispatch, useSelector } from 'react-redux';
import { useParams } from 'react-router-dom';
import { getReceivingDateDelivered, getReceivingView } from 'selectors';

import { updateReceivingDateDelivered, updateReceivingView } from 'actions';
import { DateFormatDateFns } from 'consts/timeFormat';
import useCancelRemaining from 'hooks/receiving/v2/useCancelRemaining';
import useCommentModal from 'hooks/receiving/v2/useCommentModal';
import useConfirmReceiptActions from 'hooks/receiving/v2/useConfirmReceiptActions';
import useConfirmReceiptColumns from 'hooks/receiving/v2/useConfirmReceiptColumns';
import useConfirmReceiptSaveActions from 'hooks/receiving/v2/useConfirmReceiptSaveActions';
import useConfirmReceiptStatusTransition from 'hooks/receiving/v2/useConfirmReceiptStatusTransition';
import useConfirmReceiptValidation from 'hooks/receiving/v2/useConfirmReceiptValidation';
import useReceivingFilters from 'hooks/receiving/v2/useReceivingFilters';
import useReceivingSort from 'hooks/receiving/v2/useReceivingSort';
import { formatDateToString } from 'utils/dateUtils';
import getOptionalColumnsVisibility from 'utils/receiving/getOptionalColumnsVisibility';
import hasAnyPreviousReceipt from 'utils/receiving/hasAnyPreviousReceipt';

// TODO: This browser generated date can sometimes be ahead of the backend clock, which errors on
//       submit due to the date being in the future. We currently never rely on this value since we
//       use the dateDelivered returned by the backend on start receipt (see useReceivingActions).
//       We should investigate what is causing this date discrepancy before relying on it again.
const currentDateTime = () => formatDateToString({
  date: new Date(),
  dateFormat: DateFormatDateFns.DD_MMM_YYYY_HH_MM_SS,
});

const useConfirmReceiptForm = () => {
  const dispatch = useDispatch();
  const { shipmentId } = useParams();
  // Going back to the receiving step unmounts this one, so the delivery date lives in the store:
  // read here to seed the form, written back on every change.
  const storedDateDelivered = useSelector(
    (state) => getReceivingDateDelivered(state, shipmentId),
  );
  const { validationSchema, dateShipped } = useConfirmReceiptValidation();
  const {
    control, handleSubmit, trigger, formState: { isValid },
  } = useForm({
    mode: 'onChange',
    defaultValues: {
      dateDelivered: storedDateDelivered ?? currentDateTime(),
    },
    resolver: zodResolver(validationSchema),
  });
  const dateDelivered = useWatch({ control, name: 'dateDelivered' });
  useEffect(() => {
    dispatch(updateReceivingDateDelivered(shipmentId, dateDelivered));
  }, [dateDelivered]);

  // Trigger validation immediately on page load once dateShipped is loaded from redux.
  useEffect(() => {
    trigger('dateDelivered');
  }, [dateShipped]);

  // The check step renders in the view selected on the receiving step.
  const view = useSelector(getReceivingView);
  const setView = (newView) => dispatch(updateReceivingView(newView));
  // Sorting is done by the backend, so every header click reloads the summary. It is carried
  // over from the receiving step.
  const {
    sortableProps, sort, order, resetSort,
  } = useReceivingSort();
  const {
    loading, receiptIdRef, lineItemsState, shipmentItemsState, updateLineItemComment,
  } = useConfirmReceiptActions({ view, sort, sortOrder: order });
  const hasPreviousReceipts = hasAnyPreviousReceipt(lineItemsState);
  // Optional columns are read from the full state, so filtering the table down to rows
  // without a lot or a recipient does not collapse their columns.
  const columnsVisibility = useMemo(
    () => getOptionalColumnsVisibility(lineItemsState),
    [lineItemsState],
  );
  const { columns } = useConfirmReceiptColumns({
    view,
    hasPreviousReceipts,
    sortableProps,
    sort,
    order,
    ...columnsVisibility,
  });
  const commentModal = useCommentModal({ updateLineItemComment });
  const {
    visibleLineItemsState,
    updateFilterParams,
    clearFilterParams,
  } = useReceivingFilters({ lineItemsState });
  // Cancel all remaining only covers the rows the filter shows
  const cancelRemaining = useCancelRemaining({ lineItemsState: visibleLineItemsState });
  const { nextBadge } = useConfirmReceiptStatusTransition({
    shipmentItemsState,
    canceledReceiptItemIds: cancelRemaining.ids,
  });
  const { onSaveAndExit, onCompleteReceipt } = useConfirmReceiptSaveActions({
    receiptIdRef,
    itemsToComplete: cancelRemaining.itemsToComplete,
  });

  return {
    // Submitting through the form runs the delivery date validation first, so an invalid date
    // blocks the completion instead of reaching the API.
    onCompleteReceipt: handleSubmit(onCompleteReceipt),
    isCompleteDisabled: !isValid,
    onSaveAndExit,
    control,
    view,
    setView,
    showPackLevel: columnsVisibility.showPackLevel,
    table: {
      lineItemsState: visibleLineItemsState,
      columns,
      sort,
      order,
    },
    nextBadge,
    filters: {
      updateFilterParams,
      clearFilterParams,
      resetSort,
    },
    loading,
    commentModal,
    cancelRemaining,
  };
};

export default useConfirmReceiptForm;
