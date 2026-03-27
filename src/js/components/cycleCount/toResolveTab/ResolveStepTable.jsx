import React from 'react';

// import Tippy from '@tippyjs/react';
import PropTypes from 'prop-types';
import { RiAddCircleLine } from 'react-icons/all';
import { useSelector } from 'react-redux';

import CycleCountStockDiscrepancyInfoBar from 'components/cycleCount/CycleCountStockDiscrepancyInfoBar';
import HeaderLabel from 'components/cycleCount/HeaderLabel';
import HeaderSelect from 'components/cycleCount/HeaderSelect';
import DataTable from 'components/DataTable/v2/DataTable';
import Button from 'components/form-elements/Button';
import DateField from 'components/form-elements/v2/DateField';
import SelectField from 'components/form-elements/v2/SelectField';
import { DateFormat } from 'consts/timeFormat';
import useResolveStepHeader from 'hooks/cycleCount/useResolveStepHeader';
import useResolveStepTable from 'hooks/cycleCount/useResolveStepTable';
import useTranslate from 'hooks/useTranslate';
import { formatDate } from 'utils/translation-utils';
import CustomTooltip from 'wrappers/CustomTooltip';

import 'components/cycleCount/cycleCount.scss';

const ResolveStepTable = ({
  id,
  product,
  dateCounted,
  tableData,
  tableMeta,
  addEmptyRow,
  removeRow,
  assignRecountedBy,
  countedBy,
  updateRecountedDate,
  validationErrors,
  shouldHaveRootCause,
  isRootCauseRequired,
  isStepEditable,
  triggerValidation,
  cycleCountWithItemsWithoutRecount,
  isFormDisabled,
  dateRecounted: initialDateRecounted,
  recountedBy: initialRecountedBy,
  defaultRecountedBy: initialDefaultRecountedBy,
  forceRerender,
}) => {
  const {
    dateRecounted,
    recountedByMeta,
    defaultRecountedByMeta,
    handleDateRecountedChange,
    handleRecountedByChange,
  } = useResolveStepHeader({
    id,
    initialDateRecounted,
    initialRecountedBy,
    initialDefaultRecountedBy,
    updateRecountedDate,
    assignRecountedBy,
  });
  const {
    columns,
    defaultColumn,
    users,
  } = useResolveStepTable({
    cycleCountId: id,
    validationErrors,
    tableData,
    removeRow,
    isStepEditable,
    shouldHaveRootCause,
    isRootCauseRequired,
    productId: product?.id,
    addEmptyRow,
    triggerValidation,
    isFormDisabled,
    forceRerender,
  });

  const translate = useTranslate();

  const {
    formatLocalizedDate,
  } = useSelector((state) => ({
    formatLocalizedDate: formatDate(state.localize),
  }));

  const emptyTableMessage = {
    id: 'react.cycleCount.table.noInventoryItem.label',
    defaultMessage: 'No inventory item in stock for this product',
  };

  const outOfStockItems = cycleCountWithItemsWithoutRecount
    .cycleCountItems
    .filter((item) => item.quantityOnHand === 0);

  return (
    <div className="list-page-list-section">
      {outOfStockItems.length > 0
        && <CycleCountStockDiscrepancyInfoBar outOfStockItems={outOfStockItems} />}
      <p className="count-step-title pt-4 pl-4">
        {product?.productCode}
        {' '}
        {product?.name}
      </p>
      <div className="d-flex">
        <div className="pt-3 pl-4 d-flex align-items-center">
          <HeaderLabel
            label={translate('react.cycleCount.dateCounted.label', 'Date Counted')}
            value={formatLocalizedDate(dateCounted, DateFormat.DD_MMM_YYYY)}
          />
          <HeaderLabel
            label={translate('react.cycleCount.countedBy.label', 'Counted by')}
            value={countedBy?.name}
            className="pl-4"
          />
        </div>
        <div className="ml-5 pt-3 pl-4 d-flex align-items-center">
          {isStepEditable ? (
            <HeaderSelect
              label={translate('react.cycleCount.dateRecounted.label', 'Date recounted')}
            >
              <DateField
                className="date-counted-date-picker date-field-input"
                onChangeRaw={handleDateRecountedChange}
                value={dateRecounted}
                customDateFormat={DateFormat.DD_MMM_YYYY}
                clearable={false}
                hideErrorMessageWrapper
                disabled={isFormDisabled}
              />
            </HeaderSelect>
          ) : (
            <HeaderLabel
              label={translate('react.cycleCount.dateRecounted.label', 'Date recounted')}
              value={formatLocalizedDate(dateRecounted, DateFormat.DD_MMM_YYYY)}
            />
          )}
          {isStepEditable ? (
            <HeaderSelect
              label={translate('react.cycleCount.recountedBy.label', 'Recounted by')}
              className="ml-5"
            >
              <CustomTooltip
                content={recountedByMeta?.label || translate('react.cycleCount.recountedBy.label', 'Recounted by')}
              >
                <div className="position-relative">
                  <SelectField
                    placeholder="Select"
                    options={users}
                    onChange={handleRecountedByChange}
                    defaultValue={defaultRecountedByMeta}
                    hideErrorMessageWrapper
                    className="min-width-250"
                    disabled={isFormDisabled}
                  />
                </div>
              </CustomTooltip>
            </HeaderSelect>
          ) : (
            <HeaderLabel
              label={translate('react.cycleCount.recountedBy.label', 'Recounted by')}
              value={recountedByMeta?.label}
              className="ml-4"
            />
          )}
        </div>
      </div>
      <div className="mx-4 count-step-table resolve-step-table">
        <DataTable
          columns={columns}
          data={tableData}
          totalCount={tableData.length}
          defaultColumn={defaultColumn}
          meta={tableMeta}
          filterParams={{}}
          emptyTableMessage={emptyTableMessage}
          disablePagination
        />
      </div>
      <div
        className={`ml-4 mb-3 d-flex ${isStepEditable ? '' : 'pt-3'}`}
      >
        {isStepEditable && (
        // <Tippy
        //   className="d-flex align-items-center"
        //   content={(
        //     <span className="p-1">
        //       {translate('react.cycleCount.addNewRecord.tooltip', 'Use this button to change lot number or bin location.')}
        //     </span>
        //   )}
        // >
          <Button
            onClick={() => {
              addEmptyRow(product?.id, id);
            }}
            label="react.cycleCount.addNewRecord.label"
            defaultLabel="Add new record"
            variant="transparent"
            StartIcon={<RiAddCircleLine size={18} />}
            disabled={isFormDisabled}
          />
        // </Tippy>
        )}
      </div>
    </div>
  );
};

export default ResolveStepTable;

ResolveStepTable.propTypes = {
  id: PropTypes.string.isRequired,
  product: PropTypes.shape({
    id: PropTypes.string.isRequired,
    productCode: PropTypes.string.isRequired,
    name: PropTypes.string.isRequired,
  }).isRequired,
  dateRecounted: PropTypes.string.isRequired,
  recountedBy: PropTypes.shape({}).isRequired,
  countedBy: PropTypes.shape({}).isRequired,
  dateCounted: PropTypes.string.isRequired,
  tableData: PropTypes.arrayOf(
    PropTypes.shape({}),
  ),
  tableMeta: PropTypes.shape({
    updateData: PropTypes.func.isRequired,
  }).isRequired,
  addEmptyRow: PropTypes.func.isRequired,
  removeRow: PropTypes.func.isRequired,
  assignRecountedBy: PropTypes.func.isRequired,
  validationErrors: PropTypes.shape({}).isRequired,
  defaultRecountedBy: PropTypes.shape({}).isRequired,
  updateRecountedDate: PropTypes.func.isRequired,
  shouldHaveRootCause: PropTypes.func.isRequired,
  isRootCauseRequired: PropTypes.func.isRequired,
  isStepEditable: PropTypes.bool.isRequired,
  triggerValidation: PropTypes.func.isRequired,
  cycleCountWithItemsWithoutRecount: PropTypes.shape({
    cycleCountItems: PropTypes.arrayOf(PropTypes.shape({})),
  }),
  isFormDisabled: PropTypes.bool.isRequired,
  forceRerender: PropTypes.func.isRequired,
};

ResolveStepTable.defaultProps = {
  tableData: [],
  cycleCountWithItemsWithoutRecount: {
    cycleCountItems: [],
  },
};
