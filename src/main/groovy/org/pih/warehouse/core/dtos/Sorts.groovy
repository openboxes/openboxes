package org.pih.warehouse.core.dtos

import org.pih.warehouse.sort.SortParamList

/**
 * Holds the context for sorting some collection of objects.
 */
trait Sorts {

    /**
     * The sorting rules to use.
     *
     * Specified via: "?sort=x,-y" or "?sort=x&sort=-y"
     */
    SortParamList sort = new SortParamList()

    /**
     * @return true if any sorting options were specified.
     */
    boolean isSortable() {
        return sort.sortParams
    }
}
