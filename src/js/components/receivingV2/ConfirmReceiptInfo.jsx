import React from 'react';

import PropTypes from 'prop-types';
import { Controller } from 'react-hook-form';

import DateFieldDateFns from 'components/form-elements/v2/DateFieldDateFns';
import { DateFormatDateFns } from 'consts/timeFormat';
import useConfirmReceiptDetails from 'hooks/receiving/v2/useConfirmReceiptDetails';
import ItemDetails from 'utils/ItemDetails';
import CustomTooltip from 'wrappers/CustomTooltip';

const ConfirmReceiptInfo = ({ control }) => {
  const { fields } = useConfirmReceiptDetails();

  return (
    <div data-testid="confirm-receipt-details">
      <ItemDetails
        fields={fields}
        className="confirm-receipt__details"
      >
        <div className="confirm-receipt__delivered-on">
          <Controller
            name="dateDelivered"
            control={control}
            render={({ field, fieldState }) => (
              <CustomTooltip
                content={fieldState.error?.message}
                disabled={!fieldState.error}
              >
                <DateFieldDateFns
                  {...field}
                  title={{ id: 'react.receiving.deliveredOn.label', defaultMessage: 'Delivered on' }}
                  ariaLabel={{ id: 'react.receiving.deliveredOn.label', defaultMessage: 'Delivered on' }}
                  required
                  showTimeSelect
                  customDateFormat={DateFormatDateFns.DD_MMM_YYYY}
                  tooltip={{
                    id: 'react.receiving.deliveredOn.tooltip.label',
                    defaultMessage: 'The date these items will be received into inventory. Defaults to today. If entering a previous receipt, the date should match the date the stock was entered into inventory physically/on paper.',
                  }}
                  clearable={false}
                  errorMessage={fieldState.error?.message}
                  hideErrorMessageWrapper
                />
              </CustomTooltip>
            )}
          />
        </div>
      </ItemDetails>
    </div>
  );
};

ConfirmReceiptInfo.propTypes = {
  control: PropTypes.shape({}).isRequired,
};

export default ConfirmReceiptInfo;
