import React from 'react';

import PropTypes from 'prop-types';
import { RiArrowRightLine } from 'react-icons/ri';

import Badge from 'utils/Badge';
import CustomTooltip from 'wrappers/CustomTooltip';

import 'components/wizard/v2/WizardPageHeader.scss';

/**
 * Generic shipment header for v2 wizard pages, with the shipment details on the left
 * and the workflow specific content and buttons on the right.
 */
const WizardPageHeader = ({
  label,
  identifier,
  description,
  origin,
  destination,
  dateShipped,
  shippedLabel,
  shipmentType,
  aside,
  actions,
}) => (
  <div className="wizard-page-header" data-testid="wizard-page-header">
    <div className="wizard-page-header__details">
      <div className="wizard-page-header__top-line">
        {label && (
          <div className="badge-container wizard-page-header__tag">
            <Badge
              label={label}
              variant="badge--primary badge--no-ellipsis"
              clickable={false}
            />
          </div>
        )}
        <span className="flex-shrink-0" data-testid="wizard-page-header-identifier">
          {identifier}
        </span>
        {description && (
          <CustomTooltip content={description} className="wizard-page-header__description">
            <div className="text-truncate" data-testid="wizard-page-header-description">{description}</div>
          </CustomTooltip>
        )}
      </div>
      <div className="wizard-page-header__locations">
        <CustomTooltip content={origin} className="wizard-page-header__location">
          <div className="text-truncate" data-testid="wizard-page-header-origin">{origin}</div>
        </CustomTooltip>
        {origin && destination && <RiArrowRightLine size={16} className="wizard-page-header__arrow" />}
        <CustomTooltip content={destination} className="wizard-page-header__location">
          <div className="text-truncate" data-testid="wizard-page-header-destination">{destination}</div>
        </CustomTooltip>
      </div>
      <div className="wizard-page-header__shipped" data-testid="wizard-page-header-shipped">
        {dateShipped && <span>{`${shippedLabel} ${dateShipped}`}</span>}
        {dateShipped && shipmentType && <span>·</span>}
        {shipmentType && <span>{shipmentType}</span>}
      </div>
    </div>
    {aside}
    <div className="wizard-page-header__actions">
      {actions}
    </div>
  </div>
);

export default WizardPageHeader;

WizardPageHeader.propTypes = {
  /** Workflow tag shown before the identifier, e.g. "Receiving" */
  label: PropTypes.string,
  /** Shipment identifier, e.g. "587MRF" */
  identifier: PropTypes.string,
  description: PropTypes.string,
  origin: PropTypes.string,
  destination: PropTypes.string,
  dateShipped: PropTypes.string,
  shippedLabel: PropTypes.string,
  shipmentType: PropTypes.string,
  /** Rendered between the shipment details and the actions */
  aside: PropTypes.node,
  /** Navigation buttons on the right side of the header, with anything shown under them */
  actions: PropTypes.node,
};

WizardPageHeader.defaultProps = {
  label: '',
  identifier: '',
  description: '',
  origin: '',
  destination: '',
  dateShipped: '',
  shippedLabel: '',
  shipmentType: '',
  aside: null,
  actions: null,
};
