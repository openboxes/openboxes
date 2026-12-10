import { confirmAlert } from 'react-confirm-alert';

import notification from 'components/Layout/notifications/notification';
import apiClient, { handleError, resetQuietErrorGuard } from 'utils/apiClient';

jest.mock('react-confirm-alert', () => ({ confirmAlert: jest.fn() }));
jest.mock('components/Layout/notifications/notification', () => ({
  __esModule: true,
  default: jest.fn(),
}));
jest.mock('components/LoginModal', () => ({ __esModule: true, default: () => null }));

const errorWith = (status, quiet) => ({
  config: quiet ? { quietErrors: true } : {},
  response: { status, data: { errorMessage: 'boom' } },
  message: 'Request failed',
});

describe('apiClient quiet errors', () => {
  const showNotification = jest.fn();

  beforeEach(() => {
    jest.clearAllMocks();
    notification.mockReturnValue(showNotification);
    resetQuietErrorGuard();
  });

  it.each([400, 403, 404, 500, 502])('quiet %i raises no notification', async (status) => {
    await expect(handleError(errorWith(status, true))).rejects.toBeDefined();

    expect(notification).not.toHaveBeenCalled();
    expect(showNotification).not.toHaveBeenCalled();
    expect(confirmAlert).not.toHaveBeenCalled();
  });

  it('first quiet 401 opens LoginModal once, second does not', async () => {
    await expect(handleError(errorWith(401, true))).rejects.toBeDefined();
    await expect(handleError(errorWith(401, true))).rejects.toBeDefined();

    expect(confirmAlert).toHaveBeenCalledTimes(1);
  });

  it('after resetQuietErrorGuard a quiet 401 opens LoginModal again', async () => {
    await expect(handleError(errorWith(401, true))).rejects.toBeDefined();
    resetQuietErrorGuard();
    await expect(handleError(errorWith(401, true))).rejects.toBeDefined();

    expect(confirmAlert).toHaveBeenCalledTimes(2);
  });

  it('non-quiet 500 still notifies', async () => {
    await expect(handleError(errorWith(500, false))).rejects.toBeDefined();

    expect(showNotification).toHaveBeenCalledWith({
      message: 'Internal server error',
      details: 'boom',
    });
  });

  it('non-quiet 401 always opens LoginModal', async () => {
    await expect(handleError(errorWith(401, false))).rejects.toBeDefined();
    await expect(handleError(errorWith(401, false))).rejects.toBeDefined();

    expect(confirmAlert).toHaveBeenCalledTimes(2);
  });

  it('keeps the quiet flag on the error config through the real interceptor chain', async () => {
    const adapter = jest.fn((config) => Promise.reject(Object.assign(new Error('Request failed'), {
      config,
      response: { status: 500, data: {}, config },
    })));

    await expect(apiClient.get('/api/x', { adapter, quietErrors: true })).rejects.toBeDefined();

    expect(adapter).toHaveBeenCalledTimes(1);
    expect(notification).not.toHaveBeenCalled();
  });
});
