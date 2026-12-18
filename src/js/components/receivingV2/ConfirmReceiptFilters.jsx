import React, { useCallback, useMemo } from 'react';

import PropTypes from 'prop-types';
import { RiCloseCircleLine, RiRefreshLine } from 'react-icons/ri';
import { useSelector } from 'react-redux';
import { getHasPartialReceivingSupport, getReceivingTranslationsFetched } from 'selectors';

import FilterForm from 'components/Filter/FilterForm';
import Button from 'components/form-elements/Button';
import SlidingButtonGroup from 'components/form-elements/v2/SlidingButtonGroup';
import filterFields from 'components/receivingV2/FilterFields';
import { ReceivingView } from 'consts/receivingViewOptions';
import useReceivingViewOptions from 'hooks/receiving/v2/useReceivingViewOptions';
import useTranslate from 'hooks/useTranslate';

/**
 * Action bar of the check step: the search and receipt status filters on the left
 * (rendered through FilterForm from the FilterFields config) and the action buttons
 * on the right.
 */
const ConfirmReceiptFilters = ({
  view,
  onViewChange,
  packingListViewEnabled,
  isSorted,
  onCancelAllRemaining,
  onResetSort,
  updateFilterParams,
  clearFilterParams,
}) => {
  const translate = useTranslate();
  const translationsFetched = useSelector(getReceivingTranslationsFetched);
  const hasPartialReceivingSupport = useSelector(getHasPartialReceivingSupport);
  const fields = useMemo(() => filterFields(translate), [translate]);

  const viewOptions = useReceivingViewOptions(packingListViewEnabled);

  // Clearing the filters is not a submit, so the snapshot of matching rows has to be
  // dropped here as well - otherwise the table would keep showing the previously
  // filtered rows until the next search.
  const onClear = useCallback((form) => {
    form.reset({});
    clearFilterParams();
  }, [clearFilterParams]);

  return (
    <div className="receiving-filters" data-testid="confirm-receipt-action-bar">
      <SlidingButtonGroup
        options={viewOptions}
        defaultOption={view}
        onChange={onViewChange}
      />
      <FilterForm
        searchFieldId="q"
        searchFieldPlaceholder="react.receiving.search.placeholder.label"
        searchFieldDefaultPlaceholder="Search..."
        filterFields={fields}
        updateFilterParams={updateFilterParams}
        onClear={onClear}
        customClearButtonLabel="react.receiving.clearAllFilters.label"
        customClearButtonDefaultLabel="Clear all filters"
        disableAutoUpdateFilterParams
        allowEmptySubmit
        hidden={false}
        showFilterVisibilityToggler={false}
        alignButtonsToFilters
        isLoading={!translationsFetched}
        autoSubmit
      />
      {view !== ReceivingView.PACKING_LIST && (
        <Button
          label="react.receiving.undoSort.label"
          defaultLabel="Undo sort"
          tooltipLabel="react.receiving.resetSorting.tooltip.label"
          defaultTooltipLabel="Revert the list to the order of the original shipment"
          variant="primary-outline"
          className="receiving-filters__undo-sort"
          onClick={onResetSort}
          disabled={!isSorted}
          StartIcon={<RiRefreshLine size={14} />}
        />
      )}
      <div className="receiving-filters__actions d-flex gap-8">
        {hasPartialReceivingSupport && (
          <Button
            label="react.receiving.cancelAllRemaining.label"
            defaultLabel="Cancel All Remaining"
            tooltipLabel="react.receiving.cancelAllRemaining.tooltip.label"
            defaultTooltipLabel="Mark all lines in the shipment that still have quantity remaining as fully received with a discrepancy. Use to close out the shipment if you expect no future receipts."
            variant="secondary"
            onClick={onCancelAllRemaining}
            EndIcon={<RiCloseCircleLine size={16} />}
          />
        )}
      </div>
    </div>
  );
};

ConfirmReceiptFilters.propTypes = {
  view: PropTypes.string.isRequired,
  onViewChange: PropTypes.func.isRequired,
  packingListViewEnabled: PropTypes.bool.isRequired,
  isSorted: PropTypes.bool.isRequired,
  onCancelAllRemaining: PropTypes.func,
  onResetSort: PropTypes.func,
  updateFilterParams: PropTypes.func.isRequired,
  clearFilterParams: PropTypes.func.isRequired,
};

ConfirmReceiptFilters.defaultProps = {
  onCancelAllRemaining: () => {},
  onResetSort: () => {},
};

export default ConfirmReceiptFilters;
