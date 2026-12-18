/**
 * Copyright (c) 2012 Partners In Health.  All rights reserved.
 * The use and distribution terms for this software are covered by the
 * Eclipse Public License 1.0 (http://opensource.org/licenses/eclipse-1.0.php)
 * which can be found in the file epl-v10.html at the root of this distribution.
 * By using this software in any fashion, you are agreeing to be bound by
 * the terms of this license.
 * You must not remove this notice, or any other, from this software.
 **/
package org.pih.warehouse.allocation

import org.pih.warehouse.core.Location
import org.pih.warehouse.requisition.RequisitionItem
import org.pih.warehouse.shipping.ShipmentItem

class BackorderMatch {

    ShipmentItem inboundItem
    RequisitionItem demand
    Integer quantityMatched

    /**
     * Cross-dock bins the stock was put away in, set only once that putaway is completed
     */
    List<Location> crossDockedBins

    @Override
    String toString() {
        return "BackorderMatch(demand=${demand?.id}, product=${demand?.product?.productCode}, quantity=${quantityMatched})"
    }
}
