import React from 'react';

import { format } from 'date-fns';
import PropTypes from 'prop-types';

import Translate from 'utils/Translate';

const AutoRefreshSwitch = ({
  checked, onChange, lastUpdated, failure,
}) => {
  const renderStatus = () => {
    if (!checked) {
      return null;
    }
    if (failure) {
      return (
        <span className="ml-2 text-muted" data-testid="auto-refresh-status">
          <Translate
            id="react.stockMovement.autoRefresh.notUpdating.label"
            defaultMessage="Not updating"
          />
        </span>
      );
    }
    if (!lastUpdated) {
      return null;
    }
    return (
      <span className="ml-2 text-muted" data-testid="auto-refresh-status">
        <Translate
          id="react.stockMovement.autoRefresh.updated.label"
          defaultMessage="Updated"
        />
        {` ${format(lastUpdated, 'hh:mm:ss a')}`}
      </span>
    );
  };

  return (
    <div className="d-flex align-items-center ml-auto mr-3">
      <div className="custom-control custom-switch">
        <input
          type="checkbox"
          role="switch"
          className="custom-control-input"
          id="auto-refresh-switch"
          data-testid="auto-refresh-switch"
          checked={checked}
          onChange={(event) => onChange(event.target.checked)}
        />
        <label className="custom-control-label" htmlFor="auto-refresh-switch">
          <Translate
            id="react.stockMovement.autoRefresh.label"
            defaultMessage="Auto-refresh"
          />
        </label>
      </div>
      {renderStatus()}
    </div>
  );
};

AutoRefreshSwitch.propTypes = {
  checked: PropTypes.bool.isRequired,
  onChange: PropTypes.func.isRequired,
  lastUpdated: PropTypes.instanceOf(Date),
  failure: PropTypes.string,
};

AutoRefreshSwitch.defaultProps = {
  lastUpdated: null,
  failure: null,
};

export default AutoRefreshSwitch;
