import React from 'react';

import PropTypes from 'prop-types';

import Button from 'components/form-elements/Button';
import Section from 'components/Layout/v2/Section';
import WizardPageHeader from 'components/wizard/v2/WizardPageHeader';
import WizardStepsV2 from 'components/wizard/v2/WizardStepsV2';
import PageWrapper from 'wrappers/PageWrapper';

import 'utils/utils.scss';
import 'components/stock-movement-wizard/StockMovement.scss';
import 'components/wizard/v2/WizardPageLayout.scss';

/**
 * Shared layout for v2 wizard pages (examples: stock movement, cycle count, receiving).
 * Owns the page skeleton (header bar, steps bar, content, navigation) while staying
 * workflow-agnostic — the header content is supplied through the `header` prop.
 */
const WizardPageLayout = ({
  wizard: {
    steps,
    currentStepKey,
  } = {},
  buttons: {
    previous,
    next,
  } = {},
  header,
  topSection,
  className,
  children,
}) => (
  <PageWrapper className={`mb-3 ${className}`}>
    {header && (
      <Section showTitle={false} className="wizard-page-header-section">
        <WizardPageHeader
          label={header.label}
          identifier={header.identifier}
          description={header.description}
          origin={header.origin}
          destination={header.destination}
          dateShipped={header.dateShipped}
          shippedLabel={header.shippedLabel}
          shipmentType={header.shipmentType}
          aside={header.aside}
          actions={header.actions}
        />
      </Section>
    )}
    {steps && currentStepKey && (
      <div className="mb-4 mt-2">
        <WizardStepsV2 steps={steps} currentStepKey={currentStepKey} />
      </div>
    )}
    {topSection}
    <Section showTitle={false} className="wizard-page-section">
      {children}
    </Section>
    {(previous || next) && (
      <div className="submit-buttons d-flex justify-content-between mt-3" data-testid="wizard-page-buttons">
        {previous && (
          <Button
            label={previous.label ?? 'react.default.button.previous.label'}
            defaultLabel={previous.defaultLabel ?? 'Previous'}
            tooltipLabel={previous.tooltipLabel}
            defaultTooltipLabel={previous.defaultTooltipLabel}
            variant={previous.variant ?? 'primary'}
            onClick={previous.onClick}
            disabled={previous.disabled}
          />
        )}
        {next && (
          <div className="ml-auto">
            <Button
              label={next.label ?? 'react.default.button.next.label'}
              defaultLabel={next.defaultLabel ?? 'Next'}
              tooltipLabel={next.tooltipLabel}
              defaultTooltipLabel={next.defaultTooltipLabel}
              variant={next.variant ?? 'primary'}
              onClick={next.onClick}
              disabled={next.disabled}
            />
          </div>
        )}
      </div>
    )}
  </PageWrapper>
);

export default WizardPageLayout;

WizardPageLayout.propTypes = {
  /** Wizard configuration */
  wizard: PropTypes.shape({
    /** Steps configuration passed to the wizard */
    steps: PropTypes.arrayOf(
      PropTypes.shape({
        title: PropTypes.string.isRequired,
        key: PropTypes.oneOfType([
          PropTypes.number,
          PropTypes.string,
        ]).isRequired,
      }),
    ).isRequired,
    /** Key of the currently active step */
    currentStepKey: PropTypes.oneOfType([
      PropTypes.number,
      PropTypes.string,
    ]).isRequired,
  }),
  /** Previous/Next navigation buttons configuration, each button is hidden when omitted */
  buttons: PropTypes.shape({
    previous: PropTypes.shape({
      onClick: PropTypes.func,
      disabled: PropTypes.bool,
      /** Translation id for the button label */
      label: PropTypes.string,
      defaultLabel: PropTypes.string,
      tooltipLabel: PropTypes.string,
      defaultTooltipLabel: PropTypes.string,
      variant: PropTypes.string,
    }),
    next: PropTypes.shape({
      onClick: PropTypes.func,
      disabled: PropTypes.bool,
      /** Translation id for the button label */
      label: PropTypes.string,
      defaultLabel: PropTypes.string,
      tooltipLabel: PropTypes.string,
      defaultTooltipLabel: PropTypes.string,
      variant: PropTypes.string,
    }),
  }),
  /** Props of the WizardPageHeader, the header is not rendered when omitted */
  header: PropTypes.shape(WizardPageHeader.propTypes),
  /** Content rendered between the steps bar and the main content section */
  topSection: PropTypes.node,
  /** Additional class passed to the page wrapper */
  className: PropTypes.string,
  /** Main page content */
  children: PropTypes.node,
};

WizardPageLayout.defaultProps = {
  wizard: undefined,
  buttons: {},
  header: undefined,
  topSection: null,
  className: '',
  children: null,
};
