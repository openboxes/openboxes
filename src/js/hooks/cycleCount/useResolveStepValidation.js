import { useRef } from 'react';

import _ from 'lodash';
import { z } from 'zod';

import useInventoryValidation from 'hooks/cycleCount/useInventoryValidation';
import useForceRender from 'hooks/useForceRender';
import useTranslate from 'hooks/useTranslate';

const useResolveStepValidation = ({ tableData }) => {
  const validationErrors = useRef({});
  // Not a state of the step on purpose: re-rendering the step remounts the cells of the recount
  // tables, which takes the focus away from the quantity field the user is typing in.
  // Components that display it subscribe instead (see subscribeToMissingRootCauses).
  const hasMissingRootCauses = useRef(false);
  const missingRootCausesListeners = useRef([]);
  // isValid is null only at the beginning, after submitting
  const isValid = useRef(null);
  const translate = useTranslate();

  const { forceRerender } = useForceRender();

  const {
    checkDuplicatedLotNumber,
    checkProductsWithLotAndExpiryControl,
    checkDifferentExpirationDatesForTheSameLot,
    checkLotNumberRequireness,
    checkLotNumberLength,
  } = useInventoryValidation({ tableData });

  const rowValidationSchema = z.object({
    id: z
      .string(),
    product: z.object({
      productCode: z
        .string()
        .nullish(),
      lotAndExpiryControl: z
        .boolean()
        .nullish(),
    }).nullish(),
    quantityCounted: z
      .number({
        required_error: translate('react.cycleCount.requiredQuantityCounted', 'Quantity counted is required'),
        invalid_type_error: translate('react.cycleCount.requiredQuantityCounted', 'Quantity counted is required'),
      })
      .gte(0)
      .nullish(),
    quantityOnHand: z
      .number()
      .nullish(),
    // Quantity recounted field is mandatory on each row of inventory record
    quantityRecounted: z
      .number({
        required_error: translate('react.cycleCount.requiredQuantityRecounted.label', 'Quantity recounted is required'),
        invalid_type_error: translate('react.cycleCount.requiredQuantityRecounted.label', 'Quantity recounted is required'),
      }).gte(0),
    inventoryItem: z.object({
      expirationDate: z
        .string()
        .optional()
        .nullable(),
      lotNumber: z
        .string()
        .optional()
        .nullable(),
    }).optional(),
    binLocation: z.object({
      id: z.string(),
      name: z.string(),
      label: z.string().optional(),
    }).nullish(),
    rootCause: z.object({
      id: z.string(),
      value: z.string(),
      label: z.string(),
    }).nullish(),
  }).refine(checkLotNumberRequireness, {
    path: ['inventoryItem.lotNumber'],
    message: translate('react.cycleCount.requiredLotNumber', 'Lot number is required'),
  });

  const rowsValidationSchema = z
    .array(rowValidationSchema)
    .superRefine(checkDuplicatedLotNumber)
    .superRefine(checkDifferentExpirationDatesForTheSameLot)
    .superRefine(checkProductsWithLotAndExpiryControl)
    .superRefine(checkLotNumberLength);

  const triggerValidation = () => {
    const errors = tableData.current.reduce((acc, cycleCount) => {
      const parsedValidation = rowsValidationSchema.safeParse(cycleCount.cycleCountItems);
      return {
        ...acc,
        [cycleCount.id]: {
          errors: parsedValidation?.error?.format(),
          success: parsedValidation.success,
        },
      };
    }, {});

    const isFormValid = _.every(Object.values(errors), (val) => val.success);
    validationErrors.current = errors;
    isValid.current = isFormValid;
    return isFormValid;
  };

  const getAllCycleCountItems = () => _.flatten(
    tableData.current.map((cycleCount) => cycleCount.cycleCountItems),
  );

  const hasRecountDiscrepancy = (row) => {
    const recountDifference = row.quantityRecounted - (row.quantityOnHand || 0);
    return recountDifference !== 0
      && !Number.isNaN(recountDifference)
      && row.quantityRecounted !== null;
  };

  const validateRootCauses = () => getAllCycleCountItems()
    .filter((row) => hasRecountDiscrepancy(row) && !row.rootCause)
    .map((row) => row?.id);

  const isRootCauseRequired = (id) => {
    const row = getAllCycleCountItems().find((item) => item.id === id);
    return Boolean(row) && hasRecountDiscrepancy(row);
  };

  const shouldHaveRootCause = (id) => {
    const row = getAllCycleCountItems().find((item) => item.id === id);
    return Boolean(row) && hasRecountDiscrepancy(row) && !row.rootCause;
  };

  const refreshMissingRootCauses = () => {
    hasMissingRootCauses.current = validateRootCauses().length > 0;
    missingRootCausesListeners.current
      .forEach((listener) => listener(hasMissingRootCauses.current));
  };

  // Calls the listener with the current value right away and after every refresh.
  // Returns a function that unsubscribes the listener.
  const subscribeToMissingRootCauses = (listener) => {
    missingRootCausesListeners.current = [...missingRootCausesListeners.current, listener];
    listener(hasMissingRootCauses.current);
    return () => {
      missingRootCausesListeners.current = missingRootCausesListeners.current
        .filter((subscribedListener) => subscribedListener !== listener);
    };
  };

  const resetValidationState = () => {
    validationErrors.current = {};
    isValid.current = null;
  };

  return {
    validationErrors: validationErrors.current,
    triggerValidation,
    validateRootCauses,
    shouldHaveRootCause,
    isRootCauseRequired,
    forceRerender,
    subscribeToMissingRootCauses,
    refreshMissingRootCauses,
    rowValidationSchema,
    rowsValidationSchema,
    resetValidationState,
  };
};

export default useResolveStepValidation;
