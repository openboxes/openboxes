import React from 'react';

import PropTypes from 'prop-types';

import Button from 'components/form-elements/Button';
import { AutosaveStatus } from 'consts/autosaveStatuses';
import AutosaveIndicator from 'utils/AutosaveIndicator';

const ReceivingButtons = ({
  onSaveAndExit,
  onNext,
  isNextDisabled,
  nextValidationErrorsTooltip,
  autosaveStatus,
}) => (
  <>
    <div className="d-flex gap-8">
      <Button
        label="react.receiving.exit.label"
        defaultLabel="Exit"
        tooltipLabel="react.receiving.saveAndExit.tooltip.label"
        defaultTooltipLabel="Save and exit without completing the receipt"
        variant="primary-outline"
        onClick={onSaveAndExit}
      />
      <Button
        label="react.default.button.next.label"
        defaultLabel="Next"
        tooltipLabel={nextValidationErrorsTooltip ? null : 'react.receiving.moveToCheck.tooltip.label'}
        defaultTooltipLabel={nextValidationErrorsTooltip ?? 'Proceed to the review stage'}
        variant="primary"
        onClick={onNext}
        disabled={isNextDisabled}
      />
    </div>
    <div className="receiving-autosave" data-testid="receiving-autosave-status">
      <AutosaveIndicator status={autosaveStatus} />
    </div>
  </>
);

ReceivingButtons.propTypes = {
  onSaveAndExit: PropTypes.func.isRequired,
  onNext: PropTypes.func.isRequired,
  isNextDisabled: PropTypes.bool.isRequired,
  nextValidationErrorsTooltip: PropTypes.string,
  autosaveStatus: PropTypes.oneOf(Object.values(AutosaveStatus)).isRequired,
};

ReceivingButtons.defaultProps = {
  nextValidationErrorsTooltip: null,
};

export default ReceivingButtons;
