import React from 'react';

import PropTypes from 'prop-types';

import ReceivingButtons from 'components/receivingV2/ReceivingButtons';
import ReceivingFilters from 'components/receivingV2/ReceivingFilters';
import ReceivingTable from 'components/receivingV2/ReceivingTable';
import WizardPageLayout from 'components/wizard/v2/WizardPageLayout';
import useReceivingForm from 'hooks/receiving/v2/useReceivingForm';
import useReceivingHeaderDetails from 'hooks/receiving/v2/useReceivingHeaderDetails';

import 'components/receivingV2/receiving.scss';

const ReceivingStep = ({ next }) => {
  const {
    view,
    setView,
    putawayEnabled,
    setPutawayEnabled,
    showPackLevel,
    table: {
      lineItemsState, columns, sort, order, lineItemErrors,
    },
    next: { isNextDisabled, nextValidationErrorsTooltip, onNext },
    actions: {
      loading,
      receiptId,
      updateLineItem,
      updateLineItemComment,
      autofillQuantities,
      removeSplitItem,
      loadReceipt,
      onSaveAndExit,
      onLocationAutofill,
      onPackLevelLocationChange,
      autosaveStatus,
      resetSort,
      updateFilterParams,
      clearFilterParams,
    },
  } = useReceivingForm({ next });
  const {
    label,
    identifier,
    description,
    origin,
    destination,
    dateShipped,
    shippedLabel,
    shipmentType,
  } = useReceivingHeaderDetails();

  return (
    <WizardPageLayout
      header={{
        label,
        identifier,
        description,
        origin,
        destination,
        dateShipped,
        shippedLabel,
        shipmentType,
        actions: (
          <ReceivingButtons
            onSaveAndExit={onSaveAndExit}
            onNext={onNext}
            isNextDisabled={isNextDisabled}
            nextValidationErrorsTooltip={nextValidationErrorsTooltip}
            autosaveStatus={autosaveStatus}
          />
        ),
      }}
    >
      <div className="receiving-container receiving-step" data-testid="receiving-step">
        <ReceivingFilters
          view={view}
          onViewChange={setView}
          putawayEnabled={putawayEnabled}
          onPutawayChange={setPutawayEnabled}
          onAutofillQuantities={autofillQuantities}
          isSorted={Boolean(sort)}
          onResetSort={resetSort}
          updateFilterParams={updateFilterParams}
          clearFilterParams={clearFilterParams}
          packingListViewEnabled={showPackLevel}
        />
        <ReceivingTable
          lineItemsState={lineItemsState}
          columns={columns}
          loading={loading}
          receiptId={receiptId}
          updateLineItem={updateLineItem}
          updateLineItemComment={updateLineItemComment}
          removeSplitItem={removeSplitItem}
          loadReceipt={loadReceipt}
          onLocationAutofill={onLocationAutofill}
          onPackLevelLocationChange={onPackLevelLocationChange}
          sort={sort}
          order={order}
          lineItemErrors={lineItemErrors}
        />
      </div>
    </WizardPageLayout>
  );
};

ReceivingStep.propTypes = {
  // Goes to the check step
  next: PropTypes.func.isRequired,
};

export default ReceivingStep;
