import { LOT_NUMBER_MAX_LENGTH } from 'consts/lotNumber';

const isLotNumberTooLong = (lotNumber) => (lotNumber?.length ?? 0) > LOT_NUMBER_MAX_LENGTH;

export default isLotNumberTooLong;
