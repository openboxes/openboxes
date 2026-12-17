import { act, renderHook } from '@testing-library/react';

import useResolveStepValidation from 'hooks/cycleCount/useResolveStepValidation';

vi.mock('react-redux', () => ({
  useSelector: vi.fn(),
}));
vi.mock('hooks/useTranslate', () => ({ default: () => (id, defaultMessage) => defaultMessage }));

const rootCause = { id: 'DAMAGED', value: 'DAMAGED', label: 'Damaged' };

const buildTableData = (cycleCountItems) => ({
  current: [{ id: 'cycle-count-1', cycleCountItems }],
});

describe('useResolveStepValidation - root cause', () => {
  it('returns ids of lines with a discrepancy and without a root cause', () => {
    const tableData = buildTableData([
      { id: 'discrepancy-without-root-cause', quantityOnHand: 10, quantityRecounted: 8 },
      {
        id: 'discrepancy-with-root-cause', quantityOnHand: 10, quantityRecounted: 8, rootCause,
      },
      { id: 'no-discrepancy', quantityOnHand: 10, quantityRecounted: 10 },
      { id: 'not-recounted', quantityOnHand: 10, quantityRecounted: null },
      { id: 'new-row-with-quantity', quantityOnHand: null, quantityRecounted: 3 },
      { id: 'new-row-with-zero', quantityOnHand: null, quantityRecounted: 0 },
    ]);
    const { result } = renderHook(() => useResolveStepValidation({ tableData }));

    expect(result.current.validateRootCauses()).toEqual([
      'discrepancy-without-root-cause',
      'new-row-with-quantity',
    ]);
  });

  it('requires a root cause only for lines with a discrepancy', () => {
    const tableData = buildTableData([
      {
        id: 'discrepancy-with-root-cause', quantityOnHand: 10, quantityRecounted: 8, rootCause,
      },
      { id: 'no-discrepancy', quantityOnHand: 10, quantityRecounted: 10 },
    ]);
    const { result } = renderHook(() => useResolveStepValidation({ tableData }));

    expect(result.current.isRootCauseRequired('discrepancy-with-root-cause')).toBe(true);
    expect(result.current.shouldHaveRootCause('discrepancy-with-root-cause')).toBe(false);
    expect(result.current.isRootCauseRequired('no-discrepancy')).toBe(false);
    expect(result.current.isRootCauseRequired('unknown-row')).toBe(false);
  });

  it('updates hasMissingRootCauses after refreshing', () => {
    const tableData = buildTableData([
      { id: 'row', quantityOnHand: 10, quantityRecounted: 8 },
    ]);
    const { result } = renderHook(() => useResolveStepValidation({ tableData }));
    expect(result.current.hasMissingRootCauses).toBe(false);

    act(() => result.current.refreshMissingRootCauses());
    expect(result.current.hasMissingRootCauses).toBe(true);

    tableData.current[0].cycleCountItems[0].rootCause = rootCause;
    act(() => result.current.refreshMissingRootCauses());
    expect(result.current.hasMissingRootCauses).toBe(false);
  });

  it('does not rerender when refreshing does not change hasMissingRootCauses', () => {
    const tableData = buildTableData([
      { id: 'row', quantityOnHand: 10, quantityRecounted: 8 },
    ]);
    const onRender = vi.fn();
    const { result } = renderHook(() => {
      onRender();
      return useResolveStepValidation({ tableData });
    });
    act(() => result.current.refreshMissingRootCauses());
    onRender.mockClear();

    act(() => result.current.refreshMissingRootCauses());

    expect(onRender).not.toHaveBeenCalled();
  });
});
