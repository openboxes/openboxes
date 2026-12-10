import React from 'react';

import { fireEvent, render, screen } from '@testing-library/react';
import { RiDeleteBinLine } from 'react-icons/ri';
import { Provider } from 'react-redux';
import { MemoryRouter } from 'react-router-dom';
import { sessionStore } from 'regression-tests/__mocks__/screenHarness';

import ContextMenu from 'utils/ContextMenu';
import isRefreshBlocked from 'utils/isRefreshBlocked';

import '@testing-library/jest-dom';

// eslint-disable-next-line global-require
jest.mock('utils/apiClient', () => require('regression-tests/__mocks__/screenApiClient').default());

const renderMenu = () => render(
  <Provider store={sessionStore()}>
    <MemoryRouter>
      <ContextMenu
        id="sm1"
        actions={[{
          leftIcon: <RiDeleteBinLine />,
          label: 'react.default.button.delete.label',
          defaultLabel: 'Delete',
          onClick: jest.fn(),
        }]}
      />
    </MemoryRouter>
  </Provider>,
);

describe('ContextMenu and the auto-refresh block', () => {
  it('marks its trigger as open only while the menu is open', () => {
    renderMenu();
    const trigger = screen.getByTestId('dropdown-toggle');

    expect(trigger).not.toHaveAttribute('data-context-menu-open');
    expect(isRefreshBlocked()).toBe(false);

    fireEvent.click(trigger);

    expect(screen.getByTestId('dropdown-menu')).toBeInTheDocument();
    expect(trigger).toHaveAttribute('data-context-menu-open', 'true');
    expect(isRefreshBlocked()).toBe(true);

    fireEvent.click(trigger);

    expect(trigger).not.toHaveAttribute('data-context-menu-open');
    expect(isRefreshBlocked()).toBe(false);
  });
});
