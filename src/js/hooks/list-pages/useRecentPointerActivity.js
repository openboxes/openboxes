import { useRef } from 'react';

// Tells whether the pointer was used over an element within the last `quietMs`. Rows that move
// under a cursor on its way to a click would put the click on the wrong row.
const useRecentPointerActivity = (quietMs) => {
  const lastActivityAtRef = useRef(null);

  const markPointerActivity = () => {
    lastActivityAtRef.current = Date.now();
  };

  const isPointerActive = () => lastActivityAtRef.current !== null
    && Date.now() - lastActivityAtRef.current < quietMs;

  return { markPointerActivity, isPointerActive };
};

export default useRecentPointerActivity;
