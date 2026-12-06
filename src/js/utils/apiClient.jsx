/* eslint-disable no-console */
import React from 'react';

import axios, { AxiosError } from 'axios';
import _ from 'lodash';
import { confirmAlert } from 'react-confirm-alert';

import notification from 'components/Layout/notifications/notification';
import LoginModal from 'components/LoginModal';
import NotificationType from 'consts/notificationTypes';

export const justRejectRequestError = (error) => Promise.reject(error);

const apiClient = axios.create({});
export const apiClientCustomResponseHandler = axios.create({});

export function parseResponse(data) {
  if (_.isArray(data)) {
    return _.map(data, (value) => (parseResponse(value)));
  }

  if (_.isPlainObject(data)) {
    const obj = {};
    _.forEach(data, (value, key) => { _.set(obj, key, parseResponse(value)); });
    return obj;
  }

  return data;
}

export const handleSuccess = (response) => response;

// Background requests (e.g. list auto-refresh) ask for quiet errors: no toasts, and the
// login modal is opened only once so a timer cannot stack modals.
let quietLoginShown = false;

export const resetQuietErrorGuard = () => {
  quietLoginShown = false;
};

export const handleError = (error) => {
  // If the client cancels the request before a response is returned, don't throw an error.
  // This can can occur, for example, if the user navigates very quickly through pages.
  if (axios.isCancel(error)) {
    return Promise.reject(error);
  }

  if (error?.config?.quietErrors) {
    if (error.response?.status === 401 && !quietLoginShown) {
      quietLoginShown = true;
      confirmAlert({
        customUI: (props) => (<LoginModal {...props} />),
      });
    }
    return Promise.reject(error);
  }

  const errorMessage = _.get(error, 'response.data.errorMessage', '');
  const errorMessages = _.get(error, 'response.data.errorMessages', []).join(', ');
  switch (error.response?.status) {
    case 400: {
      notification(NotificationType.ERROR_OUTLINED)({
        message: 'Bad request',
        details: errorMessages || errorMessage,
      });
      break;
    }

    case 401:
      confirmAlert({
        customUI: (props) => (<LoginModal {...props} />),
      });
      break;
    case 403:
      notification(NotificationType.WARNING)({
        message: 'Access denied',
        details: errorMessage || errorMessages,
      });
      break;
    case 404:
      notification(NotificationType.ERROR_OUTLINED)({
        message: 'Not found',
        details: errorMessage || errorMessages,
      });
      break;
    case 500:
      notification(NotificationType.ERROR_FILLED)({
        message: 'Internal server error',
        details: errorMessage || errorMessages,
      });
      break;
    default:
      // We don't want to spam "network errors" popups
      // when a user loses the connection, because
      // we are using the "Lost connection" message
      // for this, plus we are going to add a visual
      // indicator for this OBPIH-6088
      if (error?.code === AxiosError.ERR_NETWORK) {
        break;
      }
      notification(NotificationType.ERROR_FILLED)({
        message: error?.message,
        details: errorMessage || errorMessages,
      });
  }
  return Promise.reject(error);
};

// TODO: This is temporary cleaner. Once migration is complete it should be removed
const cleanUrlFromContextPath = (url) => url.replace('/openboxes', '');

export const urlInterceptor = (config) => {
  const contextPath = window.CONTEXT_PATH;
  const cleanedUrl = _.trimStart(config.url ? cleanUrlFromContextPath(config.url) : '', '/');

  if (!contextPath) {
    return { ...config, url: `/${cleanedUrl}` };
  }

  const cleanedContextPath = _.trimEnd(contextPath, '/');
  const url = `${cleanedContextPath}/${cleanedUrl}`;
  return { ...config, url };
};

export const handleValidationErrors = (setState) => (error) => {
  if (error.response?.status === 400) {
    const alertMessage = _.join(_.get(error, 'response.data.errorMessages', ''), ' ');
    setState({ alertMessage, showAlert: true });

    return Promise.reject(error);
  }

  return handleError(error);
};

export const mapToEmptyString = (values, valuesToSkip = []) => Object.keys(values)
  .reduce((acc, curr) => {
    if (values[curr] in valuesToSkip) {
      return acc;
    }

    if (_.isPlainObject(values[curr])) {
      const nestedObject = mapToEmptyString(values[curr], valuesToSkip);
      return {
        ...acc,
        nestedObject,
      };
    }

    if (values[curr]) {
      return {
        ...acc,
        [curr]: values[curr],
      };
    }
    return {
      ...acc,
      [curr]: '',
    };
  }, {});

apiClient.interceptors.response.use(handleSuccess, handleError);
apiClient.interceptors.request.use(urlInterceptor, justRejectRequestError);

apiClientCustomResponseHandler.interceptors.request.use(
  urlInterceptor,
  justRejectRequestError,
);

export default apiClient;
