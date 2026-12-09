// Limited by the length of product_availability.lot_number
export const LOT_NUMBER_MAX_LENGTH = 100;

export const LOT_NUMBER_TOO_LONG_ERROR = {
  id: 'react.default.error.lotNumberTooLong.label',
  defaultMessage: `Lot number cannot be longer than ${LOT_NUMBER_MAX_LENGTH} characters`,
};
