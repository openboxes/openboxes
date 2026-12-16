import { useEffect } from 'react';

import { useDispatch } from 'react-redux';
import { useParams } from 'react-router-dom';

import { updateReceivingHeader } from 'actions';
import stockMovementApi from 'api/services/StockMovementApi';

/**
 * Fetches the shipment that is being received and stores its details in redux together with
 * the isShipmentFromPurchaseOrder flag, so the header and the table can read the slice they
 * need without prop drilling.
 */
const useReceivingHeader = () => {
  const { shipmentId } = useParams();
  const dispatch = useDispatch();

  const loadShipment = async () => {
    const { data: { data } } = await stockMovementApi.getStockMovementById(shipmentId);
    dispatch(updateReceivingHeader({
      isShipmentFromPurchaseOrder: Boolean(data?.isFromOrder),
      shipmentNumber: data?.identifier,
      shipmentDetails: {
        origin: data?.origin?.name,
        destination: data?.destination?.name,
        dateShipped: data?.dateShipped,
        shipmentStatus: data?.shipmentStatus,
        description: data?.description,
        shipmentType: data?.shipmentType?.name,
      },
    }));
  };

  useEffect(() => {
    if (!shipmentId) {
      return;
    }

    loadShipment();
  }, [shipmentId]);
};

export default useReceivingHeader;
