import React, { useState } from 'react';

import { format } from 'date-fns';
import PropTypes from 'prop-types';

import Switch from 'components/form-elements/v2/Switch';
import useAutoRefresh from 'hooks/list-pages/useAutoRefresh';
import useTranslate from 'hooks/useTranslate';
import { readAutoRefreshPreference, writeAutoRefreshPreference } from 'utils/autoRefreshPreference';
import Translate from 'utils/Translate';

import './AutoRefreshSwitch.scss';

const TITLE = {
  id: 'react.default.autoRefresh.label',
  defaultMessage: 'Auto-refresh',
};

// Switch for a list page that keeps its rows up to date in the background. Owns the on/off
// choice and the refresh status, so that a status change re-renders only this switch:
// re-rendering the table would remount its pagination bar and wipe what the user is doing there.
const AutoRefreshSwitch = ({
  storageKey, refresh, isBlocked, resumeSignal,
}) => {
  const translate = useTranslate();
  const [checked, setChecked] = useState(() => readAutoRefreshPreference(storageKey));
  const { lastUpdated, failure, isStale } = useAutoRefresh({
    enabled: checked,
    refresh,
    isBlocked,
    retryOnError: false,
    resumeSignal,
  });

  const onChange = (on) => {
    setChecked(on);
    writeAutoRefreshPreference(storageKey, on);
  };

  const renderStateText = () => {
    if (failure) {
      return (
        <Translate
          id="react.default.autoRefresh.notUpdating.label"
          defaultMessage="Not updating"
        />
      );
    }
    if (isStale) {
      return (
        <Translate
          id="react.default.autoRefresh.paused.label"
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
          className={stateText ? 'auto-refresh-status ml-2 text-muted' : undefined}
          data-testid={stateText ? 'auto-refresh-status' : undefined}
        >
          {stateText}
        </span>
        {!stateText && lastUpdated && (
          <span className="auto-refresh-status ml-2 text-muted" data-testid="auto-refresh-status">
            <Translate
              id="react.default.autoRefresh.updated.label"
              defaultMessage="Updated"
            />
            {` ${format(lastUpdated, 'h:mm aaa')}`}
          </span>
        )}
      </>
    );
  };

  return (
    <div className="auto-refresh d-flex align-items-center ml-auto mr-3">
      <Switch
        value={checked}
        onChange={onChange}
        titles={{ checked: TITLE, unchecked: TITLE }}
        role="switch"
        aria-label={translate(TITLE.id, TITLE.defaultMessage)}
        data-testid="auto-refresh-switch"
      />
      {renderStatus()}
    </div>
  );
};

AutoRefreshSwitch.propTypes = {
  // localStorage key under which the page remembers the choice
  storageKey: PropTypes.string.isRequired,
  refresh: PropTypes.func.isRequired,
  isBlocked: PropTypes.func.isRequired,
  // Changes identity when a fetch succeeds
  resumeSignal: PropTypes.any, // eslint-disable-line react/forbid-prop-types
};

AutoRefreshSwitch.defaultProps = {
  resumeSignal: null,
};

export default AutoRefreshSwitch;
