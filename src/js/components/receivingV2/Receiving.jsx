import React from 'react';

import useReceivingHeader from 'hooks/receiving/v2/useReceivingHeader';
import useReceivingSteps from 'hooks/receiving/v2/useReceivingSteps';
import useTranslation from 'hooks/useTranslation';

const Receiving = () => {
  useTranslation('receiving');
  useReceivingHeader();
  const { Step, next, previous } = useReceivingSteps();

  return <Step.Component next={next} previous={previous} />;
};

export default Receiving;
