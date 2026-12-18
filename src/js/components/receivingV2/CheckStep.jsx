import React from 'react';

import PropTypes from 'prop-types';

import ConfirmReceiptButtons from 'components/receivingV2/ConfirmReceiptButtons';
import ConfirmReceiptFilters from 'components/receivingV2/ConfirmReceiptFilters';
import ConfirmReceiptInfo from 'components/receivingV2/ConfirmReceiptInfo';
import ConfirmReceiptStatusTransition from 'components/receivingV2/ConfirmReceiptStatusTransition';
import ConfirmReceiptTable from 'components/receivingV2/ConfirmReceiptTable';
import WizardPageLayout from 'components/wizard/v2/WizardPageLayout';
import useConfirmReceiptForm from 'hooks/receiving/v2/useConfirmReceiptForm';
import useReceivingHeaderDetails from 'hooks/receiving/v2/useReceivingHeaderDetails';

import 'components/receivingV2/receiving.scss';

const CheckStep = ({ previous }) => {
  const {
    onCompleteReceipt,
    isCompleteDisabled,
    control,
    view,
    setView,
    showPackLevel,
    table,
    nextBadge,
    filters,
    loading,
    commentModal,
    cancelRemaining,
  } = useConfirmReceiptForm();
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
        aside: <ConfirmReceiptStatusTransition nextBadge={nextBadge} />,
        actions: (
          <ConfirmReceiptButtons
            onBackToReceive={previous}
            onCompleteReceipt={onCompleteReceipt}
            isCompleteDisabled={isCompleteDisabled}
          />
        ),
      }}
    >
      <div className="receiving-container confirm-receipt" data-testid="check-step">
        <ConfirmReceiptInfo control={control} />
        <ConfirmReceiptFilters
          view={view}
          onViewChange={setView}
          packingListViewEnabled={showPackLevel}
          isSorted={Boolean(table.sort)}
          updateFilterParams={filters.updateFilterParams}
          clearFilterParams={filters.clearFilterParams}
          onCancelAllRemaining={cancelRemaining.selectAll}
          onResetSort={filters.resetSort}
        />
        <ConfirmReceiptTable
          lineItemsState={table.lineItemsState}
          columns={table.columns}
          loading={loading}
          commentModal={commentModal}
          cancelRemaining={cancelRemaining}
          sort={table.sort}
          order={table.order}
        />
      </div>
    </WizardPageLayout>
  );
};

CheckStep.propTypes = {
  // Goes back to the receiving step
  previous: PropTypes.func.isRequired,
};

export default CheckStep;
