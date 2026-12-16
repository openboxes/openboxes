import React from 'react';

import PropTypes from 'prop-types';
import { useSelector } from 'react-redux';
import { getReceivingTranslationsFetched } from 'selectors';

import useConfirmReceiptDetails from 'hooks/receiving/v2/useConfirmReceiptDetails';
import useTranslate from 'hooks/useTranslate';
import BadgeTransition from 'utils/BadgeTransition';

/**
 * Status the shipment transitions into on complete receipt, rendered in the shipment header
 * of the check step. Hidden when the location does not support partial receiving
 */
const ConfirmReceiptStatusTransition = ({ nextBadge }) => {
  const translate = useTranslate();
  const { badge } = useConfirmReceiptDetails();
  const translationsFetched = useSelector(getReceivingTranslationsFetched);

  if (!badge || !translationsFetched) {
    return null;
  }

  const tooltip = nextBadge
    ? translate(
      'react.receiving.status.transition.tooltip.label',
      `The current status of this shipment is [${badge.current.label}]. Upon completion of this receipt, it will transition to [${nextBadge.label}].`,
      [badge.current.label, nextBadge.label],
    )
    : translate(
      'react.receiving.status.unchanged.tooltip.label',
      `Upon completion of this receipt, the status of this shipment will remain [${badge.current.label}].`,
      [badge.current.label],
    );

  return (
    <div className="confirm-receipt-status-transition" data-testid="confirm-receipt-status-transition">
      <span>
        {translate('react.receiving.status.uponCompletion.label', 'Upon completion, shipment status will be')}
      </span>
      <BadgeTransition
        current={badge.current}
        next={nextBadge}
        clickable={false}
        tooltip={tooltip}
      />
    </div>
  );
};

ConfirmReceiptStatusTransition.propTypes = {
  nextBadge: PropTypes.shape({
    label: PropTypes.string.isRequired,
    variant: PropTypes.string.isRequired,
  }),
};

ConfirmReceiptStatusTransition.defaultProps = {
  nextBadge: null,
};

export default ConfirmReceiptStatusTransition;
