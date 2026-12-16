import { useSelector } from 'react-redux';
import {
  getCurrentLocale,
  getReceivingShipmentDetails,
  getReceivingShipmentNumber,
  getReceivingTranslationsFetched,
} from 'selectors';

import { DateFormatDateFns } from 'consts/timeFormat';
import useTranslate from 'hooks/useTranslate';
import { formatDateToString, getDateFnsLocale } from 'utils/dateUtils';
import splitTranslation from 'utils/translation-utils';

/**
 * Details of the received shipment for the WizardPageHeader of both receiving steps.
 * Empty until the receiving translations are fetched, so no untranslated label shows up.
 */
const useReceivingHeaderDetails = () => {
  const translate = useTranslate();
  const currentLocale = useSelector(getCurrentLocale);
  const shipmentNumber = useSelector(getReceivingShipmentNumber);
  const {
    origin,
    destination,
    dateShipped,
    description,
    shipmentType,
  } = useSelector(getReceivingShipmentDetails);
  const translationsFetched = useSelector(getReceivingTranslationsFetched);

  if (!translationsFetched) {
    return {};
  }

  return {
    label: translate('react.receiving.receiving.label', 'Receiving'),
    identifier: shipmentNumber,
    description,
    origin,
    destination,
    dateShipped: formatDateToString({
      date: dateShipped,
      dateFormat: DateFormatDateFns.DD_MMM_YYYY,
      options: { locale: getDateFnsLocale(currentLocale) },
    }),
    shippedLabel: translate('react.receiving.shipped.label', 'Shipped'),
    shipmentType: splitTranslation(shipmentType, currentLocale),
  };
};

export default useReceivingHeaderDetails;
