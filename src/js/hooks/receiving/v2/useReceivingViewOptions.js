import { useMemo } from 'react';

import receivingViewOptions, { ReceivingView } from 'consts/receivingViewOptions';

const useReceivingViewOptions = (packingListViewEnabled) => useMemo(
  () => receivingViewOptions.map((option) => {
    // If the shipment has no pack levels, disable the packing list view.
    const disabled = option.value === ReceivingView.PACKING_LIST && !packingListViewEnabled;

    return {
      ...option,
      disabled,
    };
  }),
  [packingListViewEnabled],
);

export default useReceivingViewOptions;
