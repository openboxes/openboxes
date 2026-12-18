import CheckStep from 'components/receivingV2/CheckStep';
import ReceivingStep from 'components/receivingV2/ReceivingStep';
import useWizard from 'hooks/useWizard';

const ReceivingStepKey = {
  RECEIVING: 'RECEIVING',
  CHECK: 'CHECK',
};

const steps = [
  {
    key: ReceivingStepKey.RECEIVING,
    Component: ReceivingStep,
  },
  {
    key: ReceivingStepKey.CHECK,
    Component: CheckStep,
  },
];

/**
 * Steps of the receiving wizard and their transitions. Each step renders its own
 * page layout with the shipment header, so its state stays within the step.
 *
 * @returns {{
 *   Step: Object,
 *   next: Function,
 *   previous: Function,
 * }} `Step` - the current step ({ key, Component }).
 *   `next` - goes to the check step.
 *   `previous` - goes back to the receiving step.
 */
const useReceivingSteps = () => {
  const [Step, { next, previous }] = useWizard({
    initialKey: ReceivingStepKey.RECEIVING,
    steps,
  });

  return {
    Step,
    next,
    previous,
  };
};

export default useReceivingSteps;
