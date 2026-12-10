import { isBefore } from 'date-fns';
import { useSelector } from 'react-redux';
import { getLotNumberMaxLength } from 'selectors';
import { z } from 'zod';

import LOT_NUMBER_TOO_LONG_MESSAGE from 'consts/lotNumber';
import useTranslate from 'hooks/useTranslate';

const useInboundAddItemsV2Validation = () => {
  const translate = useTranslate();
  const lotNumberMaxLength = useSelector(getLotNumberMaxLength);

  const lineItemSchema = z.object({
    palletName: z.string().optional(),
    boxName: z.string().optional(),
    product: z.object({
      id: z.string(),
      value: z.string(),
      label: z.string(),
      lotAndExpiryControl: z.boolean().optional().nullable(),
    }).optional().nullable(),
    lotNumber: z.string()
      .max(lotNumberMaxLength, translate(
        LOT_NUMBER_TOO_LONG_MESSAGE.id,
        LOT_NUMBER_TOO_LONG_MESSAGE.defaultMessage,
        [lotNumberMaxLength],
      ))
      .optional(),
    expirationDate: z
      .string()
      .optional()
      .nullable()
      .refine(
        (date) => !date || !isBefore(date, new Date(2000, 0, 1)), {
          message: translate('react.stockMovement.error.invalidDate.label', 'This date is invalid. Please enter a date after 2000.'),
        },
      ),
    quantityRequested: z.number()
      .min(0, translate('react.stockMovement.error.enterQuantity.label', 'Enter proper quantity'))
      .optional()
      .nullable(),
    recipient: z.object({
      id: z.string(),
      value: z.string(),
      label: z.string(),
    }).optional().nullable(),
  })
    .refine((data) => !(data.boxName && !data.palletName), {
      message: translate('react.stockMovement.error.boxWithoutPallet.label', 'Please enter Pack level 1 before Pack level 2'),
      path: ['boxName'],
    })
    .refine((data) => !(data.expirationDate && !data.lotNumber), {
      message: translate('react.stockMovement.error.expiryWithoutLot.label', 'Items with an expiry date must also have a lot number'),
      path: ['lotNumber'],
    })
    .refine((data) => {
      if (data?.product && data?.product?.id) {
        return data?.quantityRequested !== undefined && data?.quantityRequested !== null;
      }
      return true;
    }, {
      message: translate('react.stockMovement.error.enterQuantity.label', 'Enter proper quantity'),
      path: ['quantityRequested'],
    })
    .refine(
      (data) => {
        // If product has lot and expiry control, it has to have the expiration date filled
        if (data.product?.lotAndExpiryControl) {
          return Boolean(data.expirationDate);
        }
        return true;
      },
      {
        message: translate('react.stockMovement.error.lotAndExpiryControl.label', 'Both lot number and expiry date are required for this item.'),
        path: ['expirationDate'],
      },
    )
    .refine(
      (data) => {
        // If product has lot and expiry control, it has to have the lotNumber filled
        if (data.product?.lotAndExpiryControl) {
          return Boolean(data.lotNumber);
        }
        return true;
      },
      {
        message: translate('react.stockMovement.error.lotAndExpiryControl.label', 'Both lot number and expiry date are required for this item.'),
        path: ['lotNumber'],
      },
    );

  const validationSchema = z.object({
    values: z.object({
      lineItems: z.array(lineItemSchema),
    }),
  });

  return {
    validationSchema,
  };
};

export default useInboundAddItemsV2Validation;
