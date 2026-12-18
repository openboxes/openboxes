package org.pih.warehouse.product.lot

import org.apache.commons.lang3.StringUtils

import org.pih.warehouse.core.Constants

class LotNumberSanitizer {

    /**
     * @return a cleaned up version of the given lot that meets our requirements for a lot number.
     */
    String sanitize(String lotNumber) {
        String trimmedLotNumber = StringUtils.trimToNull(lotNumber)
        return isDefaultLotNumber(trimmedLotNumber) ? null : trimmedLotNumber
    }

    /**
     * @return the lot number in a form that can be compared against other lot numbers: sanitized and upper-cased
     */
    String toComparableLotNumber(String lotNumber) {
        // We include this upper-case conversion because lot numbers are stored in the database in the case that
        // they were provided but db comparisons (including uniqueness checks) are case-insensitive.
        return sanitize(lotNumber)?.toUpperCase()
    }

    /**
     * @return true if the given lot number is the reserved "DEFAULT" lot number, which we treat as no lot.
     *         We reserve this keyword because product availability uses it to represent no lot, so a real
     *         lot by that name would cause a conflict.
     */
    boolean isDefaultLotNumber(String lotNumber) {
        return Constants.DEFAULT_LOT_NUMBER.equalsIgnoreCase(lotNumber?.trim())
    }
}
