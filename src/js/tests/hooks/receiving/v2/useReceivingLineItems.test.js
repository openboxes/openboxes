import { act, renderHook } from '@testing-library/react';
import { useSelector } from 'react-redux';
import { getLotNumberMaxLength } from 'selectors';

import useEditModalLocationAutofill from 'hooks/receiving/v2/useEditModalLocationAutofill';
import useReceivingLineItemColumns from 'hooks/receiving/v2/useReceivingLineItemColumns';
import useReceivingLineItems from 'hooks/receiving/v2/useReceivingLineItems';

// The hook reads the partial receiving activity code of the current location
// and the lot number max length used by the validation.
vi.mock('react-redux', () => ({
  useSelector: vi.fn(() => true),
}));
vi.mock('hooks/useTranslate', () => ({ default: () => (id, defaultMessage) => defaultMessage }));
vi.mock('hooks/receiving/v2/useReceivingLineItemColumns', () => ({ default: vi.fn(() => ({ columns: [] })) }));
vi.mock('hooks/receiving/v2/useEditModalLocationAutofill', () => ({
  default: vi.fn(() => ({
    onLocationAutofill: vi.fn(),
  })),
}));

const mockSelectors = (hasPartialReceivingSupport) => useSelector.mockImplementation(
  (selector) => (selector === getLotNumberMaxLength ? 100 : hasPartialReceivingSupport),
);

const product = { id: 'product-1', name: 'Ibuprofen 200mg' };
const splitProduct = { id: 'product-2', name: 'Paracetamol 500mg' };
const shipmentRecipient = { id: 'person-1', name: 'John Doe', label: 'John Doe' };
const editedRecipient = { id: 'person-2', name: 'Jane Roe', label: 'Jane Roe' };
const receivingBin = { id: 'bin-1', name: 'R-00001', label: 'R-00001' };
const putawayBin = { id: 'bin-2', name: 'Zone A', label: 'Zone A' };

const originalLine = {
  rowId: 'row-1',
  receiptItemId: 'receipt-item-1',
  product,
  lotNumber: 'LOT-1',
  recipient: shipmentRecipient,
  binLocation: receivingBin,
  quantityReceiving: 5,
  quantityShipped: 10,
  quantityReceived: 0,
  isSplitItem: false,
};

const splitLine = {
  rowId: 'row-2',
  receiptItemId: 'receipt-item-2',
  product: splitProduct,
  lotNumber: 'LOT-2',
  quantityReceiving: 3,
  isSplitItem: true,
};

const renderLineItems = (initialLineItems, hasPreviousReceipts = false) =>
  renderHook(() => useReceivingLineItems({
    lineItem: originalLine,
    initialLineItems,
    hasPreviousReceipts,
  }));

const summaryTitles = (result) => result.current.summaryData.map(({ title }) => title);

// The callbacks handed to the columns - the cells call them on change / blur / delete.
const lastCallProps = (mockedHook) => mockedHook.mock.calls[mockedHook.mock.calls.length - 1][0];
const getColumnsProps = () => lastCallProps(useReceivingLineItemColumns);
const getValidateLineItems = () => getColumnsProps().validateLineItems;
const getRemoveRow = () => getColumnsProps().removeRow;

// The resolver validates asynchronously, so its result is awaited before the errors are
// asserted (React 16.8 has no async act).
const flushValidation = () => act(() => new Promise((resolve) => {
  setTimeout(resolve, 0);
}));

describe('useReceivingLineItems', () => {
  beforeEach(() => {
    mockSelectors(true);
  });

  it('should open with the persisted lines only, without an empty split row', () => {
    const { result } = renderLineItems([originalLine]);

    expect(result.current.fields).toHaveLength(1);
    expect(result.current.fields[0]).toMatchObject({
      receiptItemId: 'receipt-item-1',
      product,
      lotNumber: 'LOT-1',
      quantityReceiving: 5,
      isSplitItem: false,
    });
  });

  it('should open with every persisted split item of the line', () => {
    const { result } = renderLineItems([originalLine, splitLine]);

    expect(result.current.fields).toHaveLength(2);
    expect(result.current.fields[1]).toMatchObject({
      receiptItemId: 'receipt-item-2',
      product: splitProduct,
      lotNumber: 'LOT-2',
      isSplitItem: true,
    });
  });

  it('should drop the rows added in the modal when reverting to original', () => {
    const { result } = renderLineItems([originalLine]);

    act(() => result.current.addRow());
    expect(result.current.fields).toHaveLength(2);

    act(() => result.current.revertToOriginal());

    expect(result.current.fields).toHaveLength(1);
    expect(result.current.fields[0]).toMatchObject({
      receiptItemId: 'receipt-item-1',
      isSplitItem: false,
    });
  });

  it('should keep the expiration date the API sent', () => {
    const { result } = renderLineItems([{ ...originalLine, expirationDate: '2026-09-19' }]);

    expect(result.current.fields[0].expirationDate).toBe('19/Sep/2026');
  });

  it('should leave the expiration date empty for a lot with no expiry', () => {
    const { result } = renderLineItems([{ ...originalLine, expirationDate: null }]);

    expect(result.current.fields[0].expirationDate).toBe('');
  });

  describe('autofill of an added row', () => {
    it('should carry the product, the recipient and the bin of the line', () => {
      const { result } = renderLineItems([originalLine, splitLine]);

      act(() => result.current.addRow());

      expect(result.current.fields[2]).toMatchObject({
        receiptItemId: null,
        product,
        lotNumber: '',
        recipient: shipmentRecipient,
        binLocation: receivingBin,
        quantityReceiving: '',
        isSplitItem: true,
      });
    });

    it('should carry the same values for a line without any split item saved', () => {
      const { result } = renderLineItems([originalLine]);

      act(() => result.current.addRow());

      expect(result.current.fields[1]).toMatchObject({
        receiptItemId: null,
        product,
        lotNumber: '',
        recipient: shipmentRecipient,
        binLocation: receivingBin,
        quantityReceiving: '',
        isSplitItem: true,
      });
    });

    it('should take the bin the original line sits in, not the receiving bin it started in', () => {
      const { result } = renderLineItems([
        { ...originalLine, binLocation: putawayBin },
        splitLine,
      ]);

      act(() => result.current.addRow());

      expect(result.current.fields[2]).toMatchObject({ binLocation: putawayBin });
    });

    it('should take the recipient of the shipment item, not the one entered on the line', () => {
      const { result } = renderLineItems([
        { ...originalLine, recipient: editedRecipient },
        splitLine,
      ]);

      act(() => result.current.addRow());

      expect(result.current.fields[2]).toMatchObject({ recipient: shipmentRecipient });
    });
  });

  describe('the Received summary card', () => {
    it('should be shown when the location supports partial receiving', () => {
      const { result } = renderLineItems([originalLine]);

      expect(summaryTitles(result)).toEqual([
        'Quantity Shipped',
        'Received',
        'Receiving Now',
        'Remaining to Receive',
      ]);
    });

    it('should be hidden without partial receiving support and without a previous receipt', () => {
      mockSelectors(false);

      const { result } = renderLineItems([originalLine]);

      expect(summaryTitles(result)).toEqual([
        'Quantity Shipped',
        'Receiving Now',
        'Remaining to Receive',
      ]);
    });

    it('should be shown without partial receiving support when the shipment has a previous receipt', () => {
      mockSelectors(false);

      const { result } = renderLineItems([originalLine], true);

      expect(summaryTitles(result)).toEqual([
        'Quantity Shipped',
        'Received',
        'Receiving Now',
        'Remaining to Receive',
      ]);
    });
  });

  describe('validation', () => {
    const lotControlledProduct = { ...product, lotAndExpiryControl: true };

    it('should have no errors for valid lines', async () => {
      const { result } = renderLineItems([originalLine, splitLine]);

      getValidateLineItems()();
      await flushValidation();

      expect(result.current.hasErrors).toBe(false);
    });

    it('should not validate the lines when the modal opens, before anything is changed', async () => {
      const duplicatedLine = { ...originalLine, rowId: 'row-2', isSplitItem: true };
      const { result } = renderLineItems([originalLine, duplicatedLine]);

      await flushValidation();

      expect(result.current.hasErrors).toBe(false);
    });

    it('should flag an added row of a product with lot and expiry control right away', async () => {
      const { result } = renderHook(() => useReceivingLineItems({
        lineItem: { ...originalLine, product: lotControlledProduct },
        initialLineItems: [{ ...originalLine, product: lotControlledProduct }],
        hasPreviousReceipts: false,
      }));

      act(() => result.current.addRow());

      await flushValidation();
      expect(result.current.hasErrors).toBe(true);
    });

    it('should not flag the blank quantity of an added row before the field is left', async () => {
      const { result } = renderLineItems([originalLine]);

      act(() => result.current.addRow());
      getValidateLineItems()();
      await flushValidation();

      expect(result.current.hasErrors).toBe(false);
    });

    it('should flag an added row duplicating the original line', async () => {
      const { result } = renderLineItems([{ ...originalLine, lotNumber: '' }]);

      act(() => result.current.addRow());

      await flushValidation();
      expect(result.current.hasErrors).toBe(true);
    });

    it('should clear the duplicate errors once the duplicated row is removed', async () => {
      const { result } = renderLineItems([{ ...originalLine, lotNumber: '' }]);

      act(() => result.current.addRow());
      await flushValidation();
      expect(result.current.hasErrors).toBe(true);

      const [, addedRow] = result.current.getLineItems();
      act(() => getRemoveRow()(addedRow.rowId));

      await flushValidation();
      expect(result.current.hasErrors).toBe(false);
    });

    it('should clear the errors of the added rows when reverting to original', async () => {
      const { result } = renderLineItems([{ ...originalLine, lotNumber: '' }]);

      act(() => result.current.addRow());
      await flushValidation();
      expect(result.current.hasErrors).toBe(true);

      act(() => result.current.revertToOriginal());

      await flushValidation();
      expect(result.current.hasErrors).toBe(false);
    });

    it('should revalidate the rows after the location autofill', () => {
      renderLineItems([originalLine]);

      const { validateLineItems } = lastCallProps(useEditModalLocationAutofill);

      expect(validateLineItems).toBe(getValidateLineItems());
    });
  });
});
