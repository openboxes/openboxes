import React from 'react';

import PropTypes from 'prop-types';

import useTableArrowNavigation from 'hooks/useTableArrowNavigation';

/**
 * Brings the arrow navigation of `useTableArrowNavigation` to tables rendered by class components,
 * which cannot call hooks themselves. Wrap the table with it and the hook gets its ref on the
 * wrapping div. A function component does not need this wrapper, because it can call
 * `useTableArrowNavigation` itself.
 *
 * The hook only moves between marked cells, so every cell that should take part needs
 * `data-arrow-navigation="true"` and `data-column-id` with the id of its column.
 *
 * @param verticalOnly leaves left and right to the field, so they move the caret in it
 * @param onNavigatePastLastField called with the column when a forward move runs out of the last
 *        field of the table.
 */
const ArrowNavigationWrapper = ({ children, verticalOnly, onNavigatePastLastField }) => {
  const tableRef = useTableArrowNavigation({ verticalOnly, onNavigatePastLastField });

  return <div ref={tableRef}>{children}</div>;
};

export default ArrowNavigationWrapper;

ArrowNavigationWrapper.propTypes = {
  children: PropTypes.node.isRequired,
  verticalOnly: PropTypes.bool,
  onNavigatePastLastField: PropTypes.func,
};

ArrowNavigationWrapper.defaultProps = {
  verticalOnly: false,
  onNavigatePastLastField: undefined,
};
