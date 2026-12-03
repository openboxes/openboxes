/**
* Copyright (c) 2012 Partners In Health.  All rights reserved.
* The use and distribution terms for this software are covered by the
* Eclipse Public License 1.0 (http://opensource.org/licenses/eclipse-1.0.php)
* which can be found in the file epl-v10.html at the root of this distribution.
* By using this software in any fashion, you are agreeing to be bound by
* the terms of this license.
* You must not remove this notice, or any other, from this software.
**/
package org.pih.warehouse.inventory

import grails.core.GrailsApplication
import grails.gorm.PagedResultList
import grails.gorm.transactions.Transactional
import grails.util.Holders
import groovy.sql.BatchingStatementWrapper
import groovy.sql.Sql
import org.apache.commons.lang.StringEscapeUtils
import org.hibernate.Criteria
import org.hibernate.criterion.CriteriaSpecification
import org.hibernate.criterion.Criterion
import org.hibernate.criterion.DetachedCriteria
import org.hibernate.criterion.Junction
import org.hibernate.criterion.Projections
import org.hibernate.criterion.Restrictions
import org.hibernate.criterion.Subqueries
import org.hibernate.jdbc.ReturningWork
import org.hibernate.SQLQuery
import org.hibernate.sql.JoinType
import org.hibernate.type.StandardBasicTypes
import org.hibernate.type.Type
import org.pih.warehouse.PaginatedList
import org.pih.warehouse.api.AllocatedItem
import org.pih.warehouse.api.AvailableItem
import org.pih.warehouse.auth.AuthService
import org.pih.warehouse.core.ActivityCode
import org.pih.warehouse.core.ApplicationExceptionEvent
import org.pih.warehouse.core.Constants
import org.pih.warehouse.core.Location
import org.pih.warehouse.core.Tag
import org.pih.warehouse.core.date.JavaUtilDateParser
import org.pih.warehouse.core.date.LocalDateParser
import org.pih.warehouse.core.db.GormUtil
import org.pih.warehouse.inventory.product.availability.AvailableItemMap
import org.pih.warehouse.inventory.product.availability.InventoryByProduct
import org.pih.warehouse.jobs.RefreshProductAvailabilityJob
import org.pih.warehouse.order.OrderStatus
import org.pih.warehouse.product.Category
import org.pih.warehouse.product.Product
import org.pih.warehouse.product.ProductActivityCode
import org.pih.warehouse.product.ProductAvailability
import org.pih.warehouse.product.ProductType
import org.pih.warehouse.product.lot.ProductLot
import org.pih.warehouse.requisition.RequisitionStatus

import java.text.SimpleDateFormat
import java.time.LocalDate
import java.time.ZoneId

@Transactional
class ProductAvailabilityService {

    // The most products that getQuantityOnHandAtDate starts its query from (see fromTransactionEntries)
    private static final int PRODUCT_FIRST_JOIN_LIMIT = 100

    // A sortable key that orders transactions the same way as Transaction.compareTo. Fixed width (40 chars) so that
    // we can append the transaction id and use MAX() to find the most recent baseline transaction.
    //
    // Transactions can tie on the key: dates are stored to the second, and a baseline and its adjustment are often
    // created together with the same transaction date. On a tie the baseline comes first, so credits and debits that
    // tie with it are counted. If two baselines tie, the one with the highest id wins.
    private static final String TRANSACTION_SORT_KEY = """CONCAT(DATE_FORMAT(t.transaction_date, '%Y%m%d%H%i%s%f'),
                                                                 DATE_FORMAT(t.date_created, '%Y%m%d%H%i%s%f'))"""

    def dataSource
    def gparsService
    GrailsApplication grailsApplication
    InventoryItemManager inventoryItemManager
    def persistenceInterceptor
    def productService
    def locationService
    def inventoryService
    def dataService
    def sessionFactory

    def triggerRefreshProductAvailability(String locationId, List<String> productIds, Boolean forceRefresh) {
        Boolean delayStart = grailsApplication.config.openboxes.jobs.refreshProductAvailabilityJob.delayStart
        def delayInMilliseconds = delayStart ?
            Integer.valueOf(grailsApplication.config.openboxes.jobs.refreshProductAvailabilityJob.delayInMilliseconds) : 0
        Date runAt = new Date(System.currentTimeMillis() + delayInMilliseconds)
        log.info "Triggering refresh product availability with ${delayInMilliseconds} ms delay"
        RefreshProductAvailabilityJob.schedule(runAt,
            [locationId: locationId, productIds: productIds, forceRefresh: forceRefresh])
    }

    def refreshProductsAvailability(String locationId, List<String> productIds, Boolean forceRefresh) {
        // Calculate product availability for a single location/product, or all products within a single location
        if (locationId) {
            Location location = Location.load(locationId)
            if (productIds && locationId) {
                productIds.unique().each { productId ->
                    Product product = Product.load(productId)
                    refreshProductAvailability(location, product, forceRefresh)
                }
            }
            else {
                refreshProductAvailability(location, forceRefresh)
            }
        }
        // Calculate product availability for a single product within all locations
        else if (productIds) {
            productIds.unique().each { productId ->
                Product product = Product.load(productId)
                refreshProductAvailability(product, forceRefresh)
            }
        }
        // Calculate product availability for all products within all locations
        else {
            refreshProductAvailability(forceRefresh)
        }
    }

    def refreshProductsAvailability(String locationId, List<String> productIds, List<String> binLocationIds, Boolean forceRefresh) {
        if (locationId && productIds && !binLocationIds) {
            refreshProductsAvailability(locationId, productIds, forceRefresh)
            return
        }

        if (!locationId || !productIds) {
            log.info "Stopping refreshing product availability because of lack of location id or product id"
            return
        }

        Location location = Location.load(locationId)
        List<Location> binLocations = []
        binLocationIds.unique().each {
            if (it) {
                binLocations << Location.load(it)
            } else {
                binLocations << null
            }
        }

        productIds.each { String productId ->
            Product product = Product.load(productId)
            refreshProductAvailability(location, product, binLocations, forceRefresh)
        }
    }

    def refreshProductAvailability(Boolean forceRefresh) {
        // Compute bin locations from transaction entries for all products over all depot locations
        // Uses GPars to improve performance (OBNAV Benchmark: 5 minutes without, 45 seconds with)
        def startTime = System.currentTimeMillis()
        gparsService.withPool('RefreshAllProducts') {
            locationService.depots.eachParallel { Location loc ->
                persistenceInterceptor.init()
                Location location = Location.get(loc.id)
                refreshProductAvailability(location, forceRefresh)
                persistenceInterceptor.flush()
                persistenceInterceptor.destroy()
            }
        }
        log.info "Refreshed product availability in ${System.currentTimeMillis() - startTime}ms"
    }

    def refreshProductAvailability(Product product, Boolean forceRefresh) {
        // Compute bin locations from transaction entries for specific product over all depot locations
        // Uses GPars to improve performance (OBNAV Benchmark: 5 minutes without, 45 seconds with)
        def startTime = System.currentTimeMillis()
        gparsService.withPool('RefreshSingleProduct') {
            locationService.depots.eachParallel { Location loc ->
                persistenceInterceptor.init()
                Location location = Location.get(loc.id)
                refreshProductAvailability(location, product, forceRefresh)
                persistenceInterceptor.flush()
                persistenceInterceptor.destroy()
            }
        }
        log.info "Refreshed product availability in ${System.currentTimeMillis() - startTime}ms"
    }

    def refreshProductAvailability(Location location, Boolean forceRefresh) {
        return refreshProductAvailability(location, null, forceRefresh)
    }

    def refreshProductAvailability(Location location, Product product, Boolean forceRefresh) {
        log.info "Refreshing product availability location ${location}, product ${product}, forceRefresh ${forceRefresh}..."
        def startTime = System.currentTimeMillis()
        List binLocations = product ? calculateBinLocations(location, product) : calculateBinLocations(location)
        // FIXME: if this deadlocks, it safe to auto-retry here?
        boolean success = saveProductAvailability(location, product, binLocations, forceRefresh)
        if (success) {
            log.info "Refreshed ${binLocations?.size()} product availability records for product (${product}) and location (${location}) in ${System.currentTimeMillis() - startTime}ms"
        } else {
            log.error "Could not refresh ${binLocations?.size()} product availability records for product (${product}) and location (${location}) after ${System.currentTimeMillis() - startTime}ms"
        }
    }

    def refreshProductAvailability(Location location, Product product, List<Location> binLocations, Boolean forceRefresh) {
        log.info "Refreshing product availability location ${location}, product ${product}, binLocations ${binLocations}, forceRefresh ${forceRefresh}..."
        def startTime = System.currentTimeMillis()
        List calculatedBinLocations = calculateBinLocations(location, product, binLocations)
        // FIXME: if this deadlocks, it safe to auto-retry here?
        boolean success = saveProductAvailability(location, product, calculatedBinLocations, forceRefresh)
        if (success) {
            log.info "Refreshed ${calculatedBinLocations?.size()} product availability records for product (${product?.productCode}), binLocations ${binLocations} and location (${location}) in ${System.currentTimeMillis() - startTime}ms"
        } else {
            log.error "Could not refresh ${calculatedBinLocations?.size()} product availability records for product (${product?.productCode}) and location (${location}) after ${System.currentTimeMillis() - startTime}ms"
        }
    }

    def calculateBinLocationsAsOfDate(Location location, Date date) {
        def binLocations = inventoryService.getBinLocationDetails(location, date)
        binLocations = transformBinLocations(binLocations, [])
        return binLocations
    }

    def calculateBinLocations(Location location) {
        return calculateBinLocations(location, null as Product)
    }

    def calculateBinLocations(Location location, Product product) {
        List<BinLocationItem> binLocations
        if (product) {
            binLocations = inventoryService.getProductQuantityByBinLocation(location, product, Boolean.TRUE)
        } else {
            binLocations = inventoryService.getBinLocationDetails(location)
        }
        List<AllocatedItem> picked =
                getQuantityPickedByProductAndLocation(location, product)
        return transformBinLocations(binLocations, picked)
    }

    def calculateBinLocations(Location location, Product product, List<Location> binLocations) {
        def binLocationsWithQuantity = inventoryService.getProductQuantityByBinLocation(location, product, binLocations, Boolean.TRUE)
        // cleanse bin locations, to ensure that we accidentally don't overwrite
        // (in case INVENTORY or PRODUCT_INVENTORY transaction had entries with other bins)
        if (binLocations) {
            binLocationsWithQuantity = binLocationsWithQuantity.findAll { binLocations*.id?.contains(it.id) }
        }
        def picked = getQuantityPickedByProductAndLocation(location, product)
        return transformBinLocations(binLocationsWithQuantity, picked)
    }

    /**
     * Get quantity allocated for bin locations and inventory items for a specific location (origin) and product.
     * Data is pulled from:
     *  1. Picklist items from pending requisitions (outbound stock movements) with origin being provided location
     *     that are *NOT* having RECALLED inventory item (inventoryItem.lotStatus) or bin location *WITHOUT*
     *     HOLD_STOCK in the supported activity (location.supportedActivities).
     *  2. Picklist items from pending orders (outbound returns) with origin being provided location.
     *     (IMPORTANT: Outbound returns can have picked items with RECALLED lots and bins with HOLD_STOCK activity)
     * */
    List<AllocatedItem> getQuantityPickedByProductAndLocation(Location location, Product product) {
        def query = """
            SELECT 
                bin_location_id as bin_location_id, 
                inventory_item_id as inventory_item_id, 
                SUM(quantity_picked) as quantity_allocated
            FROM (
                SELECT
                    pli.bin_location_id as bin_location_id,
                    pli.inventory_item_id as inventory_item_id,
                    sum(pli.quantity) as quantity_picked
                FROM picklist_item pli
                    INNER JOIN picklist p ON pli.picklist_id = p.id
                    LEFT JOIN requisition_item ri ON pli.requisition_item_id = ri.id
                    LEFT JOIN requisition r ON p.requisition_id = r.id
                    LEFT JOIN inventory_item ii ON pli.inventory_item_id = ii.id
                    LEFT JOIN location l ON pli.bin_location_id = l.id
                    LEFT JOIN (
                        SELECT
                            GROUP_CONCAT(lsa_select.supported_activities_string) as activities,
                            lsa_select.location_id as location_id
                        FROM location_supported_activities lsa_select
                        GROUP BY lsa_select.location_id
                    ) lsa ON lsa.location_id = l.id
                WHERE (r.origin_id = :locationId 
                    AND r.status IN (:pendingRequisitionStatuses))
                  AND (ri.id IS NOT NULL AND (ii.lot_status IS NULL OR ii.lot_status != 'RECALLED') 
                  AND (lsa.activities IS NULL OR lsa.activities NOT LIKE '%HOLD_STOCK%'))
                  AND (:productId = '' OR ri.product_id = :productId)
                GROUP BY pli.bin_location_id, pli.inventory_item_id
                UNION
                SELECT
                    pli.bin_location_id as bin_location_id,
                    pli.inventory_item_id as inventory_item_id,
                    sum(pli.quantity) as quantity_picked
                FROM picklist_item pli
                    INNER JOIN picklist p ON pli.picklist_id = p.id
                    LEFT JOIN order_item oi ON pli.order_item_id = oi.id
                    LEFT JOIN `order` o ON p.order_id = o.id
                    LEFT JOIN inventory_item ii ON pli.inventory_item_id = ii.id
                WHERE (o.origin_id = :locationId 
                    AND o.status IN (:pendingOrderStatuses))
                  AND (oi.id IS NOT NULL)
                  AND (:productId = '' OR oi.product_id = :productId)
                GROUP BY pli.bin_location_id, pli.inventory_item_id
            ) as requisition_order_union
            GROUP BY bin_location_id, inventory_item_id;
        """

        SQLQuery sqlQuery = sessionFactory.currentSession.createSQLQuery(query)
        List results = sqlQuery.addScalar("bin_location_id", StandardBasicTypes.STRING)
                .addScalar("inventory_item_id", StandardBasicTypes.STRING)
                .addScalar("quantity_allocated", StandardBasicTypes.BIG_DECIMAL)
                .setString("locationId", location?.id)
                .setString("productId", product?.id ?: '')
                .setParameterList("pendingRequisitionStatuses", RequisitionStatus.listPending().collect { it.name() })
                .setParameterList("pendingOrderStatuses", OrderStatus.listPending().collect { it.name() })
                .setResultTransformer(Criteria.ALIAS_TO_ENTITY_MAP)
                .list()

        return results.collect { result ->
            new AllocatedItem([
                    binLocation      : Location.load(result["bin_location_id"]),
                    inventoryItem    : InventoryItem.load(result["inventory_item_id"]),
                    quantityAllocated: result["quantity_allocated"]
            ])
        }
    }

    boolean saveProductAvailability(Location location, Product product, List binLocations, Boolean forceRefresh) {
        log.info "Saving product availability for product=${product?.productCode}, location=${location}"
        def batchSize = Holders.config.openboxes.inventorySnapshot.batchSize ?: 1000
        def startTime = System.currentTimeMillis()

        try {
            Sql sql = new Sql(dataSource)

            // Execute SQL in batches
            // FIXME recover from deadlocks
            sql.withBatch(batchSize) { BatchingStatementWrapper stmt ->
                // If we need to force refresh then we want to set quantity on hand for all
                // matching records to 0.
                if (forceRefresh) {
                    // Allows the SQL IFNULL to work properly
                    //   IFNULL(null, product_id)
                    //   IFNULL('10003', product_id)
                    String productId = product?.id?"'${product?.id}'":null
                    String forceRefreshStatement = String.format(
                            "delete from product_availability " +
                                    "where location_id = '${location.id}' " +
                                    "and product_id = IFNULL(%s, product_id);", productId)
                    stmt.addBatch(forceRefreshStatement)
                }
                binLocations.eachWithIndex { Map binLocationEntry, index ->
                    String insertStatement = generateInsertStatement(location, binLocationEntry)
                    stmt.addBatch(insertStatement)
                }
                stmt.executeBatch()
            }
            log.info "Saved ${binLocations?.size()} records for location ${location} in ${System.currentTimeMillis() - startTime}ms"

        } catch (Exception e) {
            log.error("Error executing batch update for ${location.name}: " + e.message, e)
            grailsApplication.mainContext.publishEvent(new ApplicationExceptionEvent(e, location))
            return false
        }

        return true
    }

    String generateInsertStatement(Location location, Map entry) {
        String productId = "${StringEscapeUtils.escapeSql(entry.product?.id)}"
        String productCode = "${StringEscapeUtils.escapeSql(entry.product?.productCode)}"
        String lotNumber = entry?.inventoryItem?.lotNumber ?
                "'${StringEscapeUtils.escapeSql(entry?.inventoryItem?.lotNumber)}'" : "'DEFAULT'"
        String inventoryItemId = entry?.inventoryItem?.id ?
                "'${StringEscapeUtils.escapeSql(entry?.inventoryItem?.id)}'" : "NULL"
        String binLocationId = entry?.binLocation?.id ?
                "'${StringEscapeUtils.escapeSql(entry?.binLocation?.id)}'" : "NULL"
        String binLocationName = entry?.binLocation?.name ?
                "'${StringEscapeUtils.escapeSql(entry?.binLocation?.name)}'" : "'DEFAULT'"

        Integer onHandQuantity = entry.quantity?:0
        Integer quantityAllocated = entry.quantityAllocated?:0
        Integer quantityOnHold = entry.quantityOnHold?:0
        Integer quantityAvailableToPromise = onHandQuantity - quantityAllocated - quantityOnHold
        def insertStatement =
                "INSERT INTO product_availability (id, version, location_id, product_id, product_code, " +
                        "inventory_item_id, lot_number, bin_location_id, bin_location_name, " +
                        "quantity_on_hand, quantity_allocated, quantity_on_hold, quantity_available_to_promise, date_created, last_updated) " +
                        "values ('${UUID.randomUUID().toString()}', 0, '${location?.id}', " +
                        "'${productId}', '${productCode}', " +
                        "${inventoryItemId}, ${lotNumber}, " +
                        "${binLocationId}, ${binLocationName}, ${onHandQuantity}, ${quantityAllocated}, ${quantityOnHold}, ${quantityAvailableToPromise}, now(), now()) " +
                        "ON DUPLICATE KEY UPDATE quantity_on_hand=${onHandQuantity}, quantity_allocated=${quantityAllocated}, quantity_on_hold=${quantityOnHold}, quantity_available_to_promise=${quantityAvailableToPromise}, version=version+1, last_updated=now()"
        return insertStatement
    }

    def transformBinLocations(List<BinLocationItem> binLocations, List<AllocatedItem> pickedItems) {
        long startTime = System.currentTimeMillis()
        // Group picked items by inventory item/bin location pair to use the advantage of O(1) for read operations of Map
        // instead of O(n) for List in the collect below (OBGM-508)
        Map<List<String>, List<AllocatedItem>> pickedItemsGrouped =
                pickedItems.groupBy{ [it.inventoryItem.id, it.binLocation?.id ]}
        List<Map<String, Object>> binLocationsTransformed = binLocations.collect { it ->
            [
                product          : [id: it?.product?.id, productCode: it?.product?.productCode, name: it?.product?.name],
                inventoryItem    : [id: it?.inventoryItem?.id, lotNumber: it?.inventoryItem?.lotNumber, expirationDate: it?.inventoryItem?.expirationDate],
                binLocation      : [id: it?.binLocation?.id, name: it?.binLocation?.name],
                quantity         : it.quantity,
                quantityAllocated: pickedItems
                        ? (pickedItemsGrouped[[it.inventoryItem?.id, it.binLocation?.id]]?.sum{ AllocatedItem  val -> val.quantityAllocated } ?: 0)
                        : 0,
                quantityOnHold   : it?.isOnHold || it?.inventoryItem?.lotStatus == LotStatusCode.RECALLED ? it.quantity : 0
            ]
        }
        log.debug("Collecting inside transformBinLocations took: " + (System.currentTimeMillis() - startTime) + " ms")

        // Attempting to prevent deadlock due to gap locks
        binLocationsTransformed = binLocationsTransformed.sort { a, b ->
            a?.binLocation?.name <=> b?.binLocation?.name ?:
                    a?.product?.productCode <=> b?.product?.productCode ?:
                            a?.inventoryItem?.lotNumber <=> b?.inventoryItem?.lotNumber
        }

        return binLocationsTransformed
    }

    def getQuantityOnHand(Location location) {
        def productAvailability = ProductAvailability.createCriteria().list {
            resultTransformer(Criteria.ALIAS_TO_ENTITY_MAP)
            projections {
                // Need to use alias other than product to prevent conflict
                groupProperty("product", "p")
                sum("quantityOnHand", "quantityOnHand")
            }
            eq("location", location)
        }

        return productAvailability
    }

    def getQuantityOnHand(InventoryItem inventoryItem) {
        def quantityOnHand = ProductAvailability.createCriteria().get {
            projections {
                sum("quantityOnHand")
            }
            eq("inventoryItem", inventoryItem)
        }

        return quantityOnHand
    }

    /**
     * Each requested lot's expiration date and the depots holding it, sorted by name. Bin locations roll up into
     * their depot and only positive holdings count. Lots that are not in inventory yet are left out of the result.
     */
    List<LotAvailabilityDto> getAvailabilityInAllDepots(AvailabilityCommand command) {
        List<ProductLot> productLots = command.productLots.collect {
            new ProductLot(product: it.product, lotNumber: it.lotNumber)
        }
        List<InventoryItem> inventoryItems = inventoryItemManager.getInventoryItems(productLots)

        if (!inventoryItems) {
            return []
        }

        // The query returns one row per lot and depot, with the quantities of the depot's bin locations summed up.
        // Those rows are then split per lot, since a single query covers all of the lots that were asked about.
        Map<InventoryItem, List<DepotAvailabilityDto>> productAvailabilitiesByDepotAndLot = ProductAvailability.createCriteria().list {
            resultTransformer(Criteria.ALIAS_TO_ENTITY_MAP)
            projections {
                groupProperty("inventoryItem", "inventoryItem")
                groupProperty("location", "location")
                sum("quantityOnHand", "qoh")
            }
            'in'("inventoryItem", inventoryItems)
            gt("quantityOnHand", 0)
        }.groupBy {
            it.inventoryItem as InventoryItem
        }.collectEntries { InventoryItem inventoryItem, List<Map> depotRows ->
            [(inventoryItem): depotRows.collect {
                DepotAvailabilityDto.from(it.location as Location, it.qoh as Integer)
            }.sort { it.depot.name }]
        }

        return inventoryItems.collect { LotAvailabilityDto.from(it, productAvailabilitiesByDepotAndLot[it] ?: []) }
    }

    Integer getQuantityOnHand(Product product, Location location) {
        def productAvailability = ProductAvailability.createCriteria().list {
            resultTransformer(Criteria.ALIAS_TO_ENTITY_MAP)
            projections {
                sum("quantityOnHand", "quantityOnHand")
            }
            eq("location", location)
            eq("product", product)
        }

        return productAvailability?.get(0)?.quantityOnHand ?: 0
    }

    def getQuantityOnHand(List<Product> products, Location location) {
        def productAvailability = ProductAvailability.createCriteria().list {
            resultTransformer(Criteria.ALIAS_TO_ENTITY_MAP)
            projections {
                // Need to use alias other than product to prevent conflict
                groupProperty("product", "prod")
                sum("quantityOnHand", "quantityOnHand")
            }
            eq("location", location)
            'in'("product", products)
        }

        return productAvailability
    }

    def getQuantityOnHandInBinLocation(InventoryItem inventoryItem, Location binLocation) {
        def quantityOnHand = ProductAvailability.createCriteria().get {
            projections {
                sum("quantityOnHand")
            }
            eq("inventoryItem", inventoryItem)
            eq("binLocation", binLocation)
        }

        return quantityOnHand
    }

    def getQuantityNotPickedInBinLocation(InventoryItem inventoryItem, Location location, Location binLocation) {
        return ProductAvailability.createCriteria().get {
            projections {
                sum("quantityNotPicked")
            }
            eq("location", location)
            eq("inventoryItem", inventoryItem)
            if (binLocation) {
                eq("binLocation", binLocation)
            } else {
                isNull("binLocation")
            }
        }
    }

    def getQuantityNotPickedInLocation(Product product, Location location) {
        return  ProductAvailability.createCriteria().get {
            projections {
                sum("quantityNotPicked")
            }
            eq("product", product)
            eq("location", location)
        }
    }

    Map<Product, Integer> getCurrentInventory(Location location) {
        return getQuantityOnHandByProduct(location)
    }

    def getInventoryByProduct(Location location) {
        return getInventoryByProduct(location, [])
    }

    def getInventoryByProduct(Location location, List<Category> categories) {
        def categoriesQuery = "";
        def queryArguments = [location: location]

        if (categories) {
            categoriesQuery = "and pa.product.category.id in (:categories)"
            queryArguments += [categories: categories.id]
        }

        def quantityMap = [:]
        if (location) {
            def results = ProductAvailability.executeQuery("""
						select pa.product, sum(pa.quantityOnHand),
						 sum(case when pa.quantityAvailableToPromise > 0 then pa.quantityAvailableToPromise else 0 end)
						from ProductAvailability pa
						where pa.location = :location
						${categoriesQuery}
						group by pa.product
						""".toString(), queryArguments)
            results.each {
                quantityMap[it[0]] = [
                        quantityOnHand              : it[1],
                        quantityAvailableToPromise  : it[2]
                ]
            }
        }

        return quantityMap
    }

    /**
     * Calculate quantities based on expiration filter.
     * @param productAvailabilityRecords
     * @param expirationFilter
     * @return
     * Return map with:
     * expiredQuantityAvailableToPromise - quantity available to promise that is expired based on expiration filter
     * finalQuantityAvailableToPromise - quantity available to promise after applying expiration filter
     * quantityOnHand - total quantity on hand (not affected by expiration filter)
     * quantityAvailableToPromise - total quantity available to promise (not affected by expiration filter)
     */
    private static Map<String, Integer> calculateQuantitiesByExpirationFilter(List<ProductAvailability> productAvailabilityRecords, ExpirationFilter expirationFilter) {
        boolean removeExpiredStock = expirationFilter == ExpirationFilter.SUBTRACT_EXPIRED_STOCK
        Date today = new Date()
        Date maxDate = removeExpiredStock ? today : today + (expirationFilter.days ?: 0)
        // Quantity available to promise before applying expiration filter
        Integer quantityAvailableToPromise = productAvailabilityRecords.sum { it.quantityAvailableToPromise ?: 0 }
        // Final quantity available to promise - quantity available to promise subtracted by expired stock based on expiration filter
        Integer finalQuantityAvailableToPromise = productAvailabilityRecords.sum { ProductAvailability paRecord ->
            // We can return immedietaly if we do not want to subtract expired stock
            if (expirationFilter == ExpirationFilter.DO_NOT_SUBTRACT_EXPIRED_STOCK) {
                return paRecord.quantityAvailableToPromise ?: 0
            }
            // We want to include inventory items that either don't have expiration date or have expiration date after maxDate (or >= maxDate if removing expired stock)
            InventoryItem inventoryItem = paRecord.inventoryItem
            if (!inventoryItem.expirationDate || (removeExpiredStock ? inventoryItem.expirationDate >= maxDate : inventoryItem.expirationDate > maxDate)) {
                return paRecord.quantityAvailableToPromise ?: 0
            }
            return 0
        }
        // Quantity on hand is used only to calculate the inventory level status
        Integer quantityOnHand = productAvailabilityRecords.sum { it.quantityOnHand ?: 0 }

        return [
            // Expired quantity is just quantity available to promise subtracted by final quantity available to promise (removed stock based on expiration filter)
            expiredQuantityAvailableToPromise: quantityAvailableToPromise - finalQuantityAvailableToPromise,
            finalQuantityAvailableToPromise: finalQuantityAvailableToPromise,
            quantityOnHand: quantityOnHand,
        ]
    }

    /**
     * Find product availability record grouped by product that satisfy the filters which contain primarily:
     * expiration (we can include/exclude inventory items that expire in 30/90/180/365 days),
     * additionalLocations - locations to search (and sum) the stock in (other than current location)
     */
    List<InventoryByProduct> getInventoriesByProduct(List<Location> additionalLocations,
                                                     List<Category> categories,
                                                     List<Tag> productTags,
                                                     ExpirationFilter expiration) {
        List<Location> locations = [AuthService.currentLocation]
        if (additionalLocations) {
            locations.addAll(additionalLocations)
        }
        List<ProductAvailability> productsAvailabilityRecords = ProductAvailability.createCriteria().list {
            setResultTransformer(CriteriaSpecification.DISTINCT_ROOT_ENTITY)
            createAlias("inventoryItem", "ii", JoinType.INNER_JOIN)
            createAlias("product", "p", JoinType.INNER_JOIN)
            createAlias("p.synonyms", "syn", JoinType.LEFT_OUTER_JOIN)
            createAlias("p.category", "category", JoinType.LEFT_OUTER_JOIN)
            createAlias("p.tags", "tags", JoinType.LEFT_OUTER_JOIN)
            inList("location", locations)

            if (categories) {
                inList("p.category", categories)
            }
            if (productTags) {
                'in'("tags.id", productTags.id)
            }
        }
        Map<Product, List<ProductAvailability>> productAvailabilityRecordsByProduct =
                productsAvailabilityRecords.groupBy { it.product }

        return productAvailabilityRecordsByProduct.collect { Product product, List<ProductAvailability> paRecords ->
            Map<String, Integer> quantities = calculateQuantitiesByExpirationFilter(paRecords, expiration)
            return new InventoryByProduct(
                    product: product,
                    quantityOnHand: quantities.quantityOnHand,
                    finalQuantityAvailableToPromise: quantities.finalQuantityAvailableToPromise,
                    expiredQuantityAvailableToPromise: quantities.expiredQuantityAvailableToPromise,
            )
        }
    }

    Map<Product, Integer> getQuantityOnHandByProduct(Location location) {
        def quantityMap = [:]
        if (location) {
            def results = ProductAvailability.executeQuery("""
						select pa.product, sum(pa.quantityOnHand)
						from ProductAvailability pa
						where pa.location = :location
						group by pa.product
						""", [location: location])
            results.each {
                quantityMap[it[0]] = it[1]
            }
        }

        return quantityMap
    }

    Map<Product, Integer> getQuantityOnHandByProduct(Location location, List<Product> products) {
        def quantityMap = [:]
        if (location) {
            def results = ProductAvailability.executeQuery("""
						select pa.product, sum(pa.quantityOnHand)
						from ProductAvailability pa
						where pa.location = :location
						and pa.product in (:products)
						group by pa.product
						""", [location: location, products:products])
            results.each {
                quantityMap[it[0]] = it[1]
            }
        }

        return quantityMap
    }

    Map<Location, Integer> getQuantityOnHandByLocation(Product product, List<Location> locations) {
        Map<Location, Integer> quantityMap = [:]
        if (!product || !locations) {
            return quantityMap
        }

        List results = ProductAvailability.executeQuery("""
                    select pa.location, sum(pa.quantityOnHand)
                    from ProductAvailability pa
                    where pa.product = :product
                    and pa.location in (:locations)
                    group by pa.location
                    """, [product: product, locations: locations])
        results.each {
            quantityMap[it[0]] = it[1] as Integer
        }

        return quantityMap
    }

    Map<String, Integer> getQuantityAvailableToPromiseByProduct(Location location, List<Product> products) {
        def quantityMap = [:]
        if (location) {
            def results = ProductAvailability.executeQuery("""
						select pa.product.id, sum(case when pa.quantityAvailableToPromise > 0 then pa.quantityAvailableToPromise else 0 end)
						from ProductAvailability pa
						where pa.location = :location
						and pa.product in (:products)
						group by pa.product
						""", [location: location, products:products])

            results.each {
                quantityMap[it[0]] = it[1]
            }
        }

        if (products.size() != quantityMap.size()) {
            def missingProducts = products*.id - quantityMap.keySet()
            missingProducts.each { productId ->
                if (!quantityMap[productId]) {
                    quantityMap[productId] = 0
                }
            }
        }

        return quantityMap
    }

    Map<Product, Map<Location, Integer>> getQuantityOnHandByProduct(List<Location> locations, List<Category> categories) {
        def categoriesQuery = "";
        def queryArguments = [locations: locations]
        // if we don't have categories and checkbox is checked, then we should get all of the products
        if (categories) {
            categoriesQuery = "and category.id in (:categories)"
            queryArguments += [categories: categories.collect { it.id }]
        }
        def quantityMap = [:]
        if (locations) {
            def results = ProductAvailability.executeQuery("""
						select product, pa.location, category.name, sum(pa.quantityOnHand),
						 sum(case when pa.quantityAvailableToPromise > 0 then pa.quantityAvailableToPromise else 0 end)
						from ProductAvailability pa, Product product, Category category
						where pa.location in (:locations)
						${categoriesQuery}
						and pa.product = product
						and pa.product.category = category
						group by product, pa.location, category.name
						""".toString(), queryArguments)

            results.each {
                if (!quantityMap[it[0]]) {
                    quantityMap[it[0]] = [:]
                }
                quantityMap[it[0]][it[1]?.id] = [quantityOnHand: it[3], quantityAvailableToPromise: it[4]]
            }
        }

        return quantityMap
    }

    List getQuantityOnHandByBinLocation(Location location, List<InventoryItem> inventoryItems = []) {
        if (!location) {
            return []
        }
        Map arguments = [ location: location ]
        if (inventoryItems) {
            arguments.inventoryItems = inventoryItems.id
        }
        def results = ProductAvailability.executeQuery("""
                    select 
                        pa.product, 
                        pa.inventoryItem,
                        pa.binLocation,
                        sum(pa.quantityOnHand),
                        sum(case when pa.quantityAvailableToPromise > 0 then pa.quantityAvailableToPromise else 0 end)
                    from ProductAvailability pa
                    left outer join pa.inventoryItem ii
                    left outer join pa.binLocation bl
                    where pa.location = :location""" +
                "${inventoryItems ? " and pa.inventoryItem.id in (:inventoryItems) " : " "}" +
                """group by pa.product, pa.inventoryItem, pa.binLocation""", arguments)

        return collectQuantityOnHandByBinLocation(results)
    }

    List getAvailableQuantityOnHandByBinLocation(Location location, List<InventoryItem> inventoryItems = []) {
        def data = []

        Map arguments = [ location: location ]
        if (inventoryItems) {
            arguments.inventoryItems = inventoryItems.id
        }

        if (location) {
            def results = ProductAvailability.executeQuery("""
						select 
						    pa.product, 
						    pa.inventoryItem,
						    pa.binLocation,
						    sum(pa.quantityOnHand),
                            sum(pa.quantityAvailableToPromise)
						from ProductAvailability pa
						left outer join pa.inventoryItem ii
						left outer join pa.binLocation bl
						where pa.location = :location and pa.quantityOnHand > 0""" +
                        "${inventoryItems ? " and pa.inventoryItem.id in (:inventoryItems) " : " "}" +
						"""group by pa.product, pa.inventoryItem, pa.binLocation""", arguments)

            data = collectQuantityOnHandByBinLocation(results)
        }
        return data
    }

    /**
     * Fetches the stock of a list of products at a facility at a given moment in time.
     *
     * @param facility
     * @param products
     * @param at The moment in time to fetch stock for. If not provided, will fetch the current stock of each item.
     * @return a map of AvailableItem keyed on ProductAvailabilityKey
     */
    AvailableItemMap getAvailableItemsAtDateAsMap(
            Location facility,
            Collection<Product> products,
            Date at=null) {

        List<AvailableItem> availableItems = getAvailableItemsAtDate(facility, products, at)

        AvailableItemMap availableItemsMap = new AvailableItemMap()
        availableItemsMap.putAll(availableItems)
        return availableItemsMap
    }

    /**
     * Fetches the stock of a list of products at a facility at a given moment in time. Excludes any items where
     * quantity on hand is zero.
     *
     * @param facility The location to fetch stock for.
     * @param products The products to fetch stock for.
     * @param at The moment in time to fetch stock for. If not provided, will fetch the current stock of each item.
     */
    List<AvailableItem> getAvailableItemsAtDate(Location facility, Collection<Product> products, Date at=null) {
        // If date is not provided, or it is provided but it's now or in the future, we fetch the stock as it is
        // currently (filtering out any items with no quantity). This means we're allowed to simply query product
        // availability since it contains up to date stock.
        Date now = new Date()
        if (at == null || at == now || at.after(now)) {
            return getAvailableItems(facility, products.collect{ it.id }, false, true)
        }

        // Otherwise we're trying to fetch stock at a specific moment in time, so we need to calculate it ourselves
        // by iterating through transaction history and summing up all the quantities until that moment.
        List<TransactionEntry> transactionEntries = inventoryService.getTransactionEntriesBeforeDate(
                facility, products, at)

        // Filter out any items where QoH == 0 because we have no need to operate on items with no quantity.
        return inventoryService.getQuantityAsAvailableItems(transactionEntries).findAll{ it.quantityOnHand != 0 }
    }

    /**
     * Same as getAvailableItemsAtDateAsMap, except that stock at a past date is calculated in the database (see
     * getQuantityOnHandAtDate) rather than by loading the transaction history into memory.
     *
     * Only used by the transaction report for now (see #6201).
     *
     * @param facility The location to fetch stock for.
     * @param products The products to fetch stock for.
     * @param at The moment in time to fetch stock for. If not provided, will fetch the current stock of each item.
     * @return a map of AvailableItem keyed on ProductAvailabilityKey
     */
    AvailableItemMap getQuantityOnHandAtDateAsMap(Location facility, Collection<Product> products, Date at=null) {
        // Current stock comes from product availability, the same as getAvailableItemsAtDate
        Date now = new Date()
        List<AvailableItem> availableItems = (at == null || at == now || at.after(now))
                ? getAvailableItems(facility, products.collect{ it.id }, false, true)
                : getQuantityOnHandAtDate(facility, products, at)

        AvailableItemMap availableItemsMap = new AvailableItemMap()
        availableItemsMap.putAll(availableItems)
        return availableItemsMap
    }

    /**
     * Calculates the stock of each inventory item + bin at a facility at a moment in time, excluding items where
     * quantity on hand is zero.
     *
     * The quantities are summed in the database so that we don't need to load the transaction history into memory
     * (see #6201). It follows the same rules as InventoryService.getQuantityByProductAndInventoryItemMap, which
     * replays the history from most recent to oldest:
     * 1) Transactions are ordered by transaction date, then by date created (see Transaction.compareTo).
     * 2) A PRODUCT_INVENTORY transaction is a baseline of the product at the facility. Only the most recent one
     *    counts, along with anything after it. Anything before it is ignored for every inventory item of that product.
     * 3) An INVENTORY transaction is a baseline of a single inventory item (product + lot) at the facility. Likewise,
     *    only the most recent one counts, along with anything after it.
     * 4) DEBIT quantities are subtracted, everything else is added.
     *
     * There is one case where the replay gives a different result: it ignores a PRODUCT_INVENTORY when all of its
     * entries are for inventory items that have a more recent INVENTORY transaction, so it doesn't reset the other
     * inventory items of the product. We always apply rule 2. INVENTORY transactions are legacy data that is being
     * migrated to baselines and adjustments (see #165).
     *
     * @param facility The location to fetch stock for.
     * @param products The products to fetch stock for. If null or empty, fetches stock for all products.
     * @param at The moment in time to fetch stock for (exclusive).
     */
    List<AvailableItem> getQuantityOnHandAtDate(Location facility, Collection<Product> products, Date at) {
        if (!facility?.inventory || !at) {
            return []
        }

        List<String> productIds = products*.id?.unique()
        String query = withOptimizerSwitch("""
            ${quantityOnHandAtDateSql(productIds)}
            HAVING quantity_on_hand <> 0
        """)

        SQLQuery sqlQuery = sessionFactory.currentSession.createSQLQuery(query)
        // Flush any pending changes to these tables first so that the result includes them
        sqlQuery.addSynchronizedEntityClass(Transaction)
                .addSynchronizedEntityClass(TransactionEntry)
                .addSynchronizedEntityClass(InventoryItem)
        sqlQuery.addScalar("inventory_item_id", StandardBasicTypes.STRING)
                .addScalar("bin_location_id", StandardBasicTypes.STRING)
                .addScalar("quantity_on_hand", StandardBasicTypes.BIG_DECIMAL)
                .setString("inventoryId", facility.inventory.id)
                .setTimestamp("at", at)
                .setResultTransformer(Criteria.ALIAS_TO_ENTITY_MAP)
        if (productIds) {
            sqlQuery.setParameterList("productIds", productIds)
        }
        List<Map> results = sqlQuery.list()
        if (!results) {
            return []
        }

        // Fetch the inventory items and bins in bulk rather than one at a time
        Map<String, InventoryItem> inventoryItems = InventoryItem.getAll(
                results.collect { it.inventory_item_id }.unique()).collectEntries { [it.id, it] }
        List<String> binLocationIds = results.collect { it.bin_location_id }.findAll().unique()
        Map<String, Location> binLocations = binLocationIds
                ? Location.getAll(binLocationIds).collectEntries { [it.id, it] }
                : [:]

        return results.collect { result ->
            new AvailableItem(
                    inventoryItem: inventoryItems[result.inventory_item_id],
                    binLocation: result.bin_location_id ? binLocations[result.bin_location_id] : null,
                    quantityOnHand: result.quantity_on_hand,
            )
        }
    }

    /**
     * Counts the days that each product was out of stock at a facility, i.e. the days where its quantity on hand at
     * the end of the day, summed over every inventory item and bin, was zero or less (see defineDailyBalance).
     *
     * Only products with transactions at the facility before the end of the period are returned. A product whose first
     * transaction is during the period is only counted from that day on.
     *
     * @param facility The location to count stockouts at.
     * @param products The products to count stockouts for. If null or empty, counts them for all products.
     * @param startDate The first day of the period (from midnight).
     * @param days The number of days in the period.
     * @return the number of days that each product was out of stock, keyed on product id
     */
    Map<String, Integer> getStockoutDays(Location facility, Collection<Product> products, LocalDate startDate,
                                         int days) {
        List<String> productIds = products*.id?.unique()
        String query = """
            ${defineDailyBalance(productIds, days)}
            SELECT product_id, SUM(CASE WHEN balance <= 0 THEN days_held ELSE 0 END) AS stockout_days
            FROM daily_balance
            GROUP BY product_id
        """
        List<Map> rows = executeDailyBalanceQuery(query, facility, productIds, startDate, days,
                [stockout_days: StandardBasicTypes.INTEGER])
        return rows.collectEntries { Map row -> [row.product_id, row.stockout_days] }
    }

    /**
     * Same as getStockoutDays, for a single product. It has its own name rather than overloading getStockoutDays, so
     * that a null products argument still means all products rather than being an ambiguous call.
     *
     * @return the number of days that the product was out of stock, or 0 if it has no transactions at the facility
     */
    Integer getStockoutDaysForProduct(Location facility, Product product, LocalDate startDate, int days) {
        return getStockoutDays(facility, [product], startDate, days)[product.id] ?: 0
    }

    /**
     * Finds the day that each product that is out of stock at the end of the period (quantity on hand, summed over
     * every inventory item and bin, of zero or less) ran out, i.e. the first day of its current stockout (see
     * defineDailyBalance).
     *
     * We only look as far back as the start of the period, so when a product was already out of stock at the start of
     * the period (or ran out on its first day), the stockout started on or before that day: onOrBefore is true and
     * since is the start of the period.
     *
     * @param facility The location to look for stockouts at.
     * @param products The products to look for stockouts of. If null or empty, looks at all products.
     * @param startDate The first day of the period (from midnight).
     * @param days The number of days in the period. Include today to take today's transactions into account.
     * @return [since: LocalDate, onOrBefore: boolean, neverInStockDuringPeriod: boolean] for each product that is out
     *         of stock at the end of the period, keyed on product id. neverInStockDuringPeriod is true when the product
     *         wasn't in stock at the end of any day of the period (it may have been in stock before the period).
     *         Products that are in stock, or have no transactions, are left out.
     */
    Map<String, Map> getOutOfStockSince(Location facility, Collection<Product> products, LocalDate startDate,
                                        int days) {
        List<String> productIds = products*.id?.unique()
        String query = """
            ${defineDailyBalance(productIds, days)},
            last_in_stock AS (
                SELECT d.*,
                       MAX(CASE WHEN balance > 0 THEN day_index END) OVER (PARTITION BY product_id) AS last_in_stock_day
                FROM daily_balance d
            )
            -- Every day with transactions after the last one that ended in stock ended out of stock, so the first of
            -- them is when the current stockout started. No rows means the product is in stock.
            SELECT product_id, MIN(day_index) AS since_day_index, MAX(last_in_stock_day) AS last_in_stock_day
            FROM last_in_stock
            WHERE day_index > COALESCE(last_in_stock_day, -1)
            GROUP BY product_id
        """
        List<Map> rows = executeDailyBalanceQuery(query, facility, productIds, startDate, days,
                [since_day_index: StandardBasicTypes.INTEGER, last_in_stock_day: StandardBasicTypes.INTEGER])
        return rows.collectEntries { Map row ->
            int sinceDayIndex = row.since_day_index as int
            [row.product_id, [
                    since: startDate.plusDays(sinceDayIndex),
                    onOrBefore: sinceDayIndex == 0,
                    neverInStockDuringPeriod: row.last_in_stock_day == null,
            ]]
        }
    }

    /**
     * Same as getOutOfStockSince, for a single product (see getStockoutDaysForProduct for why it has its own name).
     *
     * @return the product's current stockout, or null if it is in stock or has no transactions at the facility
     */
    Map getOutOfStockSinceForProduct(Location facility, Product product, LocalDate startDate, int days) {
        return getOutOfStockSince(facility, [product], startDate, days)[product.id]
    }

    /**
     * @return the day of the first transaction of the product at the facility, or null if it has none
     */
    LocalDate getFirstTransactionDate(Location facility, Product product) {
        if (!facility?.inventory || !product) {
            return null
        }
        Date firstTransactionDate = sessionFactory.currentSession.createSQLQuery("""
                SELECT MIN(t.transaction_date) AS first_transaction_date
                FROM inventory_item ii
                JOIN transaction_entry te ON te.inventory_item_id = ii.id
                JOIN transaction t ON t.id = te.transaction_id
                WHERE ii.product_id = :productId
                AND t.inventory_id = :inventoryId
            """)
                .addScalar("first_transaction_date", StandardBasicTypes.TIMESTAMP)
                .setString("productId", product.id)
                .setString("inventoryId", facility.inventory.id)
                .uniqueResult() as Date
        return firstTransactionDate ? LocalDateParser.asLocalDate(firstTransactionDate, ZoneId.systemDefault()) : null
    }

    /**
     * SPIKE (OBPIH-7375): the stock of a product at a facility after each transaction in a period, for the stockout
     * history tab. The first event (transactionId null) is the stock at the start of the period.
     *
     * @return [dayIndex, transactionId, quantityChange, balance] for each transaction, in order. Empty if the product
     *         has no transactions at the facility before the end of the period.
     */
    List<Map> getStockEvents(Location facility, Product product, LocalDate startDate, int days) {
        List<String> productIds = [product.id]
        String query = """
            ${defineDailyBalance(productIds, days)}
            SELECT product_id, day_index, event_key, quantity_change, balance
            FROM product_balances
            ORDER BY event_key
        """
        List<Map> rows = executeDailyBalanceQuery(query, facility, productIds, startDate, days,
                [day_index: StandardBasicTypes.INTEGER, event_key: StandardBasicTypes.STRING,
                 quantity_change: StandardBasicTypes.INTEGER, balance: StandardBasicTypes.INTEGER])
        return rows.collect { Map row ->
            [
                    dayIndex: row.day_index,
                    // The event key is the 40 character sort key, a 0 or 1, then the transaction id
                    transactionId: row.event_key ? row.event_key.substring(41) : null,
                    quantityChange: row.quantity_change,
                    balance: row.balance,
            ]
        }
    }

    /**
     * Executes a query that starts with defineDailyBalance, binding the parameters that it takes.
     *
     * @param query The query, starting with defineDailyBalance(productIds, days). It must return product_id.
     * @param scalars The other columns that the query returns, and their types.
     * @return a map for each row, or nothing if the facility has no inventory or the period is empty
     */
    private List<Map> executeDailyBalanceQuery(String query, Location facility, List<String> productIds,
                                               LocalDate startDate, int days, Map<String, Type> scalars) {
        if (!facility?.inventory || !startDate || days <= 0) {
            return []
        }

        // Midnight in the server's timezone, which is how transaction dates are stored
        Date start = JavaUtilDateParser.asDate(startDate)
        Date end = JavaUtilDateParser.asDate(startDate.plusDays(days))

        SQLQuery sqlQuery = sessionFactory.currentSession.createSQLQuery(withOptimizerSwitch(query))
        sqlQuery.addSynchronizedEntityClass(Transaction)
                .addSynchronizedEntityClass(TransactionEntry)
                .addSynchronizedEntityClass(InventoryItem)
        sqlQuery.addScalar("product_id", StandardBasicTypes.STRING)
        scalars.each { String column, Type type -> sqlQuery.addScalar(column, type) }
        sqlQuery.setString("inventoryId", facility.inventory.id)
                .setTimestamp("at", start)
                .setTimestamp("start", start)
                .setTimestamp("end", end)
                .setResultTransformer(Criteria.ALIAS_TO_ENTITY_MAP)
        if (productIds) {
            sqlQuery.setParameterList("productIds", productIds)
        }
        return sqlQuery.list()
    }

    /**
     * Defines daily_balance for the query that follows, as a WITH clause to put at the start of it: the quantity on
     * hand of each product (summed over every inventory item and bin) at the end of each day of a period that had
     * transactions (day_index, counting from 0), and the number of days that it held for (days_held), until the next
     * day with transactions or the end of the period. The stock doesn't change on the days in between. Run the query
     * with executeDailyBalanceQuery, which binds the :inventoryId, :at and :start (both the start of the period), :end
     * and (if productIds are given) :productIds parameters.
     *
     * Rather than calculating the stock on each day, it calculates the stock at the start of the period (the same as
     * getQuantityOnHandAtDate), then replays the transactions in the period with window functions. It follows the same
     * rules as getQuantityOnHandAtDate:
     * - A PRODUCT_INVENTORY transaction resets the stock of the product to the quantities in the transaction (and
     *   every inventory item that is not in it to zero). The stock at the start of the period is treated as one.
     * - An INVENTORY transaction resets the stock of each of its inventory items to the quantity in the transaction,
     *   so the stock of the product changes by the difference.
     * - On a tie, baselines come first, then other transactions, each in order of id.
     *
     * Only products with transactions at the facility before the end of the period have rows. A product whose first
     * transaction is during the period has no rows before that day.
     */
    private static String defineDailyBalance(List<String> productIds, int days) {
        return """
            WITH opening AS (
                -- The stock of each inventory item at the start of the period, including items that have none
                SELECT ii.product_id, q.inventory_item_id, SUM(q.quantity_on_hand) AS quantity
                FROM (${quantityOnHandAtDateSql(productIds)}) q
                JOIN inventory_item ii ON ii.id = q.inventory_item_id
                GROUP BY ii.product_id, q.inventory_item_id
            ),
            item_events AS (
                -- The stock at the start of the period, as a baseline that comes before every transaction
                SELECT product_id, inventory_item_id, 'PRODUCT_INVENTORY' AS transaction_code, '' AS event_key,
                       0 AS day_index, quantity
                FROM opening
                UNION ALL
                -- The net quantity of each transaction in the period per inventory item (summed over bins)
                SELECT ii.product_id, te.inventory_item_id, tt.transaction_code,
                       CONCAT(${TRANSACTION_SORT_KEY},
                              CASE WHEN tt.transaction_code IN ('PRODUCT_INVENTORY', 'INVENTORY') THEN '0' ELSE '1' END,
                              t.id) AS event_key,
                       TIMESTAMPDIFF(DAY, :start, t.transaction_date) AS day_index,
                       SUM(CASE tt.transaction_code WHEN 'DEBIT' THEN -te.quantity ELSE te.quantity END) AS quantity
                ${fromTransactionEntries(productIds)}
                WHERE t.inventory_id = :inventoryId
                AND t.transaction_date >= :start
                AND t.transaction_date < :end
                ${productIds ? 'AND ii.product_id IN (:productIds)' : ''}
                GROUP BY ii.product_id, te.inventory_item_id, tt.transaction_code, t.id, t.transaction_date,
                         t.date_created
            ),
            epochs AS (
                -- Number the baselines so that each one starts a new running total. A product baseline resets
                -- every inventory item of the product, an INVENTORY transaction resets only its own items.
                SELECT e.*,
                       SUM(transaction_code = 'PRODUCT_INVENTORY')
                           OVER (PARTITION BY product_id ORDER BY event_key) AS product_epoch,
                       SUM(transaction_code = 'INVENTORY')
                           OVER (PARTITION BY inventory_item_id ORDER BY event_key) AS item_epoch
                FROM item_events e
            ),
            item_balances AS (
                SELECT e.*,
                       SUM(quantity) OVER (PARTITION BY inventory_item_id, product_epoch, item_epoch
                                           ORDER BY event_key) AS item_balance
                FROM epochs e
            ),
            item_changes AS (
                -- An INVENTORY transaction changes the stock of the product by the difference between the counted
                -- quantity and the stock of the item just before it (zero if the item had none since the last
                -- product baseline). Everything else changes it by its quantity.
                SELECT b.*,
                       CASE WHEN transaction_code = 'INVENTORY'
                            THEN item_balance - COALESCE(LAG(item_balance) OVER (
                                     PARTITION BY inventory_item_id, product_epoch ORDER BY event_key), 0)
                            ELSE quantity END AS quantity_change
                FROM item_balances b
            ),
            product_events AS (
                SELECT product_id, event_key, day_index, MAX(product_epoch) AS product_epoch,
                       SUM(quantity_change) AS quantity_change
                FROM item_changes
                GROUP BY product_id, event_key, day_index
            ),
            product_balances AS (
                SELECT p.*,
                       SUM(quantity_change) OVER (PARTITION BY product_id, product_epoch ORDER BY event_key) AS balance,
                       ROW_NUMBER() OVER (PARTITION BY product_id, day_index ORDER BY event_key DESC) AS last_of_day
                FROM product_events p
            ),
            daily_balance AS (
                -- The stock at the end of each day with transactions, and the number of days until the next one
                SELECT product_id, day_index, balance,
                       -- MariaDB's LEAD has no default argument
                       COALESCE(LEAD(day_index) OVER (PARTITION BY product_id ORDER BY day_index), ${days}) - day_index
                           AS days_held
                FROM product_balances
                WHERE last_of_day = 1
            )
        """
    }

    /**
     * The FROM clause that joins transaction entries to their transactions, inventory items and transaction types.
     *
     * For a few products (e.g. the transaction report's details dialog), start from their inventory items. Left to
     * itself, the optimizer starts from the transaction types and reads every transaction of each type at every
     * facility, which takes as long for one product as for the whole facility (~4s at a large facility, vs 0.2s).
     * For many products that's the better plan: starting from the products got slower than it past ~1000 of them.
     */
    private static String fromTransactionEntries(List<String> productIds) {
        return (productIds && productIds.size() <= PRODUCT_FIRST_JOIN_LIMIT) ? """
            FROM inventory_item ii
            STRAIGHT_JOIN transaction_entry te ON te.inventory_item_id = ii.id
            STRAIGHT_JOIN transaction t ON t.id = te.transaction_id
            STRAIGHT_JOIN transaction_type tt ON tt.id = t.transaction_type_id
        """ : """
            FROM transaction t
            JOIN transaction_entry te ON te.transaction_id = t.id
            JOIN inventory_item ii ON ii.id = te.inventory_item_id
            JOIN transaction_type tt ON tt.id = t.transaction_type_id
        """
    }

    /**
     * The query behind getQuantityOnHandAtDate (see its rules), with the :inventoryId, :at and (if productIds are
     * given) :productIds parameters. Returns inventory_item_id, bin_location_id and quantity_on_hand, including the
     * items where quantity on hand is zero.
     */
    private static String quantityOnHandAtDateSql(List<String> productIds) {
        // The transaction entries (of the given products) that happened at the facility before the given date
        String entriesBeforeDate = """
            ${fromTransactionEntries(productIds)}
            WHERE t.inventory_id = :inventoryId
            AND t.transaction_date < :at
            ${productIds ? 'AND ii.product_id IN (:productIds)' : ''}
        """

        return """
            SELECT e.inventory_item_id AS inventory_item_id,
                   e.bin_location_id AS bin_location_id,
                   SUM(CASE e.transaction_code WHEN 'DEBIT' THEN -e.quantity ELSE e.quantity END) AS quantity_on_hand
            FROM (
                SELECT te.inventory_item_id, te.bin_location_id, te.quantity, ii.product_id,
                       t.id AS transaction_id, tt.transaction_code, ${TRANSACTION_SORT_KEY} AS sort_key
                ${entriesBeforeDate}
            ) e
            LEFT JOIN (
                SELECT ii.product_id, MAX(CONCAT(${TRANSACTION_SORT_KEY}, t.id)) AS baseline
                ${entriesBeforeDate}
                AND tt.transaction_code = 'PRODUCT_INVENTORY'
                GROUP BY ii.product_id
            ) product_baseline ON product_baseline.product_id = e.product_id
            LEFT JOIN (
                SELECT te.inventory_item_id, MAX(CONCAT(${TRANSACTION_SORT_KEY}, t.id)) AS baseline
                ${entriesBeforeDate}
                AND tt.transaction_code = 'INVENTORY'
                GROUP BY te.inventory_item_id
            ) item_baseline ON item_baseline.inventory_item_id = e.inventory_item_id
            WHERE (product_baseline.baseline IS NULL
                OR e.sort_key > LEFT(product_baseline.baseline, 40)
                OR e.transaction_id = SUBSTRING(product_baseline.baseline, 41)
                OR (e.sort_key = LEFT(product_baseline.baseline, 40) AND e.transaction_code IN ('CREDIT', 'DEBIT')))
            AND (item_baseline.baseline IS NULL
                OR e.sort_key > LEFT(item_baseline.baseline, 40)
                OR e.transaction_id = SUBSTRING(item_baseline.baseline, 41)
                OR (e.sort_key = LEFT(item_baseline.baseline, 40) AND e.transaction_code IN ('CREDIT', 'DEBIT')))
            GROUP BY e.inventory_item_id, e.bin_location_id
        """
    }

    /**
     * MariaDB's split_materialized optimization turns the baseline subqueries of quantityOnHandAtDateSql into LATERAL
     * DERIVED tables that get re-executed for every transaction entry, which takes the query from seconds to many
     * minutes. SET STATEMENT only applies to this one query. MySQL doesn't have this optimization (or this syntax).
     */
    private String withOptimizerSwitch(String query) {
        return isMariaDb() ? "SET STATEMENT optimizer_switch='split_materialized=off' FOR ${query}" : query
    }

    private Boolean mariaDb

    private boolean isMariaDb() {
        if (mariaDb == null) {
            mariaDb = sessionFactory.currentSession.doReturningWork({ connection ->
                connection.metaData.databaseProductVersion?.toLowerCase()?.contains("mariadb")
            } as ReturningWork<Boolean>) ?: false
        }
        return mariaDb
    }

    List getAvailableItems(Location location, List<String> productsIds, boolean excludeNegativeQuantity = false, boolean excludeZeroQuantity = false) {
        log.info("getQuantityOnHandByBinLocation: location=${location} product=${productsIds}")

        if (!location) {
            return []
        }

        String quantityCondition = ((excludeNegativeQuantity && excludeZeroQuantity) || excludeZeroQuantity) ? "and pa.quantityOnHand <> 0"
                : (excludeNegativeQuantity) ? "and pa.quantityOnHand > 0" : ""

        String sql = """
                SELECT
                    ii,
                    pa.binLocation,
                    pa.quantityOnHand,
                    pa.quantityAvailableToPromise
                FROM
                    ProductAvailability pa
                    LEFT OUTER JOIN pa.inventoryItem ii
                    LEFT OUTER JOIN pa.binLocation bl
                WHERE
                    pa.location = :location
                    ${quantityCondition}
                    ${productsIds ? "AND pa.product.id IN (:products)" : ""}
        """
        def results = ProductAvailability.executeQuery(sql, GormUtil.sanitizeExecuteQueryArgs(sql, [
                location: location,
                products: productsIds,
        ]))

        List<AvailableItem> data = results.collect {
            InventoryItem inventoryItem = it[0]
            Location binLocation = it[1]
            Integer quantityOnHand = it[2]
            Integer quantityAvailableToPromise = it[3]

            return new AvailableItem(
                    inventoryItem     : inventoryItem,
                    binLocation       : binLocation,
                    quantityOnHand    : quantityOnHand,
                    quantityAvailable : quantityAvailableToPromise
            )
        }
        return data
    }

    Map<InventoryItem, Integer> getQuantityOnHandByInventoryItem(Location location, List<InventoryItem> inventoryItems = []) {
        if (!location) {
            return [:]
        }
        List results = ProductAvailability.createCriteria().list {
            projections {
                resultTransformer(CriteriaSpecification.ALIAS_TO_ENTITY_MAP)
                groupProperty("inventoryItem", "inventoryItem")
                sum("quantityOnHand", "quantityOnHand")
            }
            eq("location", location)
            if (inventoryItems) {
                'in'("inventoryItem.id", inventoryItems.id)
            }
        }
        return results.inject([:]) { map, it -> map << [(it.inventoryItem): it.quantityOnHand] }
    }

    List<AvailableItem> getAvailableBinLocations(Location location, String productId) {
        return getAvailableBinLocations(location, [productId])
    }

    List<AvailableItem> getAllAvailableBinLocations(Location location, String productId) {
        return getAllAvailableBinLocations(location, [productId])
    }

    List<AvailableItem> getAvailableBinLocations(Location location, List<String> productsIds) {
        List<AvailableItem> availableItems = getAvailableItems(location, productsIds, true)

        availableItems = sortAvailableItems(availableItems)

        return availableItems
    }

    // Include also bin locations with negative qty (needed for edit page items)
    List<AvailableItem> getAllAvailableBinLocations(Location location, List products) {
        List<AvailableItem> availableBinLocations = getAvailableItems(location, products)

        return availableBinLocations
    }

    AvailableItem getAvailableItemWithDefaultLots(Location origin, String productCode) {
        Product product = Product.findByProductCode(productCode)
        List<AvailableItem> availableItems = getAvailableBinLocations(origin, product?.id)

        List<AvailableItem> itemsWithDefaultLot = availableItems.findAll {
            !it?.inventoryItem?.lotNumber // Null or empty lot number
        }
        // only infer if there is one possible value
        if (itemsWithDefaultLot.size() == 1) {
            return itemsWithDefaultLot.first()
        }
        return null
    }

    AvailableItem getAvailableItemByBinLocation(Location origin, String productCode, String binLocationName) {
        Product product = Product.findByProductCode(productCode)
        List<AvailableItem> availableItems = getAvailableBinLocations(origin, product?.id)

        // this also includes looking for default binLocation which is represented as a null value
        List<AvailableItem> availableItemsByBinLocation = availableItems.findAll {
            it?.binLocation?.name == binLocationName
        }

        // only infer if there is one possible value
        if (availableItemsByBinLocation.size() == 1) {
            return availableItemsByBinLocation.first()
        }

        return null
    }

    AvailableItem getAvailableItemByLotNumber(Location origin, String productCode, String lotNumber) {
        Product product = Product.findByProductCode(productCode)
        List<AvailableItem> availableItems = getAvailableBinLocations(origin, product?.id)

        // if bin location is not provided and lot is provided
        // then look for it in available stock
        List<AvailableItem> availableItemsWithProvidedLotNumber = availableItems.findAll {
            it?.inventoryItem?.lotNumber == lotNumber
        }
        if (availableItemsWithProvidedLotNumber.size() == 1) {
            return availableItemsWithProvidedLotNumber.first()
        }

        return null
    }

    Location getAvailableBinLocationByName(Location origin, String productCode, String binLocationName) {
        Product product = Product.findByProductCode(productCode)
        List<AvailableItem> availableItems = getAvailableBinLocations(origin, product?.id)

        AvailableItem availableItemByBinLocation = availableItems.find {
            it?.binLocation?.name == binLocationName
        }

        if (availableItemByBinLocation) {
            return availableItemByBinLocation?.binLocation
        }

        return null
    }

    /**
     * Sorting used by first expiry, first out algorithm
     */
    List<AvailableItem> sortAvailableItems(List<AvailableItem> availableItems) {
        // Sort bins  by available quantity
        availableItems = availableItems.sort { a, b ->
            a?.quantityAvailable <=> b?.quantityAvailable
        }

        // Sort empty expiration dates last
        availableItems = availableItems.sort { a, b ->
            !a?.inventoryItem?.expirationDate ?
                    !b?.inventoryItem?.expirationDate ? 0 : 1 :
                    !b?.inventoryItem?.expirationDate ? -1 :
                            a?.inventoryItem?.expirationDate <=> b?.inventoryItem?.expirationDate
        }

        // Move items with zero available quantity to the end
        availableItems = availableItems.sort { a, b ->
            (a?.quantityAvailable <= 0) <=> (b?.quantityAvailable <= 0)
        }

        return availableItems
    }

    private static List collectQuantityOnHandByBinLocation(List<ProductAvailability> productAvailabilities) {

        def getStatus = { quantity -> quantity > 0 ? "inStock" : "outOfStock" }

        def data = productAvailabilities.collect {
            Product product = it[0]
            InventoryItem inventoryItem = it[1]
            Location bin = it[2]
            BigDecimal quantity = it[3]?:0.0
            BigDecimal quantityAvailableToPromise = it[4]?:0.0
            BigDecimal unitCost = product.pricePerUnit?:0.0
            BigDecimal totalValue = quantity * unitCost

            [
                    status                      : getStatus(quantity),
                    product                     : product,
                    inventoryItem               : inventoryItem,
                    binLocation                 : bin,
                    quantity                    : quantity,
                    quantityAvailableToPromise  : quantityAvailableToPromise,
                    unitCost                    : unitCost,
                    totalValue                  : totalValue
            ]
        }
        return data
    }

    void updateProductAvailability(InventoryItem inventoryItem) {
        // OBPIH-7506: Only use the default lot if the lot number is null because we have valid inventory items in our
        //             system with blank string lot numbers (ie " "). Until we can fix our importers and migrate our
        //             data to not allow blank lots, we have to continue to allow both null and " " lots to coexist.
        String lotNumber = inventoryItem.lotNumber == null ? Constants.DEFAULT_LOT_NUMBER : inventoryItem.lotNumber

        def results = ProductAvailability.executeUpdate(
                "update ProductAvailability a " +
                        "set a.lotNumber=:lotNumber " +
                        "where a.inventoryItem.id = :inventoryItemId " +
                        "and a.lotNumber != :lotNumber",
                [
                        inventoryItemId: inventoryItem.id,
                        lotNumber      : lotNumber
                ]
        )
        log.info "Updated ${results} product availability records for inventory item with lot number [${lotNumber}]"
    }

    void updateProductAvailability(Location location) {
        def isBinLocation = location?.isInternalLocation()
        if (isBinLocation) {
            def results = ProductAvailability.executeUpdate(
                    "update ProductAvailability a " +
                            "set a.binLocationName = :binLocationName " +
                            "where a.binLocation.id = :binLocationId " +
                            "and a.binLocationName != :binLocationName",
                    [
                            binLocationId  : location.id,
                            binLocationName: location.name?:Constants.DEFAULT_BIN_LOCATION_NAME
                    ]
            )
            log.info "Updated ${results} product availability records for bin location ${location?.name?:Constants.DEFAULT_BIN_LOCATION_NAME}"
        }
    }

    void updateProductAvailability(Product product) {
        if (!product?.id || !product?.productCode) {
            return
        }
        def results = ProductAvailability.executeUpdate(
                "update ProductAvailability a " +
                        "set a.productCode = :productCode " +
                        "where a.product.id = :productId " +
                        "and a.productCode != :productCode",
                [
                        productId  : product.id,
                        productCode: product.productCode
                ]
        )
        log.info "Updated ${results} product availability records for product ${product.productCode}"
    }


    /**
     *
     * @param commandInstance
     * @return
     */
    List searchProducts(InventoryCommand command) {
        def categories = inventoryService.getExplodedCategories([command.category])
        List searchTerms = (command?.searchTerms ? Arrays.asList(command?.searchTerms?.split(" ")) : null)

        // Only search if there are search terms otherwise the list of product IDs includes all products
        def innerProductIds = searchTerms ?
                productService.searchProducts(searchTerms.toArray(), [])?.collect { it.id } : []

        // Retrieve all product types with SEARCHABLE and SEARCHABLE_NO_STOCK activity codes
        String productTypeQuery = "select pt from ProductType pt left join pt.supportedActivities sa where sa=:productActivityCode"
        def searchableProductTypes = ProductType.executeQuery(productTypeQuery, [productActivityCode: ProductActivityCode.SEARCHABLE])
        def searchableNoStockProductTypes = ProductType.executeQuery(productTypeQuery, [productActivityCode: ProductActivityCode.SEARCHABLE_NO_STOCK])

        // Detached criteria used as a subquery to get aggregated quantity on hand value for a product location pair
        DetachedCriteria aggregatedQuantityQuery = DetachedCriteria.forClass(ProductAvailability, 'pa').with {
            setProjection Projections.sum('pa.quantityOnHand')
            add(Restrictions.eqProperty('pa.product.id', 'this.id'))
            add(Restrictions.eq('pa.location.id', command.location.id))
        }

        PagedResultList products = Product.createCriteria().list([max: command.maxResults, offset: command.offset]) {
            eq("active", true)

            // Restrict products by selected product types
            if (command.productTypes) {
                'in'("productType", command.productTypes)
                if (!command.showOutOfStockProducts) {
                    // Read: 0 is less than result from subquery
                    add Subqueries.lt(0L, aggregatedQuantityQuery)
                }
            }
            // Or apply default product type restrictions:
            // return products with product type with activity searchable no stock OR (searchable AND qoh > 0)
            else {
                if (!command.showOutOfStockProducts) {

                    // SUM(product availability.quantity_on_hand) > 0
                    def quantityGreaterThanZero = Subqueries.lt(0L, aggregatedQuantityQuery)
                    // productType in (:searchableProductTypes)
                    def inSearchableProductTypes = Restrictions.in("productType", searchableProductTypes)
                    // productType in (:searchableNoStockProductTypes)
                    def inSearchableNoStockProductTypes = Restrictions.in("productType", searchableNoStockProductTypes)

                    // Create a disjunction with none, one or both of the searchable product type restrictions
                    def disjunction = Restrictions.disjunction()

                    if (searchableNoStockProductTypes)
                        disjunction.add(inSearchableNoStockProductTypes)

                    if (searchableProductTypes)
                        disjunction.add(Restrictions.conjunction().add(quantityGreaterThanZero).add(inSearchableProductTypes))

                    add(disjunction)
                }
            }

            // Restrict products by selected categories
            if (categories) {
                'in'("category", categories)
            }

            // Restrict products by selected tags
            if (command.tags) {
                tags {
                    'in'("id", command.tags*.id)
                }
            }

            // Restrict products by selected catalogs
            if (command.catalogs) {
                productCatalogItems {
                    productCatalog {
                        'in'("id", command.catalogs*.id)
                    }
                }
            }

            // This is pretty inefficient if the previous query does not narrow the results
            // if the inner products list is empty, but there are search terms then return empty results
            if (innerProductIds || searchTerms) {
                'in'("id", innerProductIds ?: [null])
            }
            order("productCode")
        }

        def quantityMap = products ? getQuantityOnHandByProduct(command.location, products) : [:]
        Map<String, Integer> quantityAvailableMap = products ? getQuantityAvailableToPromiseByProduct(command.location, products) : [:]
        def items = products.collect { Product product ->
            [
                id   : product.id,
                product: product,
                quantityOnHand: quantityMap[product] ?: 0,
                quantityAvailable: quantityAvailableMap[product.id] ?: 0
            ]
        }

        return new PaginatedList(items, products.totalCount)
    }

    List<ProductAvailability> getStockTransferCandidates(Location location, Boolean showExpiredItemsOnly = false) {
        return ProductAvailability.createCriteria().list {
            setResultTransformer(Criteria.DISTINCT_ROOT_ENTITY)
            createAlias("inventoryItem", "ii", JoinType.INNER_JOIN)
            createAlias("product", "p", JoinType.INNER_JOIN)
            createAlias("p.synonyms", "syn", JoinType.LEFT_OUTER_JOIN)
            createAlias("binLocation", "bl", JoinType.LEFT_OUTER_JOIN)
            eq("location", location)
            gt("quantityOnHand", 0)

            if (showExpiredItemsOnly) {
                lt('ii.expirationDate', new Date())
            }
        }
    }

    List<ProductAvailability> getStockTransferCandidates(Location location, Map params, Boolean showExpiredItemsOnly = false) {
        if (!params) {
            return getStockTransferCandidates(location, showExpiredItemsOnly)
        }

        Location bin = params.binLocationId ? Location.get(params.binLocationId) : null
        Product product = params.productId ? Product.get(params.productId) : null
        def dateFormat = new SimpleDateFormat("MM/dd/yyyy")
        Date expirationDate = params.expirationDate ? dateFormat.parse(params.expirationDate) : null
        return ProductAvailability.createCriteria().list {
            setResultTransformer(Criteria.DISTINCT_ROOT_ENTITY)
            createAlias("inventoryItem", "ii", JoinType.INNER_JOIN)
            createAlias("product", "p", JoinType.INNER_JOIN)
            createAlias("p.synonyms", "syn", JoinType.LEFT_OUTER_JOIN)
            createAlias("binLocation", "bl", JoinType.LEFT_OUTER_JOIN)
            eq("location", location)
            or {
                if (product) {
                    eq("product", product)
                }
                if (bin) {
                    eq("binLocation", bin)
                }
                if (params.lotNumber) {
                    ilike("lotNumber", "%${params.lotNumber}%")
                }
                if (expirationDate) {
                    eq("ii.expirationDate", expirationDate)
                }
            }
            gt("quantityOnHand", 0)
        }
    }

    /**
     * Fetches the quantity available to promise (QATP) for the given item in the given bin. QATP can become negative
     * if quantity on hand (QoH) is lowered (via a record stock for example) to be less than the quantity allocated
     * across all pending outbounds for the item + bin.
     */
    Integer getQuantityAvailableToPromise(Location location, Location binLocation, InventoryItem inventoryItem) {
         return ProductAvailability.createCriteria().get {
            projections {
                sum("quantityAvailableToPromise")
            }

            eq("location", location)
            eq("inventoryItem", inventoryItem)
            if (binLocation) {
                eq("binLocation", binLocation)
            } else {
                isNull("binLocation")
            }
        } as Integer
    }

    def getQuantityAvailableToPromiseByProductNotInBin(Location location, Location binLocation, Product product) {
        def quantityAvailableToPromiseByProductNotInBin = ProductAvailability.createCriteria().get {
            projections {
                sum("quantityAvailableToPromise")
            }

            eq("location", location)
            eq("product", product)
            if (binLocation) {
                or {
                    ne("binLocation", binLocation)
                    isNull("binLocation")
                }
            } else {
                isNotNull("binLocation")
            }
        }

        return quantityAvailableToPromiseByProductNotInBin ?: 0
    }

    Integer getQuantityAvailableToPromiseForProductInBin(Location origin, Location binLocation, InventoryItem inventoryItem) {
        return ProductAvailability.createCriteria().get {
            projections {
                property("quantityAvailableToPromise")
            }
            eq("inventoryItem", inventoryItem)
            eq("location", origin)
            if (binLocation) {
                eq("binLocation", binLocation)
            } else {
                isNull("binLocation")
            }
        }
    }

    /**
     * Used for product merge feature (when primary product *had not*
     * the same lot as obsolete product). Change product to primary for rows
     * with given inventory item
     * */
    void updateProductAvailabilityOnMergeProduct(InventoryItem obsoleteInventoryItem, Product primaryProduct, Product obsoleteProduct) {
        if (!obsoleteProduct?.id || !primaryProduct?.id || !obsoleteInventoryItem?.id) {
            return
        }

        // First update records that won't violate product_availability_uniq_idx (location_id, product_code, lot_number, bin_location_name)
        String updateStatement = """
            UPDATE IGNORE product_availability
            SET product_code = '${primaryProduct.productCode}', 
                product_id = '${primaryProduct.id}' 
            WHERE inventory_item_id = '${obsoleteInventoryItem.id}';
        """
        dataService.executeStatement(updateStatement)
        log.info "Updated product availabilities for product: ${primaryProduct?.productCode} and " +
            "inventory item: ${obsoleteInventoryItem?.id}"

        // Cupy/sum all the remaining availabilities that violated product_availability_uniq_idx
        processIgnoredProductAvailabilitiesOnProductMerge(primaryProduct, obsoleteInventoryItem, null)
    }

    /**
     * Used for product merge feature (when primary product *had* the same lot as obsolete)
     * Change product and inventory to primary for rows with given obsolete inventory item
     * */
    void updateProductAvailabilityOnMergeProduct(InventoryItem primaryInventoryItem, InventoryItem obsoleteInventoryItem, Product primaryProduct, Product obsoleteProduct) {
        if (!primaryProduct?.id || !primaryInventoryItem?.id || !obsoleteInventoryItem?.id) {
            return
        }

        // First update records that won't violate product_availability_uniq_idx (location_id, product_code, lot_number, bin_location_name)
        String updateStatement = """
            UPDATE IGNORE product_availability
            SET product_code = '${primaryProduct.productCode}', 
                product_id = '${primaryProduct.id}', 
                inventory_item_id = '${primaryInventoryItem.id}', 
                lot_number = '${primaryInventoryItem.lotNumber ?: 'DEFAULT'}' 
            WHERE inventory_item_id = '${obsoleteInventoryItem.id}';
        """
        dataService.executeStatement(updateStatement)
        log.info "Updated product availabilities for product: ${primaryProduct?.productCode} and " +
            "inventory item: ${primaryInventoryItem?.id} with obsolete inventory item: ${obsoleteInventoryItem.id}"

        // Cupy/sum all the remaining availabilities that violated product_availability_uniq_idx
        processIgnoredProductAvailabilitiesOnProductMerge(primaryProduct, obsoleteInventoryItem, primaryInventoryItem)
    }

    /**
     * Used for product merge feature when initial update of product and inventory item was ignored due to the
     * unique product_availability_uniq_idx violation.
     * */
    void processIgnoredProductAvailabilitiesOnProductMerge(Product primaryProduct, InventoryItem obsoleteInventoryItem, InventoryItem primaryInventoryItem) {
        // Get all remaining obsolete product availabilities with obsolete inventory item
        List<ProductAvailability> remainingProductAvailabilities = ProductAvailability.findAllByInventoryItem(obsoleteInventoryItem)
        remainingProductAvailabilities?.each { ProductAvailability remainingProductAvailability ->
            // Check if product availabilities are already existing for a product_availability_uniq_idx
            ProductAvailability existingProductAvailability = ProductAvailability.createCriteria().get {
                eq("location", remainingProductAvailability.location)
                eq("productCode", primaryProduct.productCode)
                eq("lotNumber", remainingProductAvailability.lotNumber?.trim() ?: 'DEFAULT')
                eq("binLocationName", remainingProductAvailability.binLocationName)
            }

            // If exists and it is not just updated availability in the UPDATE query, then add quantities from obsolete PA to the new main one
            if (existingProductAvailability && existingProductAvailability.id != remainingProductAvailability.id) {
                existingProductAvailability.quantityOnHand += remainingProductAvailability.quantityOnHand
                existingProductAvailability.quantityAllocated += remainingProductAvailability.quantityAllocated
                existingProductAvailability.quantityNotPicked += remainingProductAvailability.quantityNotPicked
                existingProductAvailability.quantityOnHold += remainingProductAvailability.quantityOnHold
                existingProductAvailability.quantityAvailableToPromise += remainingProductAvailability.quantityAvailableToPromise
                existingProductAvailability.save(flush: true)

                remainingProductAvailability.quantityOnHand = 0
                remainingProductAvailability.quantityAllocated = 0
                remainingProductAvailability.quantityNotPicked = 0
                remainingProductAvailability.quantityOnHold = 0
                remainingProductAvailability.quantityAvailableToPromise = 0
                remainingProductAvailability.save(flush: true)

                return
            }

            // Otherwise swap product (and inventory item) on the remaining obsolete PA with primary ones
            remainingProductAvailability.product = primaryProduct
            remainingProductAvailability.productCode = primaryProduct.productCode
            if (primaryInventoryItem) {
                remainingProductAvailability.inventoryItem = primaryInventoryItem
                remainingProductAvailability.lotNumber = primaryInventoryItem.lotNumber ?: 'DEFAULT'
            }
            remainingProductAvailability.save(flush: true)
        }
    }

    /**
     * Fetch the list of locations that have some quantity on hand for the given product and that
     * support the given activity code.
     */
    List<Location> getActiveLocationsWithProductInStockAndActivityCode(Product product, ActivityCode activityCode) {
        List<Location> activeLocationsWithProductInStock = ProductAvailability.createCriteria().list {
            projections {
                groupProperty("location")
            }
            eq("product", product)
            gt("quantityOnHand", 0)  // Negative QoH doesn't count as having stock
            location {
                eq("active", true)
            }
        } as List<Location>
        return activeLocationsWithProductInStock.findAll { it.supports(activityCode) }
    }
}
