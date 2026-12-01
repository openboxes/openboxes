/**
 * Copyright (c) 2012 Partners In Health.  All rights reserved.
 * The use and distribution terms for this software are covered by the
 * Eclipse Public License 1.0 (http://opensource.org/licenses/eclipse-1.0.php)
 * which can be found in the file epl-v10.html at the root of this distribution.
 * By using this software in any fashion, you are agreeing to be bound by
 * the terms of this license.
 * You must not remove this notice, or any other, from this software.
 **/
package org.pih.warehouse.report

import grails.core.GrailsApplication
import grails.gorm.transactions.Transactional
import org.apache.http.client.HttpClient
import org.apache.http.client.ResponseHandler
import org.apache.http.client.methods.HttpGet
import org.apache.http.impl.client.BasicResponseHandler
import org.apache.http.impl.client.DefaultHttpClient
import org.hibernate.Criteria
import org.hibernate.SQLQuery
import org.hibernate.SessionFactory
import org.hibernate.type.StandardBasicTypes
import org.pih.warehouse.PaginatedList
import org.pih.warehouse.core.ActivityCode
import org.pih.warehouse.core.Constants
import org.pih.warehouse.core.DashboardService
import org.pih.warehouse.core.LocalizationService
import org.pih.warehouse.api.AvailableItem
import org.pih.warehouse.core.Location
import org.pih.warehouse.core.Organization
import org.pih.warehouse.core.SynonymTypeCode
import org.pih.warehouse.core.VarianceTypeCode
import org.pih.warehouse.core.date.JavaUtilDateFormatter
import org.pih.warehouse.dashboard.NumberData
import org.pih.warehouse.dashboard.NumberDataService
import org.pih.warehouse.forecasting.ForecastingService
import org.pih.warehouse.core.Tag
import org.pih.warehouse.core.UserService
import org.pih.warehouse.data.DataService
import org.pih.warehouse.inventory.InventoryCount
import org.pih.warehouse.inventory.CycleCountItem
import org.pih.warehouse.inventory.Inventory
import org.pih.warehouse.inventory.InventoryItem
import org.pih.warehouse.inventory.InventoryAuditDetails
import org.pih.warehouse.inventory.InventoryAuditRollup
import org.pih.warehouse.inventory.InventoryAuditSummary
import org.pih.warehouse.inventory.LocalTransfer
import org.pih.warehouse.inventory.ProductAvailabilityService
import org.pih.warehouse.inventory.Transaction
import org.pih.warehouse.inventory.TransactionCode
import org.pih.warehouse.inventory.TransactionEntry
import org.pih.warehouse.inventory.TransactionType
import org.pih.warehouse.inventory.product.availability.AvailableItemMap
import org.pih.warehouse.jobs.GparsService
import org.pih.warehouse.invoice.InvoiceType
import org.pih.warehouse.invoice.InvoiceTypeCode
import org.pih.warehouse.order.OrderAdjustment
import org.pih.warehouse.order.OrderItem
import org.pih.warehouse.order.OrderService
import org.pih.warehouse.order.OrderTypeCode
import org.pih.warehouse.product.Category
import org.pih.warehouse.product.Product
import org.pih.warehouse.product.ProductCatalog
import org.pih.warehouse.product.ProductService
import org.pih.warehouse.reporting.CycleCountProductSummary
import org.pih.warehouse.reporting.DateDimension
import org.pih.warehouse.LocalizationUtil
import org.pih.warehouse.reporting.IndicatorApiCommand
import org.pih.warehouse.reporting.InventoryAccuracyResult
import org.pih.warehouse.reporting.InventoryAuditCommand
import org.pih.warehouse.reporting.InventoryShrinkageResult
import org.pih.warehouse.shipping.ShipmentService
import org.springframework.context.ApplicationContext
import org.springframework.context.ApplicationContextAware
import org.springframework.transaction.annotation.Isolation
import org.xhtmlrenderer.pdf.ITextRenderer
import util.InventoryUtil

import java.text.NumberFormat
import java.time.LocalDate
import java.time.temporal.ChronoUnit

@Transactional
class ReportService implements ApplicationContextAware {

    DataService dataService
    DashboardService dashboardService

    GrailsApplication grailsApplication
    ProductAvailabilityService productAvailabilityService
    UserService userService
    OrderService orderService
    ShipmentService shipmentService
    LocalizationService localizationService
    ForecastingService forecastingService
    NumberDataService numberDataService
    ProductService productService
    SessionFactory sessionFactory

    ApplicationContext applicationContext

    /**
     * Whether the transaction report calculates the opening and closing balances at the same time, on two database
     * connections. Integration tests turn this off, because their data is in a transaction that's rolled back, which
     * other connections can't see.
     */
    boolean calculateTransactionReportBalancesInParallel = true

    void generateShippingReport(ChecklistReportCommand command) {
        def shipmentItems = command?.shipment?.shipmentItems?.sort()
        shipmentItems.each { shipmentItem ->
            command.checklistReportEntryList << new ChecklistReportEntryCommand(shipmentItem: shipmentItem)
        }
    }

    TransactionEntry getEarliestTransactionEntry(Product product, Inventory inventory) {
        def list = TransactionEntry.createCriteria().list() {
            and {
                inventoryItem {
                    eq("product.id", product?.id)
                }
                transaction {
                    eq("inventory", inventory)
                    order("transactionDate", "asc")
                    order("dateCreated", "asc")
                }
            }
            maxResults(1)
        }

        return list[0]
    }

    void generatePdf(String url, OutputStream outputStream) {
        def html = ""
        log.info "Generate PDF for URL " + url
        try {
            html = getHtmlContent(url)

            ITextRenderer renderer = new ITextRenderer()
            renderer.setDocumentFromString(html)

            renderer.layout()
            renderer.createPDF(outputStream)

            outputStream.close()
            outputStream = null

        } catch (Exception e) {
            log.error("Cannot generate pdf due to error: " + e.message, e)
            log.error "Error caused by: " + html

        } finally {
            if (outputStream != null) {
                try {
                    outputStream.close()
                } catch (IOException e) {
                    // ignore
                }
            }
        }
    }

    private getHtmlContent(String url) {

        HttpClient httpclient = new DefaultHttpClient()
        try {
            HttpGet httpget = new HttpGet(url)
            // Create a response handler
            ResponseHandler<String> responseHandler = new BasicResponseHandler()
            String responseBody = httpclient.execute(httpget, responseHandler)
            println responseBody
            return responseBody


        } finally {
            // When HttpClient instance is no longer needed,
            // shut down the connection manager to ensure
            // immediate deallocation of all system resources
            httpclient.getConnectionManager().shutdown()
        }
    }

    def calculateQuantityOnHandByProductGroup(locationId) {
        def items = []
        def startTime = System.currentTimeMillis()
        def location = Location.get(locationId)

        def quantityMap = dashboardService.getInventoryStatusAndLevel(location)
        def hasRoleFinance = userService.hasRoleFinance()

        quantityMap.each { Product product, Map map ->

            def status = map.status
            def onHandQuantity = map.onHandQuantity
            def inventoryLevel = map.inventoryLevel
            def unitPrice = hasRoleFinance ? product?.pricePerUnit : null
            def totalValue = hasRoleFinance ? ((product.pricePerUnit ?: 0) * (onHandQuantity ?: 0)) : null

            def imageUrl = (product.thumbnail) ? '/product/renderImage/${product?.thumbnail?.id}' : ''

            items << [
                    id              : product.id,
                    name            : product.name,
                    status          : status,
                    productCode     : product.productCode,
                    genericProductId: product?.genericProduct?.id,
                    genericProduct  : product?.genericProduct?.name ?: product.name,
                    hasProductGroup : (product?.genericProduct?.id != null),
                    unitOfMeasure   : product.unitOfMeasure,
                    imageUrl        : imageUrl,
                    inventoryLevel  : inventoryLevel,
                    minQuantity     : inventoryLevel?.minQuantity ?: 0,
                    maxQuantity     : inventoryLevel?.maxQuantity ?: 0,
                    reorderQuantity : inventoryLevel?.reorderQuantity ?: 0,
                    unitPrice       : unitPrice ?: 0,
                    onHandQuantity  : onHandQuantity,
                    totalValue      : totalValue ?: 0
            ]
        }

        // Group all items by status
        def statusSummary = items.inject([:].withDefault { [count: 0, items: []] }) { map, item ->
            map[item.status].count++
            map
        }

        // Group entries by product group

        // Removed products:[]
        def productGroupMap = items.inject([:].withDefault {
            [id            : null, name: null, status: null, productCodes: [], unitPrice: 0, totalValue: 0, numProducts: 0, numInventoryLevels: 0,
             onHandQuantity: 0, minQuantity: 0, maxQuantity: 0, reorderQuantity: 0, inventoryStatus: null, hasInventoryLevel: false, hasProductGroup: false, inventoryLevelId: null]
        }) { map, item ->
            map[item.genericProduct].id = item.genericProductId
            map[item.genericProduct].name = item.genericProduct
            map[item.genericProduct].hasProductGroup = item.hasProductGroup
            map[item.genericProduct].numProducts++
            map[item.genericProduct].onHandQuantity += item.onHandQuantity
            map[item.genericProduct].productCodes << item.productCode
            map[item.genericProduct].totalValue += item.totalValue
            map[item.genericProduct].unitPrice += item.unitPrice

            if (item.inventoryLevel) {
                map[item.genericProduct].numInventoryLevels++
                map[item.genericProduct].hasInventoryLevel = true

                // Make sure we're using the latest version of the inventory level (the one where values are not set to 0)
                def currentInventoryLevel = map[item.genericProduct].inventotryLevel
                if (!currentInventoryLevel) {
                    map[item.genericProduct].inventoryLevelId = item?.inventoryLevel?.id
                    map[item.genericProduct].inventoryLevel = item.inventoryLevel
                    map[item.genericProduct].inventoryStatus = item?.inventoryLevel?.status?.name()
                    map[item.genericProduct].minQuantity = item.minQuantity
                    map[item.genericProduct].reorderQuantity = item.reorderQuantity
                    map[item.genericProduct].maxQuantity = item.maxQuantity
                }
            }

            map
        }


        NumberFormat numberFormat = NumberFormat.getNumberInstance()
        String currencyCode = grailsApplication.config.openboxes.locale.defaultCurrencyCode ?: "USD"
        numberFormat.currency = Currency.getInstance(currencyCode)
        numberFormat.maximumFractionDigits = 2
        numberFormat.minimumFractionDigits = 2

        // Set status for all rows
        productGroupMap.each { k, v ->
            v.status = InventoryUtil.getStatusMessage(v?.inventoryLevel?.status, v?.inventoryLevel?.minQuantity ?: 0, v?.inventoryLevel?.reorderQuantity ?: 0, v?.inventoryLevel?.maxQuantity ?: 0, v?.onHandQuantity ?: 0)
            v.unitPriceFormatted = numberFormat.format(v.unitPrice)
            v.totalValueFormatted = numberFormat.format(v.totalValue)
        }


        //def noInventoryLevels = productGroupMap.findAll { k,v -> !v.inventoryLevel }
        def hasInventoryLevel = productGroupMap.findAll { k, v -> v.hasInventoryLevel }
        def hasNoInventoryLevel = productGroupMap.findAll { k, v -> !v.hasInventoryLevel }
        def zeroInventoryLevels = productGroupMap.findAll { k, v -> v.numInventoryLevels == 0 }
        def multipleInventoryLevels = productGroupMap.findAll { k, v -> v.numInventoryLevels > 1 }
        def singleInventoryLevel = productGroupMap.findAll { k, v -> v.numInventoryLevels == 1 }

        def hasInventoryLevelCount = hasInventoryLevel.size()
        def hasNoInventoryLevelCount = hasNoInventoryLevel.size()

        def zeroInventoryLevelsCount = zeroInventoryLevels.size()
        def multipleInventoryLevelsCount = multipleInventoryLevels.size()
        def singleInventoryLevelCount = singleInventoryLevel.size()
        def inventoryLevelsCount = zeroInventoryLevelsCount + multipleInventoryLevelsCount + singleInventoryLevelCount

        // Process all product groups
        def notStocked = productGroupMap.findAll { k, v -> v.onHandQuantity <= 0 && !v.hasInventoryLevel }
        def outOfStock = productGroupMap.findAll { k, v -> v.onHandQuantity <= 0 && v.hasInventoryLevel }
        def lowStock = productGroupMap.findAll { k, v -> v.onHandQuantity > 0 && v.onHandQuantity <= v.minQuantity && v.minQuantity > 0 }
        //&& v.minQuantity > 0
        def reorderStock = productGroupMap.findAll { k, v -> v.onHandQuantity > v.minQuantity && v.onHandQuantity <= v.reorderQuantity && v.reorderQuantity > 0 }
//v.reorderQuantity > 0
        def inStock = productGroupMap.findAll { k, v -> v.onHandQuantity > 0 && v.reorderQuantity == 0 && v.maxQuantity == 0 && v.minQuantity == 0 }
        def idealStock = productGroupMap.findAll { k, v -> v.onHandQuantity > v.reorderQuantity && v.onHandQuantity <= v.maxQuantity }
//&& v.maxQuantity > 0
        def overStock = productGroupMap.findAll { k, v -> v.onHandQuantity > v.maxQuantity && v.maxQuantity > 0 }
        //v.maxQuantity > 0

        println "Not stocked: " + notStocked.size()
        println "Out of stock: " + outOfStock.size()

        // Get product group sizes
        def notStockedCount = notStocked.size()
        def outOfStockCount = outOfStock.size()
        def lowStockCount = lowStock.size()
        def reorderStockCount = reorderStock.size()
        def inStockCount = inStock.size()
        def idealStockCount = idealStock.size()
        def overStockCount = overStock.size()

        def all = productGroupMap
        def accounted = notStocked + outOfStock + lowStock + reorderStock + idealStock + overStock + inStock
        def invalid = all - accounted
        def invalidCount = invalid.size()

        def totalCountActual = outOfStockCount + lowStockCount + reorderStockCount + idealStockCount + inStockCount + overStockCount + notStockedCount + invalidCount
        def totalCountFromSummary = statusSummary.values()*.count.sum()


        def elapsedTime = (System.currentTimeMillis() - startTime) / 1000

        return [
                responseTime         : elapsedTime + "s",
                productSummary       : [
                        statusSummary: statusSummary,
                        totalCount   : totalCountFromSummary
                ],
                inventoryLevelSummary: [
                        totalCount             : inventoryLevelsCount,
                        hasInventoryLevel      : hasInventoryLevelCount,
                        hasNoInventoryLevel    : hasNoInventoryLevelCount,
                        zeroInventoryLevels    : zeroInventoryLevelsCount,
                        singleInventoryLevel   : singleInventoryLevelCount,
                        multipleInventoryLevels: multipleInventoryLevelsCount
                ],
                productGroupSummary  : [
                        totalCountProductsExpected     : productGroupMap.values().sum {
                            it.numProducts
                        },
                        totalCountProductGroupsExpected: productGroupMap.keySet().size(),
                        totalCountProductGroupsActual  : totalCountActual,
                        "NOT_STOCKED"                  : [numProductGroups: notStockedCount, percentage: notStockedCount / totalCountActual, numProducts: notStocked.values().sum {
                            it.numProducts
                        }],
                        "STOCK_OUT"                    : [numProductGroups: outOfStockCount, percentage: outOfStockCount / totalCountActual, numProducts: outOfStock.values().sum {
                            it.numProducts
                        }],
                        "LOW_STOCK"                    : [numProductGroups: lowStockCount, percentage: lowStockCount / totalCountActual, numProducts: lowStock.values().sum {
                            it.numProducts
                        }],
                        "REORDER"                      : [numProductGroups: reorderStockCount, percentage: reorderStockCount / totalCountActual, numProducts: reorderStock.values().sum {
                            it.numProducts
                        }],
                        "IN_STOCK"                     : [numProductGroups: inStockCount, percentage: inStockCount / totalCountActual, numProducts: inStock.values().sum {
                            it.numProducts
                        }],
                        "IDEAL_STOCK"                  : [numProductGroups: idealStockCount, percentage: idealStockCount / totalCountActual, numProducts: idealStock.values().sum {
                            it.numProducts
                        }],
                        "OVERSTOCK"                    : [numProductGroups: overStockCount, percentage: overStockCount / totalCountActual, numProducts: overStock.values().sum {
                            it.numProducts
                        }],
                        "INVALID"                      : [numProductGroups: invalidCount, percentage: invalidCount / totalCountActual, numProducts: invalid.values().sum {
                            it.numProducts
                        }]
                ],
                productGroupDetails  : [
                        "ALL"        : productGroupMap,
                        "NOT_STOCKED": notStocked,
                        "STOCK_OUT"  : outOfStock,
                        "LOW_STOCK"  : lowStock,
                        "REORDER"    : reorderStock,
                        "IN_STOCK"   : inStock,
                        "IDEAL_STOCK": idealStock,
                        "OVERSTOCK"  : overStock,
                        "INVALID"    : invalid
                ]
        ]
    }


    void buildDimensions() {
        truncateFacts()
        truncateDimensions()
        buildDateDimension()
        buildProductDimension()
        buildLocationDimension()
        buildTransactionTypeDimension()
        buildLotDimension()
    }

    void buildFacts() {
        buildTransactionFact()
        buildConsumptionFact()
        buildStockoutFact()
    }

    def truncateFacts() {
        dataService.executeStatements(["truncate transaction_fact",
                                       "truncate consumption_fact",
                                       "truncate stockout_fact"], Isolation.READ_COMMITTED, true)
    }

    def truncateDimensions() {
        dataService.executeStatements([
                "truncate date_dimension",
                "truncate location_dimension",
                "truncate lot_dimension",
                "truncate product_dimension",
                "truncate transaction_type_dimension"], Isolation.READ_COMMITTED, true)
    }


    void buildTransactionTypeDimension() {
        String insertStatement = """
            INSERT into transaction_type_dimension (version, transaction_code, transaction_type_name, transaction_type_id)
            SELECT 0, transaction_type.transaction_code, substring_index(transaction_type.name, '|', 1), transaction_type.id
            FROM transaction_type
        """
        dataService.executeStatements([insertStatement], Isolation.READ_COMMITTED)
    }

    void buildLotDimension() {
        String insertStatement = """
            INSERT INTO lot_dimension (version, product_code, lot_number, expiration_date, inventory_item_id)
            SELECT 0, product.product_code, inventory_item.lot_number, inventory_item.expiration_date, inventory_item.id
            FROM inventory_item
            JOIN product ON product.id = inventory_item.product_id;
        """
        dataService.executeStatements([insertStatement], Isolation.READ_COMMITTED)
    }

    void buildProductDimension() {
        String insertStatement = """
            INSERT INTO product_dimension (version, product_id, active, product_code, product_name, generic_product, category_name, abc_class, unit_cost, unit_price)
            SELECT 0, product.id, product.active, product.product_code, product.name, NULL, category.name, product.abc_class, product.cost_per_unit, product.price_per_unit
            FROM product
            JOIN category ON category.id = product.category_id
        """
        dataService.executeStatements([insertStatement], Isolation.READ_COMMITTED)
    }

    void buildLocationDimension() {
        String insertStatement = """
            INSERT INTO location_dimension (version, location_name, location_number, location_type_code, location_type_name, location_group_name, parent_location_name, location_id)
            SELECT 0, location.name, location.location_number, location_type.location_type_code, location_type.name, location_group.name, parent_location.name, location.id
            FROM location
            JOIN location_type ON location_type.id = location.location_type_id
            LEFT JOIN location_group ON location_group.id = location.location_group_id
            LEFT JOIN location parent_location ON parent_location.id = location.parent_location_id;        """
        dataService.executeStatements([insertStatement], Isolation.READ_COMMITTED)
    }

    void buildDateDimension() {
        Date today = new Date()
        Date minTransactionDate = Transaction.minTransactionDate.get()
        log.info("minTransactionDate: " + minTransactionDate)
        if (minTransactionDate) {
            (minTransactionDate..today).each { Date date ->
                saveDateDimension(date)
            }
        }
        else {
            saveDateDimension(today)
        }
    }

    @Transactional
    def saveDateDimension(Date date) {
        date.clearTime()

        DateDimension dateDimension = DateDimension.findByDate(date)
        if (!dateDimension) {
            dateDimension = new DateDimension()
            dateDimension.date = date
            dateDimension.dayOfMonth = date[Calendar.DAY_OF_MONTH]
            dateDimension.dayOfWeek = date[Calendar.DAY_OF_WEEK]
            dateDimension.month = date[Calendar.MONTH] + 1
            dateDimension.year = date[Calendar.YEAR]
            dateDimension.week = date[Calendar.WEEK_OF_YEAR]
            dateDimension.monthName = date.format("MMMMM")
            dateDimension.monthYear = date.format("MM-yyyy")
            dateDimension.weekdayName = date.format("EEEEE")
            dateDimension.save()
        }
    }

    def buildTransactionFact() {
        String deleteStatement = """truncate transaction_fact;"""
        String insertStatement = """
            insert into transaction_fact (version, 
                transaction_number, 
                product_key_id, 
                lot_key_id, 
                location_key_id, 
                transaction_date_key_id, 
                transaction_type_key_id,
                transaction_date, 
                quantity)
            select  
                0, 
                transaction.transaction_number,
                product_dimension.id as product_key,             
                lot_dimension.id as lot_key,
                location_dimension.id as location_key,
                transaction_date_dimension.id as transaction_date_key,
                transaction_type_dimension.id as transaction_type_key,
                transaction.transaction_date,
                transaction_entry.quantity
            from transaction_entry 
            join transaction on transaction.id = transaction_entry.transaction_id
			left join `order` on transaction.order_id = `order`.id
            join inventory on transaction.inventory_id = inventory.id 
            join location on location.inventory_id = transaction.inventory_id
            join transaction_type on transaction_type.id = transaction.transaction_type_id 
            join inventory_item on inventory_item.id = transaction_entry.inventory_item_id
            join lot_dimension on lot_dimension.inventory_item_id = transaction_entry.inventory_item_id
            join product_dimension on product_dimension.product_id = inventory_item.product_id
            join location_dimension on location_dimension.location_id = location.id
            join date_dimension transaction_date_dimension on transaction_date_dimension.date = date(transaction.transaction_date)
            join transaction_type_dimension on transaction_type_dimension.transaction_type_id = transaction_type.id
            where transaction.order_id is null 
            or `order`.order_type_id not in ('PUTAWAY_ORDER') ;
        """
        dataService.executeStatements([deleteStatement, insertStatement], Isolation.READ_COMMITTED)

    }


    def buildConsumptionFact() {
        String deleteStatement = """truncate consumption_fact;"""
        String insertStatement = """
            insert into consumption_fact (version, 
                transaction_number, 
                transaction_code,
                transaction_type,
                product_key_id, 
                lot_key_id, 
                location_key_id, 
                transaction_date_key_id, 
                quantity, 
                unit_cost,
                unit_price,
                date_created, 
                last_updated)
            select  
                0, 
                transaction_type.transaction_code,
                transaction_type.name,
                transaction.transaction_number,
                product_dimension.id as product_key,             
                lot_dimension.id as lot_key,
                location_dimension.id as location_key,
                transaction_date_dimension.id as transaction_date_key,
                transaction_entry.quantity,
                0.0,
                0.0,
                now(),
                now()
            from transaction_entry 
            join transaction on transaction.id = transaction_entry.transaction_id
            join inventory on transaction.inventory_id = inventory.id 
            join location on location.inventory_id = transaction.inventory_id
            join transaction_type on transaction_type.id = transaction.transaction_type_id 
            join inventory_item on inventory_item.id = transaction_entry.inventory_item_id
            join lot_dimension on lot_dimension.inventory_item_id = transaction_entry.inventory_item_id
            join product_dimension on product_dimension.product_id = inventory_item.product_id
            join location_dimension on location_dimension.location_id = location.id
            join date_dimension transaction_date_dimension on transaction_date_dimension.date = date(transaction.transaction_date)
            WHERE transaction_type.transaction_code = 'DEBIT'
        """
        dataService.executeStatements([deleteStatement, insertStatement], Isolation.READ_COMMITTED)
    }


    /**
     * Stockout data for the stock card, calculated from the transaction history (see
     * ProductAvailabilityService.getStockoutDays and getOutOfStockSince) rather than from stockout_fact:
     * - stockoutDays: the number of days in the given number of days before today (excluding today) that the product
     *   was out of stock at the location (quantity on hand of zero or less at the end of the day).
     * - neverInStock: if the product has never been in stock at the location at the end of a day (including when it
     *   has no transactions there at all).
     * - outOfStockSince: if the product is out of stock now (including today's transactions), the day it ran out.
     *   We look back over the product's whole history at the location, so this can be years ago.
     */
    def getStockoutData(Location location, Product product, int days) {
        LocalDate today = LocalDate.now()
        Integer stockoutDays = productAvailabilityService.getStockoutDaysForProduct(location, product,
                today.minusDays(days), days)

        // Look back over the product's whole history at the location, up to and including today
        LocalDate firstTransactionDate = productAvailabilityService.getFirstTransactionDate(location, product)
        Map outOfStock = null
        if (firstTransactionDate) {
            int daysOfHistory = (int) ChronoUnit.DAYS.between(firstTransactionDate, today) + 1
            outOfStock = productAvailabilityService.getOutOfStockSinceForProduct(location, product,
                    firstTransactionDate, daysOfHistory)
        }
        boolean neverInStock = !firstTransactionDate || outOfStock?.neverInStockDuringPeriod
        return [[
                stockoutDays: stockoutDays,
                neverInStock: neverInStock,
                outOfStockSince: neverInStock ? null : outOfStock?.since,
        ]]
    }

    /**
     * SPIKE (OBPIH-7375): the stockout history of a product at a facility over the given number of days up to and
     * including today, for the stock card's stockout history tab. Calculated from the transaction history.
     *
     * @return a map with:
     * - days: [date, balance, received, issued, status] for each day (balance is null before the first transaction)
     * - episodes: [start, end, days, ongoing, startTransaction, endTransaction] for each run of days out of stock
     * - months: [month, stockoutDays, daysWithData] for each month
     * - summary: the totals shown above the charts
     * - inventoryLevel: [min, reorder, max]
     */
    Map getStockoutHistory(Location location, Product product, int days) {
        Date today = new Date().clearTime()
        Date start = today - (days - 1)
        List<Map> events = productAvailabilityService.getStockEvents(location, product,
                LocalDate.now().minusDays(days - 1), days)

        def inventoryLevel = product.getInventoryLevel(location.id)
        Integer minQuantity = inventoryLevel?.minQuantity
        Integer reorderQuantity = inventoryLevel?.reorderQuantity
        Integer maxQuantity = inventoryLevel?.maxQuantity

        Map<String, Transaction> transactions = [:]
        List<String> transactionIds = events*.transactionId.findAll().unique()
        if (transactionIds) {
            transactionIds.collate(500).each { List<String> ids ->
                Transaction.getAll(ids).findAll().each { transactions[it.id] = it }
            }
        }
        Closure describe = { Map event ->
            Transaction transaction = event ? transactions[event.transactionId] : null
            transaction ? [
                    id: transaction.id,
                    number: transaction.transactionNumber,
                    transactionType: transaction.transactionType,
                    date: transaction.transactionDate,
                    quantityChange: event.quantityChange,
                    balance: event.balance,
            ] : null
        }

        // The events on each day, and the stock at the end of each day (carried forward over days without any)
        Map<Integer, List<Map>> eventsByDay = events.groupBy { it.dayIndex as Integer }
        List<Map> dailyRows = []
        Integer balance = null
        (0..<days).each { int dayIndex ->
            List<Map> dayEvents = eventsByDay[dayIndex] ?: []
            if (dayEvents) {
                balance = dayEvents.last().balance
            }
            List<Map> transactionEvents = dayEvents.findAll { it.transactionId }
            String status = balance == null ? "noData" :
                    balance <= 0 ? "outOfStock" :
                            (minQuantity && balance < minQuantity) ? "low" : "inStock"
            dailyRows << [
                    dayIndex: dayIndex,
                    date: start + dayIndex,
                    balance: balance,
                    received: transactionEvents.findAll { it.quantityChange > 0 }.sum { it.quantityChange } ?: 0,
                    issued: transactionEvents.findAll { it.quantityChange < 0 }.sum { -it.quantityChange } ?: 0,
                    status: status,
            ]
        }

        // Runs of days that ended out of stock
        List<Map> episodes = []
        Map current = null
        dailyRows.each { Map day ->
            if (day.status == "outOfStock") {
                if (!current) {
                    List<Map> dayEvents = eventsByDay[day.dayIndex] ?: []
                    // The last transaction that day that took the stock from above zero to zero or below
                    Map cause = null
                    Integer previous = day.dayIndex > 0 ? dailyRows[day.dayIndex - 1].balance : null
                    dayEvents.each { Map event ->
                        if (event.transactionId && event.balance <= 0 && (previous == null || previous > 0)) {
                            cause = event
                        }
                        previous = event.balance
                    }
                    current = [startIndex: day.dayIndex, start: day.date, startTransaction: describe(cause),
                               onOrBefore: day.dayIndex == 0]
                }
                current.end = day.date
                current.days = day.dayIndex - current.startIndex + 1
            } else if (current) {
                // The first transaction that day that took the stock above zero
                Map restock = (eventsByDay[day.dayIndex] ?: []).find { it.transactionId && it.balance > 0 }
                current.endTransaction = describe(restock)
                current.ongoing = false
                episodes << current
                current = null
            }
        }
        if (current) {
            current.ongoing = true
            episodes << current
        }

        // Stockout days per month
        List<Map> months = dailyRows.findAll { it.status != "noData" }
                .groupBy { it.date.format("yyyy-MM") }
                .collect { String month, List<Map> rows ->
                    [month: month, stockoutDays: rows.count { it.status == "outOfStock" }, daysWithData: rows.size()]
                }

        List<Map> rowsWithData = dailyRows.findAll { it.status != "noData" }
        int stockoutDays = rowsWithData.count { it.status == "outOfStock" }
        List<Map> closedEpisodes = episodes.findAll { !it.ongoing && !it.onOrBefore }
        Map lastEpisode = episodes ? episodes.last() : null
        Map summary = [
                daysWithData: rowsWithData.size(),
                stockoutDays: stockoutDays,
                lowStockDays: rowsWithData.count { it.status == "low" },
                availability: rowsWithData ? Math.round(100.0 * (rowsWithData.size() - stockoutDays) / rowsWithData.size()) : null,
                episodes: episodes.size(),
                longestEpisode: episodes ? episodes*.days.max() : 0,
                averageDaysToRestock: closedEpisodes ? Math.round(closedEpisodes*.days.sum() / closedEpisodes.size() * 10) / 10 : null,
                outOfStockNow: lastEpisode?.ongoing ?: false,
                outOfStockSince: lastEpisode?.ongoing ? lastEpisode.start : null,
                daysSinceLastStockout: lastEpisode && !lastEpisode.ongoing ? (today - lastEpisode.end) : null,
                quantityOnHand: dailyRows ? dailyRows.last().balance : null,
        ]

        return [
                startDate: start,
                endDate: today,
                days: dailyRows,
                episodes: episodes.reverse(),
                months: months,
                summary: summary,
                inventoryLevel: [min: minQuantity, reorder: reorderQuantity, max: maxQuantity],
        ]
    }

    void createStockoutFact() {

        // No foreign keys because records in this table will reference
        // dimension tables that need to be rebuilt nightly
        String createTableStatement = """
            CREATE TABLE IF NOT EXISTS stockout_fact (
                date_dimension_id bigint(20),
                location_dimension_id bigint(20),
                product_dimension_id bigint(20),
                quantity_on_hand smallint,                
                primary key (date_dimension_id, location_dimension_id, product_dimension_id)
            );
            """

        dataService.executeStatements([createTableStatement], Isolation.READ_COMMITTED)
    }

    void buildStockoutFact() {
        def yesterday = new Date()-1
        def monthAgo = new Date()-30
        (monthAgo .. yesterday).each { Date date ->
            buildStockoutFact(date)
        }
    }

    void buildStockoutFact(Date date) {
        saveDateDimension(date)
        createStockoutFact()
        deleteStockoutFact(date)
        populateStockoutFact(date)
    }

    void deleteStockoutFact(Date date) {

        date.clearTime()
        String dateParam = date.format("yyyy-MM-dd")

        String deleteStatement = """
            DELETE stockout_fact 
            FROM stockout_fact 
            JOIN date_dimension ON date_dimension.id = stockout_fact.date_dimension_id
            WHERE date_dimension.date = '${dateParam}';
        """
        dataService.executeStatement(deleteStatement, Isolation.READ_COMMITTED)
    }

    void populateStockoutFact(Date date) {
        date.clearTime()
        String dateParam = date.format("yyyy-MM-dd")

        String insertStatement = """
            insert into stockout_fact (
                date_dimension_id, 
                location_dimension_id,
                product_dimension_id,
                quantity_on_hand)
            select * from (
                select 
                    date_dimension.id as date_dimension_id, 
                    location_dimension.id as location_dimension_id,
                    product_dimension.id as product_dimension_id,
                    sum(quantity_on_hand) as quantity_on_hand
                from inventory_snapshot 
                join date_dimension on inventory_snapshot.date = date_dimension.date 
                join product_dimension on inventory_snapshot.product_id = product_dimension.product_id
                join location_dimension on inventory_snapshot.location_id = location_dimension.location_id
                where date_dimension.date = '${dateParam}'
                group by product_dimension.id, location_dimension.id, date_dimension.id
                having sum(quantity_on_hand) <= 0
            ) as stockout_tmp
            on duplicate key update stockout_fact.quantity_on_hand = stockout_tmp.quantity_on_hand;
        """
        dataService.executeStatement(insertStatement, Isolation.READ_COMMITTED)
    }

    def refreshProductDemandData() {
        List statements = [
                "DROP TABLE IF EXISTS product_demand_details_tmp;",
                """CREATE TABLE product_demand_details_tmp AS
                    SELECT 
                        request_id,
                        request_status,
                        request_number,
                        date_created,
                        date_requested,
                        date_issued,
                        origin_id,
                        origin_name,
                        destination_id,
                        destination_name,
                        request_item_id,
                        product_id,
                        product_code,
                        product_name,
                        quantity_requested,
                        quantity_canceled,
                        quantity_approved,
                        quantity_modified,
                        quantity_picked,
                        quantity_demand,
                        reason_code,
                        reason_code_classification
                    FROM product_demand;""",
                "DROP TABLE IF EXISTS product_demand_details;",
                "CREATE TABLE IF NOT EXISTS product_demand_details LIKE product_demand_details_tmp;",
                "TRUNCATE product_demand_details;",
                "INSERT INTO product_demand_details SELECT * FROM product_demand_details_tmp;",
                "ALTER TABLE product_demand_details ADD INDEX (product_id, origin_id, destination_id, date_issued, date_requested)"
        ]
        dataService.executeStatements(statements, Isolation.READ_COMMITTED)
    }

    List getOnOrderSummary(Location location) {
        String locale = LocalizationUtil.localizationService.getCurrentLocale().toString()

        String query = """
            select 
                product.product_code as productCode, 
                product.name as productName, 
                oos.quantity_ordered_not_shipped as qtyOrderedNotShipped,
                oos.quantity_shipped_not_received as qtyShippedNotReceived, 
                ps.quantity_on_hand as qtyOnHand,
                product_group.name as productFamilyName,
                category.name as productCategoryName,
                (
                select s.name from synonym s
                where s.product_id = product.id
                and s.synonym_type_code = :synonymTypeCode
                and s.locale = :locale
                limit 1
                ) as displayName,
                (
                select group_concat(product_catalog.name separator ', ')
                from product_catalog_item
                left outer join product_catalog on product_catalog_item.product_catalog_id = product_catalog.id
                where product_catalog_item.product_id = product.id
                group by product.name
                ) as productCatalogs
            from on_order_summary oos
            join product on oos.product_id = product.id
            left outer join product_group on product.product_family_id = product_group.id
            left outer join category on product.category_id = category.id
            left outer join product_snapshot ps on (product.id = ps.product_id 
                and ps.location_id = oos.destination_id)
            where destination_id = :locationId
            """
        def results = dataService.executeQuery(query,  [synonymTypeCode: SynonymTypeCode.DISPLAY_NAME.name(), locale: locale, locationId: location.id])
        def data = results.collect {
            def qtyOnHand = it.qtyOnHand ? it.qtyOnHand.toInteger() : 0
            def qtyOrderedNotShipped = it.qtyOrderedNotShipped ? it.qtyOrderedNotShipped.toInteger() : 0
            def qtyShippedNotReceived = it.qtyShippedNotReceived ? it.qtyShippedNotReceived : 0
            def displayNameWithLocaleCode = "${it.productName}${it.displayName ? " (${locale?.toUpperCase()}: ${it.displayName})" : ''}"
            println displayNameWithLocaleCode
            [
                    productCode                 : it.productCode,
                    productName                 : it.productName,
                    displayNameWithLocaleCode   : displayNameWithLocaleCode,
                    displayName                 : it.displayName,
                    productFamily               : it.productFamilyName ?: '',
                    category                    : it.productCategoryName ?: '',
                    productCatalogs             : it.productCatalogs ?: '',
                    qtyOrderedNotShipped        : qtyOrderedNotShipped ?: '',
                    qtyShippedNotReceived       : qtyShippedNotReceived ?: '',
                    totalOnOrder                : qtyOrderedNotShipped + qtyShippedNotReceived,
                    totalOnHand                 : qtyOnHand,
                    totalOnHandAndOnOrder       : qtyOrderedNotShipped + qtyShippedNotReceived + qtyOnHand,
            ]
        }
        return data
    }

    Map getQuantityOnOrder (String locationId, List<String> productIds) {
        def products = []
        productIds.each { products << Product.findById(it) }
        def location = Location.get(locationId)
        def items = orderService.getPendingInboundOrderItems(location, products)
        items += shipmentService.getPendingInboundShipmentItems(location, products)
        def itemsMap = [:]

        items.collect {
            def isOrderItem = it instanceof OrderItem
            [
                    productId  : it.product?.id,
                    qtyOrderedNotShipped : isOrderItem ? (it.quantityRemaining * it.quantityPerUom) : 0,
                    qtyShippedNotReceived : isOrderItem ? 0 : it.quantityRemaining.toInteger(),
            ]
        }.groupBy { it.productId }.collect { k, v ->
            itemsMap.put(k, [
                    qtyOrderedNotShipped : v.qtyOrderedNotShipped.sum(),
                    qtyShippedNotReceived : v.qtyShippedNotReceived.sum(),
            ]
            )
        }

        return itemsMap
    }

    List getOnOrderData(String locationId, List<String> productIds) {
        def onOrder = getQuantityOnOrder(locationId, productIds)

        String query = """
            select
                oos.product_id as productId,
                ps.quantity_on_hand as qtyOnHand
            from on_order_summary oos
            join product on oos.product_id = product.id
            left outer join product_snapshot ps on (product.id = ps.product_id 
                and ps.location_id = oos.destination_id)
            where destination_id = :locationId and oos.product_id in (${productIds.collect { "'$it'" }.join(',')})
            """
        def results = dataService.executeQuery(query, [locationId: locationId])
        def data = results.collect { it ->
            Integer qtyOrderedNotShipped = onOrder[it.productId] ? onOrder[it.productId].qtyOrderedNotShipped.toInteger() : 0
            Integer qtyShippedNotReceived = onOrder[it.productId] ? onOrder[it.productId].qtyShippedNotReceived.toInteger() : 0
            [
                    productId            : it.productId,
                    totalOnOrder         : qtyOrderedNotShipped + qtyShippedNotReceived,
                    totalOnHand          : it.qtyOnHand ? it.qtyOnHand.toInteger() : 0,
            ]
        }
        return data
    }

    def getForecastReport(Map params) {
        List data = []
        boolean forecastingEnabled = grailsApplication.config.openboxes.forecasting.enabled ?: false
        if (forecastingEnabled) {
            String query = """
            select 
                pdd.product_id,
                pdd.quantity_demand
            FROM product_demand_details pdd
            """

            if (params.category && params.category != "null") {
                query += " JOIN product ON product.id = pdd.product_id"
            }
            if (params.tags && params.tags != "null") {
                query += " LEFT JOIN product_tag ON product_tag.product_id = pdd.product_id"
            }
            if (params.catalogs && params.catalogs != "null") {
                query += " LEFT JOIN product_catalog_item ON product_catalog_item.product_id = pdd.product_id"
            }

            query += " WHERE date_issued BETWEEN :startDate AND :endDate AND pdd.origin_id = :originId"

            if (params.locations && params.locations != "null") {
                def destinations = []
                params.locations.getClass().isArray() ? params.locations.each { destinations << it } : destinations << params.locations
                query += " AND pdd.destination_id in (${destinations.collect { "'$it'" }.join(',')})"
            }

            if (params.category && params.category != "null") {
                def categories = []
                if (params.category.getClass().isArray()) {
                    params.category.each {
                        def category = Category.get(it)
                        if (category) {
                            categories += category.children
                            categories << category
                        }
                    }
                } else {
                    def category = Category.get(params.category)
                    if (category) {
                        categories += category.children
                        categories << category
                    }
                }

                categories = categories.unique()
                query += " AND product.category_id in (${categories.collect { "'$it.id'" }.join(',')})"
            }

            if (params.tags && params.tags != "null") {
                def tags = []
                params.tags.getClass().isArray() ? params.tags.each { tags << it } : tags << params.tags
                query += " AND product_tag.tag_id in (${tags.collect { "'$it'" }.join(',')})"
            }

            if (params.catalogs && params.catalogs != "null") {
                def catalogs = []
                params.catalogs.getClass().isArray() ? params.catalogs.each { catalogs << it } : catalogs << params.catalogs
                query += " AND product_catalog_item.product_catalog_id in (${catalogs.collect { "'$it'" }.join(',')})"
            }

            def results = dataService.executeQuery(query, params)
            if (results) {
                def onOrderData = getOnOrderData(params.originId, results.collect{it.product_id}.unique())
                def monthsInPeriod = (params.endDate - params.startDate) / 30
                data = results.groupBy { it.product_id}.collect { productId, demandDetails ->
                    [
                            productId             : productId,
                            totalOnOrder          : onOrderData.find {it.productId == productId}?.totalOnOrder ?: '',
                            totalOnHand           : onOrderData.find {it.productId == productId}?.totalOnHand ?: '',
                            averageMonthlyDemand  : demandDetails.collect {it.quantity_demand}.sum() / monthsInPeriod
                    ]
                }
            }
        }

        return data
    }

    /**
     * Report should show all order items or adjustments that are ordered, not cancelled, and not fully
     * invoiced (Meaning qty ordered>qty invoiced. Prepayment invoices should not count as invoices.
     * Exclude cancelled items and adjustments.
     * */
    def getAmountOutstandingOnOrders(String currentLocationId) {
        Location currentLocation = Location.get(currentLocationId)
        def additionalFilter = ""
        def prepaymentInvoice = InvoiceType.findByCode(InvoiceTypeCode.PREPAYMENT_INVOICE)
        def queryParams
        if (currentLocation?.supports(ActivityCode.ENABLE_CENTRAL_PURCHASING)) {
            /**
             * In location with activity code enable_central_purchasing:
             *  - Filter by buyer organization = org of the location you are currently in
             *  - Do not filter by destination
             */
            additionalFilter = "AND o.destination_party_id = :buyerOrganizationId "
            queryParams = [prepaymentInvoiceId: prepaymentInvoice?.id, buyerOrganizationId: currentLocation?.organization?.id]
        } else {
            /**
             * In locations without that activity code:
             *  - Filter by destination location = location you are currently in
             *  - Do not filter by buyer org
             * */
            additionalFilter = "AND o.destination_id = :currentLocationId "
            queryParams = [prepaymentInvoiceId: prepaymentInvoice?.id, currentLocationId: currentLocation?.id]
        }

        String orderItemsQuery = """
            SELECT 
                order_item_invoice_summary.id, 
                order_item_invoice_summary.order_id,
                order_item_invoice_summary.quantity_ordered,
                SUM(order_item_invoice_summary.quantity_shipped) AS quantity_shipped, 
                SUM(order_item_invoice_summary.quantity_invoiced) AS quantity_invoiced
            FROM (
                SELECT 
                    order_item.id AS id,
                    o.id AS order_id,
                    order_item.quantity AS quantity_ordered,
                    CASE
                        WHEN shipment.current_status IN ('SHIPPED', 'PARTIALLY_RECEIVED', 'RECEIVED') THEN IFNULL(shipment_item.quantity / order_item.quantity_per_uom, 0)
                        ELSE 0
                    END AS quantity_shipped,
                    SUM(IF(invoice.date_posted IS NULL, 0, IFNULL(invoice_item.quantity, 0))) AS quantity_invoiced
                FROM `order` o
                    LEFT OUTER JOIN order_item ON o.id = order_item.order_id
                    LEFT OUTER JOIN order_shipment ON order_item.id = order_shipment.order_item_id
                    LEFT OUTER JOIN shipment_item ON shipment_item.id = order_shipment.shipment_item_id
                    LEFT OUTER JOIN shipment ON shipment.id = shipment_item.shipment_id
                    LEFT OUTER JOIN shipment_invoice ON shipment_invoice.shipment_item_id = shipment_item.id
                    LEFT OUTER JOIN invoice_item ON invoice_item.id = shipment_invoice.invoice_item_id
                    LEFT OUTER JOIN invoice ON invoice_item.invoice_id = invoice.id
                WHERE o.order_type_id = 'PURCHASE_ORDER'
                    AND order_item.order_item_status_code != 'CANCELED'
                    AND (invoice.invoice_type_id != :prepaymentInvoiceId OR invoice.invoice_type_id IS NULL)
                    AND (invoice_item.inverse IS NULL OR invoice_item.inverse = FALSE)
                    ${additionalFilter}
                GROUP BY o.id, order_item.id, shipment_item.id
            ) AS order_item_invoice_summary 
            GROUP BY id
            HAVING order_item_invoice_summary.quantity_ordered > SUM(order_item_invoice_summary.quantity_invoiced);
        """

        String orderAdjustmentsQuery = """
            SELECT
                order_adjustment.id AS id,
                o.id AS order_id
            FROM `order` o
                     LEFT OUTER JOIN order_adjustment ON order_adjustment.order_id = o.id
                     LEFT OUTER JOIN order_adjustment_invoice ON order_adjustment_invoice.order_adjustment_id = order_adjustment.id
                     LEFT OUTER JOIN invoice_item ON invoice_item.id = order_adjustment_invoice.invoice_item_id
                     LEFT OUTER JOIN invoice ON invoice_item.invoice_id = invoice.id
                     LEFT OUTER JOIN (
                        SELECT adjustment_id, SUM(invoiced_amount) as total_invoiced_amount
                        FROM order_adjustment_payment_status
                        GROUP BY adjustment_id
                    ) as adjustment_invoice_amount ON adjustment_invoice_amount.adjustment_id = order_adjustment.id
                    LEFT OUTER JOIN order_adjustment_details ON order_adjustment_details.id = order_adjustment.id
            WHERE o.order_type_id = 'PURCHASE_ORDER'
              AND order_adjustment.canceled IS NOT TRUE
              AND (invoice_item.inverse IS NULL OR invoice_item.inverse = FALSE)
                ${additionalFilter}
            GROUP BY o.id, order_adjustment.id
            HAVING SUM(
                       CASE
                           WHEN (
                               invoice.invoice_type_id = :prepaymentInvoiceId
                                   OR invoice.invoice_type_id IS NULL
                                   OR invoice.date_posted IS NULL
                                   OR (invoice.date_posted IS NOT NULL AND ABS(adjustment_invoice_amount.total_invoiced_amount) != order_adjustment_details.total_adjustment)
                               ) THEN 0
                           ELSE 1
                           END
                   ) = 0;
        """

        List orderItemResults = dataService.executeQuery(orderItemsQuery, queryParams)
        List orderAdjustmentResults = dataService.executeQuery(orderAdjustmentsQuery, queryParams)

        List rows = parseItemsForAmountOutstandingOnOrdersReport(orderItemResults) +
            parseAdjustmentsForAmountOutstandingOnOrdersReport(orderAdjustmentResults)

        if (rows.size() == 0) {
            String currencyCode = grailsApplication.config.openboxes.locale.defaultCurrencyCode ?: "USD"
            return [["Supplier": "", "Destination Name": "", "PO Number": "", "Type": "", "Code": "", "Description": "",
                 "UOM": "", "Cost per UOM (${currencyCode})": "", "Qty Ordered not shipped (UOM)": "",
                 "Qty Ordered not shipped (Each)": "", "Value ordered not shipped": "", "Qty Shipped not Invoiced (UOM)": "",
                 "Qty Shipped not Invoiced (Each)": "", "Value Shipped not invoiced": "", "Total Qty not Invoiced (UOM)": "",
                 "Total Qty not Invoiced (Each)": "", "Total Value not invoiced": "", "Budget Code": "", "Payment Terms": "",
                 "Recipient": "", "Estimated Ready Date": "", "Actual Ready Date": ""]]
        }

        return rows.sort { it["PO Number"] }
    }

    def parseItemsForAmountOutstandingOnOrdersReport(List results) {
        def rows = []
        results.collect { result ->
            OrderItem orderItem = OrderItem.get(result["id"])
            if (!orderItem) {
                return
            }
            Organization organization = orderItem?.order?.origin?.organization

            def quantityOrdered = result["quantity_ordered"] ? result["quantity_ordered"] : 0
            def quantityShipped = result["quantity_shipped"] ? result["quantity_shipped"] : 0
            def quantityInvoiced = result["quantity_invoiced"] ? result["quantity_invoiced"] : 0

            def orderedNotShipped = quantityOrdered - quantityShipped > 0 ? quantityOrdered - quantityShipped : 0
            def shippedNotInvoiced = quantityShipped - quantityInvoiced > 0 ? quantityShipped - quantityInvoiced : 0
            def quantityNotInvoiced = quantityOrdered - quantityInvoiced > 0 ? quantityOrdered - quantityInvoiced : 0

            NumberFormat currencyNumberFormat = getCurrencyNumberFormat()
            NumberFormat integerFormat =  NumberFormat.getIntegerInstance()

            def printRow = [
                "Supplier"                                          : "${organization?.code} - ${organization?.name}",
                "Destination Name"                                  : orderItem?.order?.destination?.name,
                "PO Number"                                         : orderItem?.order?.orderNumber,
                "Type"                                              : "Item",
                "Code"                                              : orderItem?.product?.productCode,
                "Product name"                                      : orderItem?.product?.displayNameOrDefaultName,
                "UOM"                                               : orderItem?.unitOfMeasure,
                "Cost per UOM (${currencyNumberFormat.currency})"   : currencyNumberFormat.format(orderItem?.unitPrice ?: 0),
                "Qty Ordered not shipped (UOM)"                     : integerFormat.format(orderedNotShipped),
                "Qty Ordered not shipped (Each)"                    : integerFormat.format(orderedNotShipped * orderItem?.quantityPerUom),
                "Value ordered not shipped"                         : currencyNumberFormat.format(orderedNotShipped * (orderItem?.unitPrice ?: 0)),
                "Qty Shipped not Invoiced (UOM)"                    : integerFormat.format(shippedNotInvoiced),
                "Qty Shipped not Invoiced (Each)"                   : integerFormat.format(shippedNotInvoiced * orderItem?.quantityPerUom),
                "Value Shipped not invoiced"                        : currencyNumberFormat.format(shippedNotInvoiced * (orderItem?.unitPrice ?: 0)),
                "Total Qty not Invoiced (UOM)"                      : integerFormat.format(quantityNotInvoiced),
                "Total Qty not Invoiced (Each)"                     : integerFormat.format(quantityNotInvoiced * orderItem?.quantityPerUom),
                "Total Value not invoiced"                          : currencyNumberFormat.format(quantityNotInvoiced * (orderItem?.unitPrice ?: 0)),
                "Budget Code"                                       : orderItem?.budgetCode?.code,
                "Payment Terms"                                     : orderItem?.order.paymentTerm?.name,
                "Recipient"                                         : orderItem?.recipient?.name,
                "Estimated Ready Date"                              : orderItem?.estimatedReadyDate?.format("MM/dd/yyyy"),
                "Actual Ready Date"                                 : orderItem?.actualReadyDate?.format("MM/dd/yyyy"),
            ]

            rows << printRow
        }

        return rows
    }

    def parseAdjustmentsForAmountOutstandingOnOrdersReport(List results) {
        def rows = []
        results.collect { result ->
            OrderAdjustment orderAdjustment = OrderAdjustment.get(result["id"])
            if (!orderAdjustment) {
                return
            }
            Organization organization = orderAdjustment?.order?.origin?.organization

            NumberFormat currencyNumberFormat = getCurrencyNumberFormat()

            def printRow = [
                "Supplier"                                          : "${organization?.code} - ${organization?.name}",
                "Destination Name"                                  : orderAdjustment?.order?.destination?.name,
                "PO Number"                                         : orderAdjustment?.order?.orderNumber,
                "Type"                                              : "Adjustment",
                "Code"                                              : orderAdjustment?.orderItem?.product?.productCode ?: "",
                "Product name"                                      : orderAdjustment?.orderItem?.product?.displayNameOrDefaultName,
                "UOM"                                               : "",
                "Cost per UOM (${currencyNumberFormat.currency})"   : currencyNumberFormat.format((orderAdjustment?.totalAdjustments) ?: 0),
                "Qty Ordered not shipped (UOM)"                     : "",
                "Qty Ordered not shipped (Each)"                    : "",
                "Value ordered not shipped"                         : "",
                "Qty Shipped not Invoiced (UOM)"                    : "",
                "Qty Shipped not Invoiced (Each)"                   : "",
                "Value Shipped not invoiced"                        : "",
                "Total Qty not Invoiced (UOM)"                      : "",
                "Total Qty not Invoiced (Each)"                     : 1,
                "Total Value not invoiced"                          : currencyNumberFormat.format((orderAdjustment?.totalAmountNotInvoiced) ?: 0),
                "Budget Code"                                       : orderAdjustment?.budgetCode?.code,
                "Payment Terms"                                     : orderAdjustment?.order?.paymentTerm?.name,
                "Recipient"                                         : "",
                "Estimated Ready Date"                              : "",
                "Actual Ready Date"                                 : "",
            ]

            rows << printRow
        }

        return rows
    }

    def getCurrencyNumberFormat() {
        NumberFormat numberFormat = NumberFormat.getNumberInstance()
        String currencyCode = grailsApplication.config.openboxes.locale.defaultCurrencyCode ?: "USD"
        numberFormat.currency = Currency.getInstance(currencyCode)
        numberFormat.maximumFractionDigits = 2
        numberFormat.minimumFractionDigits = 2
        return numberFormat
    }

    def getInventoryAuditDetails(InventoryAuditCommand command) {
        return InventoryAuditDetails.createCriteria().list(max: command.max, offset: command.offset) {
            eq("facility", command.facility)

            if (command.product) {
                'in'("products", command.products)
            }

            if (command.startDate && command.endDate) {
                between("transactionDate", command.startDate, command.endDate)
            }
            else if (command.startDate) {
                gte("transactionDate", command.startDate)
            }
            else if (command.endDate) {
                lte("transactionDate", command.endDate)
            }
        }
    }

    Closure buildInventoryAuditSummaryFilters = { InventoryAuditCommand command ->
        return {
            eq("facility", command.facility)
            if (command.products) {
                'in'("product", command.products)
            }
            if (command.startDate && command.endDate) {
                between("transactionDate", command.startDate, command.endDate)
            } else if (command.startDate) {
                gte("transactionDate", command.startDate)
            } else if (command.endDate) {
                lte("transactionDate", command.endDate)
            }
            ne("varianceTypeCode", VarianceTypeCode.EQUAL)
        }
    }

    def getInventoryAuditSummary(InventoryAuditCommand command) {
        def inventoryAuditFilters = buildInventoryAuditSummaryFilters(command)
        long rollupCallTime = System.currentTimeMillis()
        def results = InventoryAuditRollup.createCriteria().list([max: command.max, offset: command.offset]) {
            projections {
                groupProperty('facility')
                groupProperty('product')
                max('abcClass', 'abcClass')
                sum('quantityAdjusted', 'quantityAdjusted')
                countDistinct('transaction', 'adjustmentsCount')
                max('transactionDate', 'transactionDate')
            }
            inventoryAuditFilters.delegate = delegate
            inventoryAuditFilters.resolveStrategy = Closure.DELEGATE_FIRST
            inventoryAuditFilters()
            order('transactionDate', 'desc')
        }
        log.info("Fetch from inventory-audit-rollup took " + (System.currentTimeMillis() - rollupCallTime) + " ms")


        Integer totalCount = InventoryAuditRollup.createCriteria().get() {
            projections {
                countDistinct("product")
            }
            inventoryAuditFilters.delegate = delegate
            inventoryAuditFilters.resolveStrategy = Closure.DELEGATE_FIRST
            inventoryAuditFilters()
        }

        long inventoryCountTime = System.currentTimeMillis()
        List<Object[]> inventoryCountList = results ? InventoryCount.createCriteria().list {
            projections {
                rowCount()
                groupProperty("product")
            }
            eq("facility", org.pih.warehouse.auth.AuthService.currentLocation)
            inList("product", results.collect { it[1] })
            between("dateRecorded", command.startDate, command.endDate)
        } : []
        Map<String, Long> inventoryCountMap = inventoryCountList.collectEntries { [ (it[1]): it[0] ] }
        log.info("Fetch time for inventory-count call: " + (System.currentTimeMillis() - inventoryCountTime) + " ms")

        // Transform the results to a summary object
        def data = results.collect {

            Location facility = (Location) it[0]
            Product product = (Product) it[1]
            String abcClass = it[2]
            Integer quantityAdjusted = it[3]
            Integer countAdjustments = it[4]

            // FIXME We needed to separate queries since there's not an easy way to get the two values in a single query
            //  at the moment. We created a view for the last counted date for the All Products tab but it's super slow
            //  so it would be best to materialize the last count date at the facility-product level at some point.

            // Inventory value of adjusted quantity
            BigDecimal amountAdjusted = (quantityAdjusted?:0) * (product?.pricePerUnit?:0)

            // Retrieve demand data, which includes currently quantity on hand as well
            def demandData = forecastingService.getDemand(facility, null, product)
            Integer quantityDemanded = demandData.monthlyDemand?:0
            Integer quantityOnHand = demandData.quantityOnHand?:0
            BigDecimal amountOnHand = (quantityOnHand?:0) * (product?.pricePerUnit?:0)

            // Transform response into an inventory audit summary record (one row per facility-product)
            new InventoryAuditSummary(
                    facility: facility,
                    product: product,
                    countAdjustments: countAdjustments,
                    countCycleCounts: inventoryCountMap[product],
                    lastCounted: null, // Last counted is sometimes expected to be an expensive call, and is calculated separately
                    quantityAdjusted: quantityAdjusted,
                    amountAdjusted: amountAdjusted,
                    quantityDemanded: quantityDemanded,
                    quantityOnHand: quantityOnHand,
                    amountOnHand: amountOnHand,
                    abcClass: abcClass
            )
        }
        return new PaginatedList<InventoryAuditSummary>(data, totalCount)
    }

    /**
     * Fetch the count of distinct products that have been inventoried in the given time range.
     * "Inventoried" means any operation that performs a full quantity count for the product.
     */
    Map getProductsInventoried(IndicatorApiCommand command) {
        NumberData numberData = numberDataService.getItemsInventoriedInRange(
                command.facility, command.startDate, command.endDate)

        return [
                name  : "productsInventoried",
                value : numberData?.number?.intValue() ?: 0,
                type  : TileType.SINGLE.toString(),
        ]
    }

    /**
     * Fetch the percentage of accurate counts (ie counts with no quantity variance) within the given time range.
     * Each count is on a single product and a product can be counted multiple times within the given time range.
     *
     * The quantity variance for a single count represents the sum of quantity discrepancies across all bins + lots
     * of the product. As such, even if there were multiple quantity discrepancies in the count, they might not result
     * in a quantity variance if the discrepancies cancel each other out.
     *
     * For example, a product with two bins was counted:
     * - Bin 1 had quantity 10 but 15 was counted -> +5 discrepancy
     * - Bin 2 had quantity 30 but 25 was counted -> -5 discrepancy
     *
     * Then the total variance for the count would be 5 (from bin 1) - 5 (from bin 2) == 0. So from the perspective
     * of inventory accuracy, this would be an accurate count, even though there were discrepancies.
     */
    Map getInventoryAccuracy(IndicatorApiCommand command) {
        List<Integer> results = CycleCountProductSummary.createCriteria().list {
            projections {
                property('quantityVariance')
            }
            eq('facility', command.facility)

            if (command.startDate) {
                ge("transactionDate", command.startDate)
            }
            if (command.endDate) {
                le("transactionDate", command.endDate)
            }
        } as List<Integer>

        Integer accurateCount = results.count { it == null || it == 0 } as Integer
        Integer totalCount = results.size()

        InventoryAccuracyResult accuracyResult = new InventoryAccuracyResult(
                accurateCount: accurateCount,
                totalCount: totalCount
        )

        return [
                name : "inventoryAccuracy",
                firstValue  : accuracyResult.accuracyPercentage,
                secondValue : totalCount,
                type        : TileType.DOUBLE.toString(),
        ]
    }

    Map getInventoryShrinkage(IndicatorApiCommand command) {
        List<Object[]> results = InventoryAuditDetails.createCriteria().list {
            projections {
                groupProperty("product")
                groupProperty("facility")
                sum("quantityAdjusted", "quantitySum")
                property("pricePerUnit", "unitPrice")
            }
            eq("facility", command.facility)

            if (command.startDate) {
                ge("transactionDate", command.startDate)
            }
            if (command.endDate) {
                le("transactionDate", command.endDate)
            }
        } as List<Object[]>

        List<InventoryShrinkageResult> inventoryShrinkageResults = results.collect {
            new InventoryShrinkageResult(
                    product     : it[0],
                    facility    : it[1],
                    quantitySum : it[2],
                    unitPrice   : it[3]
            )
        }

        List<InventoryShrinkageResult> negativeResults = inventoryShrinkageResults.findAll { it.totalAdjustmentNegative }

        int productCount = negativeResults.size()

        BigDecimal totalLoss = negativeResults.sum { it.getTotalLoss() } ?: 0

        return [
                name        : "inventoryShrinkage",
                firstValue  : productCount,
                secondValue : totalLoss.abs(),
                type        : TileType.DOUBLE.toString(),
        ]
    }

    Integer calculateBalance(List<TransactionEntry> transactionEntries, Integer balance) {
        List<TransactionEntry> credits = getCreditTransactionEntries(transactionEntries)
        List<TransactionEntry> debits = getDebitTransactionEntries(transactionEntries)
        Integer quantityFromCredits = credits.sum { Math.abs(it.quantity) } as Integer ?: 0
        Integer quantityFromDebits = debits.sum { Math.abs(it.quantity) } as Integer ?: 0

        return balance - quantityFromCredits + Math.abs(quantityFromDebits)
    }

    List<TransactionEntry> getCreditTransactionEntries(List<TransactionEntry> transactionEntries) {
        return transactionEntries.findAll { isTransactionEntryCredit(it) }
    }

    List<TransactionEntry> getDebitTransactionEntries(List<TransactionEntry> transactionEntries) {
        return transactionEntries.findAll { isTransactionEntryDebit(it) }
    }

    Boolean isTransactionEntryDebit(TransactionEntry transactionEntry) {
        return transactionEntry.transaction.transactionType.transactionCode == TransactionCode.DEBIT ||
                (transactionEntry.transaction.transactionType.transactionCode == TransactionCode.CREDIT && transactionEntry.quantity < 0)
    }

    Boolean isTransactionEntryCredit(TransactionEntry transactionEntry) {
        return transactionEntry.transaction.transactionType.transactionCode == TransactionCode.CREDIT && transactionEntry.quantity > 0
    }

    private List<TransactionEntry> getFilteredTransactionEntries(
            List<TransactionCode> transactionCodes,
            Date startDate,
            Date endDate,
            List<Category> categories,
            List<Tag> tagsList,
            List<ProductCatalog> catalogsList,
            Location location,
            List<Product> products,
            String orderBy,
            String sortOrder = "desc"
    ) {
        return TransactionEntry.createCriteria().list {
            inventoryItem {
                if (products) {
                    'in'('product', products)
                }
                product {
                    if (categories) {
                        'in'('category', categories)
                    }

                    if (tagsList) {
                        tags {
                            'in'("id", tagsList.id)
                        }
                    }

                    if (catalogsList) {
                        productCatalogItems {
                            productCatalog {
                                'in'("id", catalogsList*.id)
                            }
                        }
                    }
                }
            }
            transaction {
                if (transactionCodes) {
                    transactionType {
                        'in'('transactionCode', transactionCodes)
                    }
                }

                if (startDate) {
                    gt('transactionDate', startDate)
                }

                if (endDate) {
                    lt('transactionDate', endDate)
                }

                if (location) {
                    inventory {
                        eq('warehouse', location)
                    }
                }

                if (orderBy && sortOrder) {
                    order(orderBy, sortOrder)
                }
            }
        } as List<TransactionEntry>
    }

    private List<TransactionEntry> getFilteredTransactionEntries(List<TransactionCode> transactionCodes, Date startDate, Date endDate, Location location, Product product, String orderBy, String sortOrder = "desc") {
        List<Product> products = product ? [product] : null
        return getFilteredTransactionEntries(transactionCodes, startDate, endDate, null, null, null, location, products, orderBy, sortOrder)
    }

    /**
     * The conditions on a product (aliased p) for the transaction report's product filters. Each filter that's set
     * must match. Its parameters are set by setProductFilterParameters.
     */
    private static String getProductFilterConditions(List<Category> categories,
                                                     List<Tag> tags,
                                                     List<ProductCatalog> catalogs,
                                                     List<Product> products) {
        return """
            ${categories ? "AND p.category_id IN (:categoryIds)" : ""}
            ${products ? "AND p.id IN (:productIds)" : ""}
            ${tags ? "AND EXISTS (SELECT 1 FROM product_tag pt WHERE pt.product_id = p.id AND pt.tag_id IN (:tagIds))" : ""}
            ${catalogs ? """AND EXISTS (SELECT 1 FROM product_catalog_item pci
                                       WHERE pci.product_id = p.id AND pci.product_catalog_id IN (:catalogIds))""" : ""}
        """
    }

    private static void setProductFilterParameters(SQLQuery sqlQuery,
                                                   List<Category> categories,
                                                   List<Tag> tags,
                                                   List<ProductCatalog> catalogs,
                                                   List<Product> products) {
        if (categories) {
            sqlQuery.setParameterList("categoryIds", categories*.id)
        }
        if (products) {
            sqlQuery.setParameterList("productIds", products*.id)
        }
        if (tags) {
            sqlQuery.setParameterList("tagIds", tags*.id)
        }
        if (catalogs) {
            sqlQuery.setParameterList("catalogIds", catalogs*.id)
        }
    }

    /**
     * A condition that excludes transactions (aliased t) that are one side of an internal transfer: a transfer between
     * two bin locations of the same facility, e.g. a putaway, a stock transfer or a bin replenishment.
     * InventoryService.transferStock records it as a Transfer Out and a Transfer In at the facility, linked by a local
     * transfer. It moves stock without changing the facility's quantity on hand, so it isn't a credit or debit of the
     * facility (OBPIH-7878). A local transfer between two facilities (e.g. from a request) isn't internal.
     */
    private static final String NOT_INTERNAL_TRANSFER_CONDITION = """
            AND NOT EXISTS (SELECT 1 FROM local_transfer lt
                            JOIN transaction other ON other.id = lt.destination_transaction_id
                            WHERE lt.source_transaction_id = t.id AND other.inventory_id = t.inventory_id)
            AND NOT EXISTS (SELECT 1 FROM local_transfer lt
                            JOIN transaction other ON other.id = lt.source_transaction_id
                            WHERE lt.destination_transaction_id = t.id AND other.inventory_id = t.inventory_id)
    """

    /**
     * Sums the credit and debit transactions of each product at a facility over a period, grouped by transaction
     * type. Internal transfers are left out unless includeInternalTransfers is true. The totals are calculated in the database so that we don't need to load the transaction entries into
     * memory (see #6201).
     *
     * @return a row per product and transaction type, with:
     *         - credits: the sum of positive CREDIT quantities
     *         - debits: the sum of DEBIT quantities and negative CREDIT quantities, as a positive number
     *         - backdated_quantity: the net quantity (credits minus debits) of transactions that were created more
     *           than a day after their transaction date
     *         - after_period_quantity: the net quantity of transactions that were created after the period ended, so
     *           that the period's numbers changed after the fact
     *         - negative_debit_entries: the number of DEBIT entries with a negative quantity, which is a data error.
     *           They're counted as debits (by their absolute quantity), while quantity on hand adds them.
     */
    private List<Map> getTransactionReportTotals(Location location,
                                                 List<Category> categories,
                                                 List<Tag> tags,
                                                 List<ProductCatalog> catalogs,
                                                 List<Product> products,
                                                 Date startDate,
                                                 Date endDate,
                                                 Boolean includeInternalTransfers) {
        if (!location?.inventory) {
            return []
        }

        String credit = "tt.transaction_code = 'CREDIT' AND te.quantity > 0"
        String query = """
            SELECT ii.product_id AS product_id,
                   t.transaction_type_id AS transaction_type_id,
                   SUM(CASE WHEN ${credit} THEN te.quantity ELSE 0 END) AS credits,
                   SUM(CASE WHEN ${credit} THEN 0 ELSE ABS(te.quantity) END) AS debits,
                   SUM(CASE WHEN t.date_created IS NULL OR t.date_created <= t.transaction_date + INTERVAL 1 DAY THEN 0
                            WHEN ${credit} THEN te.quantity
                            ELSE -ABS(te.quantity) END) AS backdated_quantity,
                   SUM(CASE WHEN t.date_created IS NULL OR t.date_created < :endDate THEN 0
                            WHEN ${credit} THEN te.quantity
                            ELSE -ABS(te.quantity) END) AS after_period_quantity,
                   SUM(CASE WHEN tt.transaction_code = 'DEBIT' AND te.quantity < 0 THEN 1 ELSE 0 END)
                       AS negative_debit_entries
            FROM transaction t
            JOIN transaction_type tt ON tt.id = t.transaction_type_id
            JOIN transaction_entry te ON te.transaction_id = t.id
            JOIN inventory_item ii ON ii.id = te.inventory_item_id
            JOIN product p ON p.id = ii.product_id
            WHERE t.inventory_id = :inventoryId
            AND tt.transaction_code IN ('CREDIT', 'DEBIT')
            AND t.transaction_date > :startDate
            AND t.transaction_date < :endDate
            ${includeInternalTransfers ? "" : NOT_INTERNAL_TRANSFER_CONDITION}
            ${getProductFilterConditions(categories, tags, catalogs, products)}
            GROUP BY ii.product_id, t.transaction_type_id
        """

        SQLQuery sqlQuery = sessionFactory.currentSession.createSQLQuery(query)
        sqlQuery.addScalar("product_id", StandardBasicTypes.STRING)
                .addScalar("transaction_type_id", StandardBasicTypes.STRING)
                .addScalar("credits", StandardBasicTypes.BIG_DECIMAL)
                .addScalar("debits", StandardBasicTypes.BIG_DECIMAL)
                .addScalar("backdated_quantity", StandardBasicTypes.BIG_DECIMAL)
                .addScalar("after_period_quantity", StandardBasicTypes.BIG_DECIMAL)
                .addScalar("negative_debit_entries", StandardBasicTypes.BIG_DECIMAL)
                .setString("inventoryId", location.inventory.id)
                .setTimestamp("startDate", startDate)
                .setTimestamp("endDate", endDate)
                .setResultTransformer(Criteria.ALIAS_TO_ENTITY_MAP)
        setProductFilterParameters(sqlQuery, categories, tags, catalogs, products)
        return sqlQuery.list()
    }

    /**
     * @return the ids of the given products that match the transaction report's product filters
     */
    private List<String> filterTransactionReportProductIds(Collection<String> productIds,
                                                           List<Category> categories,
                                                           List<Tag> tags,
                                                           List<ProductCatalog> catalogs,
                                                           List<Product> products) {
        if (!productIds) {
            return []
        }
        SQLQuery sqlQuery = sessionFactory.currentSession.createSQLQuery("""
            SELECT p.id FROM product p
            WHERE p.id IN (:candidateIds)
            ${getProductFilterConditions(categories, tags, catalogs, products)}
        """)
        sqlQuery.setParameterList("candidateIds", productIds)
        setProductFilterParameters(sqlQuery, categories, tags, catalogs, products)
        return sqlQuery.list() as List<String>
    }

    /**
     * Calculates the total quantity on hand of each product at a facility at each of the given dates.
     *
     * Each date takes a few seconds at a large facility, mostly reading its transaction history (see
     * ProductAvailabilityService.getQuantityOnHandAtDate), so the dates are calculated at the same time, each on its
     * own database connection and Hibernate session (see calculateTransactionReportBalancesInParallel). Only ids are
     * passed to the other threads, and they return plain totals, so no entity is shared between sessions.
     *
     * @return for each date in the same order, keyed on product id:
     *         - onHand: the total quantity on hand of each product
     *         - expired: the quantity on hand of each product in lots that had expired by the date
     */
    private List<Map<String, Map<String, Integer>>> getQuantityOnHandByProductAtDates(Location location,
                                                                                      List<Product> products,
                                                                                      List<Date> dates) {
        Closure<Map<String, Map<String, Integer>>> getQuantityOnHandByProduct = { Date date ->
            AvailableItemMap availableItems = productAvailabilityService.getQuantityOnHandAtDateAsMap(location, products, date)
            return [onHand: sumQuantityOnHandByProduct(availableItems), expired: sumExpiredQuantityByProduct(availableItems, date)]
        }
        if (!calculateTransactionReportBalancesInParallel) {
            return dates.collect(getQuantityOnHandByProduct)
        }
        // Load the facility's inventory in this session, so the other threads only read its id
        location.inventory?.id
        return GparsService.withPool("TransactionReport", dates.size()) {
            dates.collectParallel { Date date ->
                Transaction.withNewSession { getQuantityOnHandByProduct(date) }
            }
        } as List<Map<String, Map<String, Integer>>>
    }

    /**
     * @return the quantity on hand of each product in lots that had expired by the given date (positive quantities
     *         only), keyed on product id
     */
    private static Map<String, Integer> sumExpiredQuantityByProduct(AvailableItemMap availableItems, Date date) {
        return availableItems.values()
                .findAll { it.quantityOnHand > 0 && it.inventoryItem.expirationDate && it.inventoryItem.expirationDate < date }
                .groupBy { it.inventoryItem.product.id }
                .collectEntries { productId, items -> [(productId): items.sum { it.quantityOnHand } as Integer ?: 0] }
    }

    /**
     * @return the total quantity on hand of each product in the given items, keyed on product id
     */
    private static Map<String, Integer> sumQuantityOnHandByProduct(AvailableItemMap availableItems) {
        return availableItems.values()
                .groupBy { it.inventoryItem.product.id }
                .collectEntries { productId, items -> [(productId): items.sum { it.quantityOnHand } as Integer ?: 0] }
    }

    Map<String, String> getTransactionReportRow(Map data) {
        return [
            "Code": data.productCode,
            "Name": data.name,
            "Display Name": data.displayName,
            "Category": data.categoryName,
            "Unit Cost": data.pricePerUnit,
            "Opening": data.openingBalance,
            "Credits": data.credits,
            "Debits": data.debits,
            "Differences": data.differences,
            "Closing": data.closingBalance,
        ]
    }

    /**
     * The transaction type columns of the CSV download, in this order. Other CREDIT and DEBIT transaction types (e.g.
     * ones an implementation added) follow, by name.
     */
    private static final List<String> CSV_TRANSACTION_TYPE_ORDER = [
            Constants.TRANSFER_IN_TRANSACTION_TYPE_ID,
            Constants.TRANSFER_OUT_TRANSACTION_TYPE_ID,
            Constants.CONSUMPTION_TRANSACTION_TYPE_ID,
            Constants.EXPIRATION_TRANSACTION_TYPE_ID,
            Constants.DAMAGE_TRANSACTION_TYPE_ID,
            Constants.ADJUSTMENT_CREDIT_TRANSACTION_TYPE_ID,
    ]

    /**
     * The column names of the common transaction types in the CSV download, which say what happened to the stock.
     * Other types use their own name.
     */
    private static final Map<String, String> CSV_TRANSACTION_TYPE_COLUMN_NAMES = [
            (Constants.TRANSFER_IN_TRANSACTION_TYPE_ID): "Transferred In",
            (Constants.TRANSFER_OUT_TRANSACTION_TYPE_ID): "Transferred Out",
            (Constants.CONSUMPTION_TRANSACTION_TYPE_ID): "Marked as Consumed",
            (Constants.EXPIRATION_TRANSACTION_TYPE_ID): "Marked as Expired",
            (Constants.DAMAGE_TRANSACTION_TYPE_ID): "Marked as Damaged",
            (Constants.ADJUSTMENT_CREDIT_TRANSACTION_TYPE_ID): "Inventory Adjustment",
    ]

    /**
     * Transaction types that share another type's column in the CSV download: an Adjustment - Debit is in the
     * Adjustment column, so that it has the net of all the adjustments.
     */
    private static final Map<String, String> CSV_MERGED_TRANSACTION_TYPES = [
            (Constants.ADJUSTMENT_DEBIT_TRANSACTION_TYPE_ID): Constants.ADJUSTMENT_CREDIT_TRANSACTION_TYPE_ID,
    ]

    /**
     * A row of the CSV download. Each transaction type has one column with its net quantity: what it added is
     * positive and what it removed is negative. So a row can be summed straight across:
     *
     *   Opening + the transaction type columns + Differences from Backdated Entry = Closing
     *
     * Differences from Backdated Entry is the change that the transactions don't account for, usually from a
     * transaction entered or edited with a date before a stock count, or a count that didn't match the expected stock.
     *
     * With data.includeDataQuality, data check columns follow, for review. They aren't part of the sum:
     *   - Data Check: Quantity Backdated: the part of the transactions that was entered more than a day after its
     *     transaction date. It's already included in the transaction type columns.
     *   - Data Check: Quantity Backdated after Period End: the part of that which was entered after the period ended,
     *     so the period's numbers changed after the fact.
     *   - Data Check: Debit Transaction Entered with Wrong Sign: the number of debit entries with a negative quantity,
     *     a data error. They're counted as debits, but quantity on hand adds them, so the gap shows in Differences
     *     from Backdated Entry.
     *   - Data Check: Expired Stock at Closing: the quantity at closing in lots that had expired by then
     *
     * @param data.typeTotals the credits and debits of each transaction type, keyed on transaction type id
     * @param data.availableTransactionTypes the CREDIT and DEBIT transaction types, which each get a column
     */
    Map<String, Object> getTransactionReportDetailedRow(Map data) {
        Map<String, Map> typeTotals = data.typeTotals ?: [:]
        // Credits are positive, and debits (including negative credits) are negative
        Closure<Integer> net = { String typeId ->
            Map totals = typeTotals[typeId]
            return ((totals?.credits ?: 0) - (totals?.debits ?: 0)) as Integer
        }
        Closure<String> columnName = { TransactionType type ->
            CSV_TRANSACTION_TYPE_COLUMN_NAMES[type.id] ?: LocalizationUtil.getLocalizedString(type.name)
        }
        Closure<Integer> position = { TransactionType type ->
            int index = CSV_TRANSACTION_TYPE_ORDER.indexOf(type.id)
            return index >= 0 ? index : CSV_TRANSACTION_TYPE_ORDER.size()
        }

        List<TransactionType> types = data.availableTransactionTypes as List<TransactionType>
        Set<String> typeIds = types*.id as Set
        // A type only shares another type's column if that type has one
        Closure<Boolean> isMerged = { TransactionType type -> typeIds.contains(CSV_MERGED_TRANSACTION_TYPES[type.id]) }
        List<TransactionType> columnTypes = types.findAll { !isMerged(it) }
                .sort { TransactionType a, TransactionType b -> position(a) <=> position(b) ?: columnName(a) <=> columnName(b) }

        Map<String, Object> row = [
            "Code": data.productCode,
            "Name": data.name,
            "Product Family": data.productFamilyName,
            "Display Name": data.displayName,
            "Category": data.categoryName,
            "Formulary": data.formulary,
            "Tag": data.tag,
            "Unit Cost": data.pricePerUnit,
            "Opening": data.openingBalance,
        ]
        columnTypes.each { TransactionType type ->
            List<String> mergedTypeIds = types.findAll { isMerged(it) && CSV_MERGED_TRANSACTION_TYPES[it.id] == type.id }*.id
            row[columnName(type)] = ([type.id] + mergedTypeIds).sum { String typeId -> net(typeId) }
        }

        row += [
                "Differences from Backdated Entry": data.differences,
                "Closing": data.closingBalance,
        ]
        if (data.includeDataQuality) {
            row += [
                    "Data Check: Quantity Backdated": data.backdatedQuantity ?: 0,
                    "Data Check: Quantity Backdated after Period End": data.afterPeriodQuantity ?: 0,
                    "Data Check: Debit Transaction Entered with Wrong Sign": data.negativeDebitEntries ?: 0,
                    "Data Check: Expired Stock at Closing": data.expiredAtClosing ?: 0,
            ]
        }
        return row
    }

    @Transactional(readOnly = true)
    List<Object> getTransactionReport(Location location,
                                      List<Category> categories,
                                      List<Tag> tagsList,
                                      List<ProductCatalog> catalogsList,
                                      List<Product> productList,
                                      Date startDate,
                                      Date endDate,
                                      Boolean includeDetails,
                                      Boolean includeProductsWithNoActivity = false,
                                      Boolean includeInternalTransfers = false,
                                      Boolean includeDataQuality = false) {

        List<TransactionCode> adjustmentTransactionCodes = [
                TransactionCode.CREDIT,
                TransactionCode.DEBIT
        ]

        // The credits and debits of each product between startDate and endDate, by transaction type
        Map<String, List<Map>> totalsByProduct = getTransactionReportTotals(
                location,
                categories,
                tagsList,
                catalogsList,
                productList,
                startDate,
                endDate,
                includeInternalTransfers
        ).groupBy { it.product_id }

        // Quantity on hand of each product at the startDate (opening balance) and endDate (closing balance), for all
        // products at the facility (or the selected products), so that products with stock but no credits or debits
        // in the period are included too
        List<Map<String, Map<String, Integer>>> balancesByProduct = getQuantityOnHandByProductAtDates(
                location, productList ?: [], [startDate, endDate.before(new Date()) ? endDate : new Date()])
        Map<String, Integer> openingBalanceByProduct = balancesByProduct[0].onHand
        Map<String, Integer> closingBalanceByProduct = balancesByProduct[1].onHand
        Map<String, Integer> expiredAtClosingByProduct = balancesByProduct[1].expired

        // The report includes every product that matches the filters and had stock at the start or end of the period,
        // or a credit or debit during it. A product whose stock was counted during the period has either stock or a
        // difference, so it's included too.
        Set<String> productIds = totalsByProduct.keySet() + openingBalanceByProduct.keySet() + closingBalanceByProduct.keySet()
        List<Product> products = Product.getAll(filterTransactionReportProductIds(
                productIds, categories, tagsList, catalogsList, productList)).sort { it.productCode }

        // AvailableTransactionTypes are only used in case of generating CSV. The CSV file should contain
        // additional information about the product and the quantities should be grouped by transaction types
        // (greater granularity)
        List<TransactionType> availableTransactionTypes = includeDetails
                ? TransactionType.createCriteria().list {
                    'in'("transactionCode", adjustmentTransactionCodes)
                }
                : []

        // Additional calculation info:
        // 1. CREDITS = transaction entries in relation with transactions that are CREDIT type
        // and the quantity of that transaction entry is greater than 0
        // 2. DEBITS = transaction entries in relation with transaction that are DEBIT type
        // and transaction that are CREDIT type, but with quantity lower than 0
        return products.findResults { Product key ->
            List<Map> totals = totalsByProduct[key.id] ?: []
            Integer openingBalance = openingBalanceByProduct[key.id] ?: 0
            Integer closingBalance = closingBalanceByProduct[key.id] ?: 0
            Integer credits = totals.sum { it.credits } as Integer ?: 0
            Integer debits = totals.sum { it.debits } as Integer ?: 0
            // The change in quantity on hand that credits and debits don't account for. Counts (e.g. product
            // inventory and baseline transactions) set quantity on hand instead of adding to it, so this is the
            // total difference between what was counted and the balance before each count.
            Integer differences = closingBalance - openingBalance - credits + debits

            // No activity: the quantity on hand didn't change, and nothing was added or removed
            if (!includeProductsWithNoActivity && !credits && !debits && !differences) {
                return null
            }

            if (includeDetails) {
                return getTransactionReportDetailedRow(
                        productCode: key.productCode,
                        name: key.name,
                        productFamilyName: key.productFamily?.name ?: '',
                        displayName: key.displayName ?: '',
                        categoryName: key.category.name,
                        formulary: key.productCatalogsToString(),
                        tag: key.tagsToString(),
                        pricePerUnit: key.pricePerUnit ?: '',
                        openingBalance: openingBalance,
                        credits: credits,
                        debits: debits,
                        differences: differences,
                        closingBalance: closingBalance,
                        typeTotals: totals.collectEntries {
                            [(it.transaction_type_id): [credits: it.credits as Integer, debits: it.debits as Integer]]
                        },
                        availableTransactionTypes: availableTransactionTypes,
                        includeDataQuality: includeDataQuality,
                        backdatedQuantity: totals.sum { it.backdated_quantity } as Integer ?: 0,
                        afterPeriodQuantity: totals.sum { it.after_period_quantity } as Integer ?: 0,
                        negativeDebitEntries: totals.sum { it.negative_debit_entries } as Integer ?: 0,
                        expiredAtClosing: expiredAtClosingByProduct[key.id] ?: 0,
                )
            }

            return getTransactionReportRow(
                    productCode: key.productCode,
                    name: key.name,
                    displayName: key?.displayName ?: '',
                    categoryName: key.category.name,
                    pricePerUnit: key.pricePerUnit ?: '',
                    openingBalance: openingBalance,
                    credits: credits,
                    debits: debits,
                    differences: differences,
                    closingBalance: closingBalance
            )
        }
    }

    /**
     * Finds the document that each transaction came from (a request, shipment or order), like the stock card's
     * reference column. Loaded with one query so that the transactions' associations aren't loaded one at a time.
     *
     * @return the reference of each transaction that has one, keyed by transaction id, with:
     *         - type: REQUISITION, SHIPMENT or ORDER
     *         - typeName: the order type, for orders (e.g. Putaway)
     *         - number: the request, shipment or order number
     *         - url: the page of the document, relative to the context path
     */
    Map<String, Map> getTransactionReferences(List<String> transactionIds) {
        if (!transactionIds) {
            return [:]
        }
        List<Object[]> rows = Transaction.executeQuery("""
            SELECT t.id, requisition.id, requisition.requestNumber,
                   incomingShipment.id, incomingShipment.shipmentNumber,
                   outgoingShipment.id, outgoingShipment.shipmentNumber,
                   o.id, o.orderNumber, orderType.name, orderType.code, orderType.orderTypeCode
            FROM Transaction t
            LEFT JOIN t.requisition requisition
            LEFT JOIN t.incomingShipment incomingShipment
            LEFT JOIN t.outgoingShipment outgoingShipment
            LEFT JOIN t.order o
            LEFT JOIN o.orderType orderType
            WHERE t.id IN (:transactionIds)
        """, [transactionIds: transactionIds])

        Locale locale = localizationService.getCurrentLocale()
        return rows.collectEntries { Object[] row ->
            String requisitionId = row[1], shipmentId = row[3] ?: row[5], orderId = row[7]
            Map reference = null
            // Same order as the stock card: a shipment that was requested shows the request
            if (requisitionId) {
                reference = [type: "REQUISITION", number: row[2], url: "/stockMovement/show/${requisitionId}"]
            } else if (shipmentId) {
                reference = [type: "SHIPMENT", number: row[4] ?: row[6], url: "/shipment/showDetails/${shipmentId}"]
            } else if (orderId) {
                // Stock transfers and bin replenishments have their own page, but putaways use the order page
                boolean isStockTransfer = row[11] == OrderTypeCode.TRANSFER_ORDER && row[10] != Constants.PUTAWAY_ORDER
                reference = [
                        type: "ORDER",
                        typeName: row[9] ? LocalizationUtil.getLocalizedString(row[9] as String, locale) : null,
                        number: row[8],
                        url: isStockTransfer ? "/stockTransfer/show/${orderId}" : "/order/show/${orderId}",
                ]
            }
            return reference ? [(row[0]): reference] : [:]
        }
    }

    /**
     * @return the ids of the given transactions that are one side of an internal transfer (see
     *         NOT_INTERNAL_TRANSFER_CONDITION), and of the other side
     */
    Set<String> getInternalTransferTransactionIds(List<String> transactionIds) {
        if (!transactionIds) {
            return [] as Set
        }
        List<Object[]> rows = LocalTransfer.executeQuery("""
            SELECT source.id, destination.id
            FROM LocalTransfer lt
            JOIN lt.sourceTransaction source
            JOIN lt.destinationTransaction destination
            WHERE source.inventory = destination.inventory
            AND (source.id IN (:transactionIds) OR destination.id IN (:transactionIds))
        """, [transactionIds: transactionIds])
        return rows.collectMany { Object[] row -> row as List<String> } as Set<String>
    }

    /**
     * A lot and bin location of a product, for following the quantity of each in the transaction report details.
     */
    private static class StockKey {
        String id
        String lotNumber
        String expirationDate
        String binLocationName

        StockKey(InventoryItem inventoryItem, Location binLocation) {
            id = "${inventoryItem?.id}:${binLocation?.id}"
            lotNumber = inventoryItem?.lotNumber
            expirationDate = formatExpirationDate(inventoryItem)
            binLocationName = binLocation?.name
        }
    }

    /**
     * @return the expiration date of a lot, as a date without a time, or null if it has none
     */
    private static String formatExpirationDate(InventoryItem inventoryItem) {
        return inventoryItem?.expirationDate ? JavaUtilDateFormatter.formatAsDate(inventoryItem.expirationDate) : null
    }

    private static boolean isCountTransaction(Transaction transaction) {
        return transaction.transactionType.transactionCode == TransactionCode.PRODUCT_INVENTORY
    }

    /**
     * A "ghost" row in the transaction report details: a change in quantity on hand that no transaction recorded.
     * It has no date or time, because we don't know when the change happened, only where it was found (e.g. by the
     * count after it). Its position in the list places it.
     */
    private static Map getUnrecordedChangeRow(Integer quantityChange, Integer balance,
                                              String transactionCode = "UNRECORDED_CHANGE") {
        return [
                transactionDate: null,
                transactionTime: null,
                transactionCode: transactionCode,
                transactionTypeName: null,  // The details dialog labels these rows
                quantity       : null,
                quantityChange : quantityChange,
                balance        : balance,
        ]
    }

    List<Object> getTransactionReportModalData(Location location, Product product, Date startDate, Date endDate) {
        List<TransactionCode> adjustmentTransactionCodes = [
                TransactionCode.CREDIT,
                TransactionCode.DEBIT,
        ]

        // Get transaction entries ordered by transaction date that were created between startDate and endDate
        List<TransactionEntry> transactionEntriesWithinDateRange = getFilteredTransactionEntries(
                adjustmentTransactionCodes + TransactionCode.PRODUCT_INVENTORY,
                startDate,
                endDate,
                location,
                product,
                "transactionDate",
                "asc"
        )

        // Calculate items available at the startDate to get quantity on hand for found products
        AvailableItemMap availableItemStartDateMap = productAvailabilityService.getQuantityOnHandAtDateAsMap(
                location,
                [product],
                startDate
        )

        // Calculate items available at the endDate to get quantity on hand for found products
        AvailableItemMap availableItemEndDateMap = productAvailabilityService.getQuantityOnHandAtDateAsMap(
                location,
                [product],
                // EndDate cannot be a date in the future, because of the validation
                // in getQuantityOnHandAtDateAsMap. Current endDate value is endDate + 1,
                // because it's used in that way in the createCriteria (+1 is added in the controller)
                endDate.before(new Date()) ? endDate : new Date()
        )

        // Calculating closing & opening balances for selected product
        Integer openingBalance = availableItemStartDateMap.values().quantityOnHand.sum() ?: 0
        Integer closingBalance = availableItemEndDateMap.values().quantityOnHand.sum() ?: 0

        // Create a list with only opening balance
        List<Object> entries = [
            [
                transactionDate     : JavaUtilDateFormatter.formatAsDate(startDate),
                transactionTime     : JavaUtilDateFormatter.formatAsTime(startDate),
                transactionCode     : "BALANCE_OPENING",
                transactionTypeName : "Opening Balance",
                quantity            : null,
                balance             : openingBalance
            ]
        ]

        // Sort the entries in the order that quantity on hand is calculated in: by transaction date, then by date
        // created. The query only sorts by transaction date, so transactions with the same date could be in any order.
        // A count comes before credits and debits with exactly the same dates, like it does for quantity on hand.
        // The entries of a transaction are sorted by lot number, then bin location, like the difference rows before a
        // count, so that they're always in the same order.
        transactionEntriesWithinDateRange = transactionEntriesWithinDateRange.sort(false) { TransactionEntry a, TransactionEntry b ->
            a.transaction <=> b.transaction ?:
                    !isCountTransaction(a.transaction) <=> !isCountTransaction(b.transaction) ?:
                    a.transaction.id <=> b.transaction.id ?:
                    a.inventoryItem?.lotNumber <=> b.inventoryItem?.lotNumber ?:
                    a.binLocation?.name <=> b.binLocation?.name ?:
                    a.id <=> b.id
        }

        // The quantity of each lot and bin, so that a count's difference can be shown for each lot and bin. Starts with
        // the quantities at the start date and follows the transactions below.
        Map<String, StockKey> stockKeys = [:]
        Map<String, Integer> quantityByStockKey = [:]
        availableItemStartDateMap.values().each { AvailableItem availableItem ->
            StockKey key = new StockKey(availableItem.inventoryItem, availableItem.binLocation)
            stockKeys[key.id] = key
            quantityByStockKey[key.id] = (quantityByStockKey[key.id] ?: 0) + (availableItem.quantityOnHand as Integer)
        }

        List<String> transactionIds = transactionEntriesWithinDateRange*.transaction*.id.unique()
        Map<String, Map> referencesByTransactionId = getTransactionReferences(transactionIds)
        Set<String> internalTransferTransactionIds = getInternalTransferTransactionIds(transactionIds)

        // Add transaction entries to the list that took place within selected time range
        Transaction productInventoryTransaction = null
        transactionEntriesWithinDateRange.each { TransactionEntry it ->
            // The change to the balance (negative for debits), or null for counts, which set the balance instead
            Integer quantityChange = null
            boolean internal = internalTransferTransactionIds.contains(it.transaction.id)
            if (isCountTransaction(it.transaction)) {
                // A product inventory transaction (e.g. an inventory baseline) sets the quantity on hand of each lot
                // and bin of the product to the quantity of its entries, and of every lot and bin it doesn't include
                // to zero. Where the counted quantity differs from the quantity before the count, the change wasn't
                // recorded as a transaction (e.g. a loss, or a transaction that was deleted later), so it's shown as a
                // "ghost" row before the count's entries. These rows add up to the Differences column of the report.
                // Transactions are compared by id: == compares them with compareTo (by date), so a transaction with the
                // same dates would be the same transaction.
                if (productInventoryTransaction?.id != it.transaction.id) {
                    productInventoryTransaction = it.transaction
                    Map<String, Integer> countedQuantityByStockKey = [:]
                    transactionEntriesWithinDateRange.findAll { it.transaction.id == productInventoryTransaction.id }.each { TransactionEntry countEntry ->
                        StockKey key = new StockKey(countEntry.inventoryItem, countEntry.binLocation)
                        stockKeys[key.id] = key
                        countedQuantityByStockKey[key.id] = (countedQuantityByStockKey[key.id] ?: 0) + countEntry.quantity
                    }
                    (quantityByStockKey.keySet() + countedQuantityByStockKey.keySet())
                            .collect { stockKeys[it] }
                            .sort { StockKey a, StockKey b -> a.lotNumber <=> b.lotNumber ?: a.binLocationName <=> b.binLocationName }
                            .each { StockKey key ->
                                Integer difference = (countedQuantityByStockKey[key.id] ?: 0) - (quantityByStockKey[key.id] ?: 0)
                                if (difference) {
                                    openingBalance += difference
                                    entries.add(getUnrecordedChangeRow(difference, openingBalance)
                                            + [lotNumber: key.lotNumber, expirationDate: key.expirationDate,
                                               binLocation: key.binLocationName])
                                }
                            }
                    quantityByStockKey = countedQuantityByStockKey
                }
            } else {
                quantityChange = isTransactionEntryDebit(it) ? -Math.abs(it.quantity) : Math.abs(it.quantity)
                // An internal transfer moves stock between bins, so it changes the quantity of each bin but not the
                // balance of the facility (its Transfer Out and Transfer In cancel out)
                if (!internal) {
                    openingBalance += quantityChange
                }
                StockKey key = new StockKey(it.inventoryItem, it.binLocation)
                stockKeys[key.id] = key
                quantityByStockKey[key.id] = (quantityByStockKey[key.id] ?: 0) + quantityChange
            }

            entries.add([
                    transactionDate: JavaUtilDateFormatter.formatAsDate(it.transaction.transactionDate),
                    transactionTime: JavaUtilDateFormatter.formatAsTime(it.transaction.transactionDate),
                    transactionCode: it.transaction.transactionType.transactionCode.name(),
                    transactionTypeName: LocalizationUtil.getLocalizedString(
                            it.transaction.transactionType.name,
                            localizationService.getCurrentLocale(),
                    ),
                    transactionId: it.transaction.id,
                    transactionNumber: it.transaction.transactionNumber,
                    reference: referencesByTransactionId[it.transaction.id],
                    lotNumber: it.inventoryItem?.lotNumber,
                    expirationDate: formatExpirationDate(it.inventoryItem),
                    binLocation: it.binLocation?.name,
                    quantity: it.quantity,
                    quantityChange: quantityChange,
                    balance: openingBalance,
                    internal: internal,
            ])
        }

        // The transactions should always add up to the closing balance. If they don't, show the rest of the difference
        // instead of hiding it (e.g. a legacy INVENTORY transaction, which only sets the quantity of one lot).
        if (openingBalance != closingBalance) {
            entries.add(getUnrecordedChangeRow(closingBalance - openingBalance, closingBalance, "UNRECONCILED"))
        }

        // Add closing balance as a last element
        entries.add([
            transactionDate     : JavaUtilDateFormatter.formatAsDate(endDate - 1),
            transactionTime     : JavaUtilDateFormatter.formatAsTime(endDate),
            transactionCode     : "BALANCE_CLOSING",
            transactionTypeName : "Closing Balance",
            quantity            : null,
            balance             : closingBalance
        ])

        return entries
    }
}
