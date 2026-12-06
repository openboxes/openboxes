import React, { useState } from 'react';

import { format } from 'date-fns';
import PropTypes from 'prop-types';

import useAutoRefresh from 'hooks/list-pages/useAutoRefresh';
import { readAutoRefreshPreference, writeAutoRefreshPreference } from 'utils/autoRefreshPreference';
import Translate from 'utils/Translate';

// Owns the on/off choice and the refresh status, so that a status change re-renders only this
// switch: re-rendering the table would remount its pagination bar and wipe what the user is
// doing there.
const AutoRefreshSwitch = ({ refresh, isBlocked, resumeSignal }) => {
  const [checked, setChecked] = useState(readAutoRefreshPreference);
  const { lastUpdated, failure, isStale } = useAutoRefresh({
    enabled: checked,
    refresh,
    isBlocked,
    retryOnError: false,
    resumeSignal,
  });

  const onChange = (on) => {
    setChecked(on);
    writeAutoRefreshPreference(on);
  };

  const renderStateText = () => {
    if (failure) {
      return (
        <Translate
          id="react.stockMovement.autoRefresh.notUpdating.label"
          defaultMessage="Not updating"
        />
      );
    }
    if (isStale) {
      return (
        <Translate
          id="react.stockMovement.autoRefresh.paused.label"
          defaultMessage="Paused"
        />
      );
    }
    return null;
  };

  const renderStatus = () => {
    if (!checked) {
      return null;
    }
    const stateText = renderStateText();
    return (
      <>
        {/* Only state changes are announced; the update time ticking every 30 s is not */}
        <span
          role="status"
          className={stateText ? 'ml-2 text-muted' : undefined}
          data-testid={stateText ? 'auto-refresh-status' : undefined}
        >
          {stateText}
        </span>
        {!stateText && lastUpdated && (
          <span className="ml-2 text-muted" data-testid="auto-refresh-status">
            <Translate
              id="react.stockMovement.autoRefresh.updated.label"
              defaultMessage="Updated"
            />
            {` ${format(lastUpdated, 'hh:mm:ss a')}`}
          </span>
        )}
      </>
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
  refresh: PropTypes.func.isRequired,
  isBlocked: PropTypes.func.isRequired,
  // Changes identity when a fetch succeeds
  resumeSignal: PropTypes.any, // eslint-disable-line react/forbid-prop-types
};

AutoRefreshSwitch.defaultProps = {
  resumeSignal: null,
};

export default AutoRefreshSwitch;
