import { useEffect, useState } from 'react';

const isDocumentVisible = () => document.visibilityState !== 'hidden';

// Tells whether the browser tab is in view (Page Visibility API). Browsers only throttle the
// timers of a hidden tab, so anything that polls the server has to stop on its own.
const usePageVisibility = () => {
  const [isVisible, setIsVisible] = useState(isDocumentVisible);

  useEffect(() => {
    const onVisibilityChange = () => setIsVisible(isDocumentVisible());
    document.addEventListener('visibilitychange', onVisibilityChange);
    return () => document.removeEventListener('visibilitychange', onVisibilityChange);
  }, []);

  return isVisible;
};

export default usePageVisibility;
