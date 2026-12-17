import {
  DELIVERY_TYPE_CODE_OPTIONS,
  FULFILLMENT_POLICY_OPTIONS,
  HANDLING_REQUIREMENTS_OPTIONS,
  PRIORITY_LEVEL_OPTIONS,
} from 'api/urls';
import apiClient from 'utils/apiClient';

export default {
  getHandlingRequirementsOptions: () => apiClient.get(HANDLING_REQUIREMENTS_OPTIONS),
  getPriorityLevelOptions: () => apiClient.get(PRIORITY_LEVEL_OPTIONS),
  getDeliveryTypeCodeOptions: () => apiClient.get(DELIVERY_TYPE_CODE_OPTIONS),
  getFulfillmentPolicyOptions: () => apiClient.get(FULFILLMENT_POLICY_OPTIONS),
};
