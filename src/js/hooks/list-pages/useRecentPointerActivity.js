import { useRef } from 'react';

// Tells whether the pointer is pressed over an element, or was used over it within the last
// `quietMs`. Rows that move under a cursor on its way to a click would put the click on the
// wrong row.
const useRecentPointerActivity = (quietMs) => {
  const lastActivityAtRef = useRef(null);
  const isPressedRef = useRef(false);

  const markPointerActivity = () => {
    lastActivityAtRef.current = Date.now();
  };

  const markPointerDown = () => {
    isPressedRef.current = true;
    markPointerActivity();
  };

  // Also called when the pointer leaves the element or the press is canceled, so a release
  // that happens elsewhere cannot leave the press set
  const markPointerUp = () => {
    isPressedRef.current = false;
    markPointerActivity();
  };

  const isPointerActive = () => isPressedRef.current
    || (lastActivityAtRef.current !== null && Date.now() - lastActivityAtRef.current < quietMs);

  return {
    markPointerActivity, markPointerDown, markPointerUp, isPointerActive,
  };
};

export default useRecentPointerActivity;
