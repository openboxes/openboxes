package org.pih.warehouse.api.regression.obaf.mobile

import grails.util.GrailsWebMockUtil
import grails.validation.ValidationException
import groovy.json.JsonSlurper
import org.grails.web.servlet.mvc.GrailsWebRequest
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.web.context.request.RequestContextHolder
import spock.lang.Unroll

import org.pih.warehouse.api.AvailableItem
import org.pih.warehouse.api.MobileProductApiController
import org.pih.warehouse.api.PutawayApiController
import org.pih.warehouse.api.SearchService
import org.pih.warehouse.api.regression.obaf.events.support.ObafEventsIntegrationSpec
import org.pih.warehouse.api.regression.obaf.events.support.RecordingMailService
import org.pih.warehouse.api.regression.support.RegressionRoleFixtures
import org.pih.warehouse.core.Constants
import org.pih.warehouse.core.Document
import org.pih.warehouse.core.Location
import org.pih.warehouse.core.RoleType
import org.pih.warehouse.core.User
import org.pih.warehouse.inventory.InventoryItem
import org.pih.warehouse.inventory.InventoryLevel
import org.pih.warehouse.inventory.Transaction
import org.pih.warehouse.order.Order
import org.pih.warehouse.order.OrderStatus
import org.pih.warehouse.product.Product
import org.pih.warehouse.product.ProductLookupResolver
import org.pih.warehouse.product.ProductService
import org.pih.warehouse.requisition.Requisition
import org.pih.warehouse.shipping.Container
import org.pih.warehouse.shipping.ContainerType
import org.pih.warehouse.shipping.Shipment

/**
 * The services behind OBAF's mobile API, called in-process (the HTTP contract, the app's
 * expectations and the status codes are in api.regression.mobile):
 * SearchService.globalSearch (the Scan screen), ProductService.getProduct / searchProducts (product
 * lookups and the scan search), MobileProductApiController.details (images, stock summary) and
 * updateIdentifier (UPC rules, notification), and the mobile putaway listing.
 */
class MobileServicesIntegrationSpec extends ObafEventsIntegrationSpec {

    static final Date SOON = new Date() + 120

    @Autowired
    SearchService searchService

    @Autowired
    ProductService productService

    @Autowired
    ProductLookupResolver productLookupResolver

    /** globalSearch as the Scan screen calls it: the session facility bound as the current location. */
    Object scan(String depotId, String identifier) {
        return tx {
            authService.setCurrentLocation(depotId ? Location.get(depotId) : null)
            try {
                Object o = searchService.globalSearch(identifier)
                o instanceof AvailableItem ? [type: 'AvailableItem', id: o.inventoryItem?.id, bin: o.binLocation?.id] :
                        o ? [type: o.getClass().simpleName.replaceAll(/_\$\$.*/, ''), id: o.id] : null
            } finally {
                authService.setCurrentLocation(null)
            }
        }
    }

    // ------------------------------------------------------------------ SearchService.globalSearch

    void 'globalSearch resolves a #kind by its number'() {
        given:
        String facility = depot('MS-GS')
        Map fixture = make.call(this, facility) as Map

        expect:
        scan(facility, fixture.identifier as String) == [type: kind, id: fixture.id]

        where:
        kind          | make
        'Product'     | { s, d -> String p = s.product('GSP'); [id: p, identifier: s.tx { Product.get(p).productCode }] }
        'Location'    | { s, d -> String b = s.bin(d, 'GSB'); [id: b, identifier: s.tx { Location.get(b).locationNumber }] }
        'Requisition' | { s, d -> String r = s.requisition(d, [[productId: s.product('GSR'), quantity: 1]]); [id: r, identifier: s.tx { Requisition.get(r).requestNumber }] }
        'Shipment'    | { s, d -> String sh = s.inboundShipment(d, [[productId: s.product('GSS'), quantity: 1, lotNumber: "GS-${s.uid()}"]]); [id: sh, identifier: s.tx { Shipment.get(sh).shipmentNumber }] }
        'Container'   | { s, d -> s.container(d) }
        'Order'       | { s, d -> s.putawayOrderFixture(d) }
        'Transaction' | { s, d -> s.numberedTransaction(d) }
        'InventoryItem' | { s, d -> String p = s.product('GSL'); String lot = "GSL-${s.uid()}"; s.tx { new InventoryItem(product: Product.get(p), lotNumber: lot).save(flush: true, failOnError: true) }; [id: s.lotId(p, lot), identifier: lot] }
    }

    Map container(String dc) {
        String sh = inboundShipment(dc, [[productId: product('GSC'), quantity: 1, lotNumber: "GSC-${uid()}"]])
        String n = "LPN-GS-${uid()}"
        String id = tx {
            Shipment s = Shipment.get(sh)
            Container c = new Container(name: n, containerNumber: n, containerType: ContainerType.get(Constants.PALLET_CONTAINER_TYPE_ID))
            s.addToContainers(c)
            s.save(flush: true, failOnError: true)
            c.id
        } as String
        return [id: id, identifier: n]
    }

    Map putawayOrderFixture(String dc) {
        String from = bin(dc, 'GSF')
        String to = bin(dc, 'GST')
        String p = product('GSO')
        stock(dc, p, [[from, 2, 'GSO', SOON]])
        String orderId = putawayOrder(dc, p, 'GSO', 1, from, to).orderId
        return [id: orderId, identifier: tx { Order.get(orderId).orderNumber }]
    }

    Map numberedTransaction(String dc) {
        String b = bin(dc, 'GSX')
        stock(dc, product('GSX'), [[b, 1, 'GSX', SOON]])
        String n = "LT${uid()}"
        String id = tx {
            Transaction t = Transaction.findAllByInventory(Location.get(dc).inventory)[0]
            t.transactionNumber = n
            t.save(flush: true, failOnError: true)
            t.id
        } as String
        return [id: id, identifier: n]
    }

    void 'globalSearch: a product code wins over a bin with the same number; nothing matching, or no identifier, is null'() {
        given:
        String dc = depot('MS-PREC')
        String p = product('PREC')
        String code = tx { Product.get(p).productCode } as String
        String b = bin(dc, 'PREC')
        tx { Location l = Location.get(b); l.locationNumber = code; l.save(flush: true, failOnError: true) }

        expect:
        scan(dc, code) == [type: 'Product', id: p]
        scan(dc, "NOTHING-${uid()}") == null
        scan(dc, null) == null
        scan(dc, '') == null
    }

    void 'characterization: today a lot resolves to its InventoryItem whether it sits in one bin or several'() {
        given:
        String dc = depot('MS-LOTN')
        String b1 = bin(dc, 'LOTA')
        String b2 = bin(dc, 'LOTB')
        String p = product('LOTN')
        String one = "LOTO-${uid()}"
        String two = "LOTT-${uid()}"
        stock(dc, p, [[b1, 5, one, SOON], [b1, 2, two, SOON], [b2, 3, two, SOON]])

        expect:
        scan(dc, one) == [type: 'InventoryItem', id: lotId(p, one)]
        scan(dc, two) == [type: 'InventoryItem', id: lotId(p, two)]
    }

    void 'characterization: with no current location, anything that is not a product code fails (null.get())'() {
        given:
        String dc = depot('MS-NOLOC')
        String b = bin(dc, 'NOLOC')
        String number = tx { Location.get(b).locationNumber } as String

        when:
        scan(null, number)

        then:
        thrown(NullPointerException)
    }

    // ------------------------------------------------------------------ ProductService

    void 'getProduct finds a product by id or by code; an unknown one is ObjectNotFoundException (the API\'s 404)'() {
        given:
        String p = product('GETP')
        String code = tx { Product.get(p).productCode } as String

        expect:
        tx { productService.getProduct(p).id } == p
        tx { productService.getProduct(code).id } == p

        when:
        tx { productService.getProduct("NONE-${uid()}") }

        then:
        thrown(org.hibernate.ObjectNotFoundException)
    }

    void 'characterization: the scan search (searchProducts with one term) matches codes and UPCs by PREFIX, so a scanned code also returns longer codes'() {
        given:
        String base = "SCN${uid()}"
        String exact = product('X')
        String longer = product('Y')
        String byUpc = product('Z')
        tx {
            Product.get(exact).productCode = base
            Product.get(longer).productCode = "${base}0"
            Product.get(byUpc).upc = "${base}9"
            [exact, longer, byUpc].each { Product.get(it).save(flush: true, failOnError: true) }
        }

        when:
        List<String> found = tx { productService.searchProducts([base] as String[], [])*.id.unique() } as List<String>

        then:
        found as Set == [exact, longer, byUpc] as Set
    }

    /** A product with exactly this code, named so that no name match can stand in for a code match. */
    String productWithCode(String code) {
        String id = product('WS')
        tx {
            Product p = Product.get(id)
            p.productCode = code
            p.name = "Spacing fixture ${uid()}".toString()
            p.save(flush: true, failOnError: true)
        }
        return id
    }

    /** Which of the given fixture products searchProducts returns for one term. */
    Set<String> searchedAmong(String term, Map<String, String> fixtures, boolean matchCodeAnywhere = false) {
        Set<String> found = tx {
            (matchCodeAnywhere ? productService.searchProducts([term] as String[], [], false, true) :
                    productService.searchProducts([term] as String[], []))*.id as Set<String>
        } as Set<String>
        return fixtures.findAll { k, v -> found.contains(v) }.keySet()
    }

    @Unroll
    void 'searchProducts finds a product code whatever its spacing and letter case (#label)'() {
        given:
        String n = uid()
        Map<String, String> fixtures = [twoSpace: productWithCode("TL  ${n}Y"), oneSpace: productWithCode("DDE ${n}"),
                                        noSpace : productWithCode("${n}7")]

        expect:
        searchedAmong(term(n) as String, fixtures) == expected as Set

        where:
        label                       | term                                  | expected
        'exact, as stored'          | { String k -> "TL  ${k}Y" }           | ['twoSpace']
        'one space for two'         | { String k -> "TL ${k}Y" }            | ['twoSpace']
        'no space'                  | { String k -> "TL${k}Y" }             | ['twoSpace']
        'lower case'                | { String k -> "tl  ${k.toLowerCase()}y" } | ['twoSpace']
        'a prefix, one space'       | { String k -> "TL ${k}" }             | ['twoSpace']
        'three-letter prefix'       | { String k -> "DDE ${k}" }            | ['oneSpace']
        'three-letter, no space'    | { String k -> "DDE${k}" }             | ['oneSpace']
        'plain number'              | { String k -> "${k}7" }               | ['noSpace']
        'another prefix'            | { String k -> "ZZ ${k}Y" }            | []
    }

    void 'searchProducts finds a product code typed without its prefix only with matchCodeAnywhere (the mobile search fallback)'() {
        given:
        String n = uid()
        Map<String, String> fixtures = [twoSpace: productWithCode("TL  ${n}Y"), oneSpace: productWithCode("DDE ${n}")]

        expect: 'the web callers keep prefix matching on the code'
        searchedAmong("${n}Y", fixtures).isEmpty()

        and: 'the mobile search matches anywhere in the code with spaces removed'
        searchedAmong("${n}Y", fixtures, true) == ['twoSpace'] as Set
        searchedAmong(n, fixtures, true) == ['twoSpace', 'oneSpace'] as Set
    }

    // ------------------------------------------------------------------ ProductLookupResolver (OBLS-1100)

    /** A full printed part number, with the slash and space real labels carry. */
    static String partNumber() {
        return "370V/GRO ${uid()}".toString()
    }

    /** Sets the identifier of the product's facility-level inventory level in the depot (creating the level). */
    void identify(String depotId, String productId, String identifier) {
        tx {
            new InventoryLevel(inventory: Location.get(depotId).inventory, product: Product.get(productId), identifier: identifier)
                    .save(flush: true, failOnError: true)
        }
    }

    void setUpc(String productId, String upc) {
        tx {
            Product p = Product.get(productId)
            p.upc = upc
            p.save(flush: true, failOnError: true)
        }
    }

    /** Runs the closure with the depot bound as the current location, as SecurityInterceptor binds the session facility. */
    Object inFacility(String depotId, Closure closure) {
        return tx {
            authService.setCurrentLocation(depotId ? Location.get(depotId) : null)
            try {
                return closure.call()
            } finally {
                authService.setCurrentLocation(null)
            }
        }
    }

    List<String> lookup(String code, String depotId) {
        return inFacility(depotId) { productLookupResolver.lookupProductsByTerm(code)*.id } as List<String>
    }

    void 'lookup: a product is identified exactly by its code, its upc or its inventory level identifier in the facility'() {
        given:
        String dc = depot('LK')
        String p = product('LK')
        String code = tx { Product.get(p).productCode } as String
        String upc = "UPC${uid()}"
        String part = partNumber()
        setUpc(p, upc)
        identify(dc, p, part)

        expect:
        lookup(code, dc) == [p]
        lookup(upc, dc) == [p]
        lookup(part, dc) == [p]

        and: 'surrounding whitespace and letter case do not matter'
        lookup("  ${part.toLowerCase()} ".toString(), dc) == [p]

        and: 'only exact values match, unlike the prefix search'
        lookup(code.substring(0, code.length() - 1), dc) == []
        lookup(part.substring(0, part.length() - 1), dc) == []

        and: 'nothing matching, or no code, is an empty list'
        lookup("NOTHING-${uid()}".toString(), dc) == []
        lookup(null, dc) == []
        lookup('  ', dc) == []
    }

    void 'lookup: an inventory level identifier only identifies its product in its own facility'() {
        given:
        String nashville = depot('LK-NSH')
        String other = depot('LK-OTH')
        String p = product('LKF')
        String part = partNumber()
        identify(nashville, p, part)

        expect:
        lookup(part, nashville) == [p]
        lookup(part, other) == []
        lookup(part, null) == []
    }

    void 'lookup: matches come in priority order (code, identifier, upc), and a upc shared by products returns them all'() {
        given:
        String dc = depot('LK-PRI')
        String byCode = product('LKA')
        String byIdentifier = product('LKB')
        String byUpc1 = product('LKC')
        String byUpc2 = product('LKD')
        String value = tx { Product.get(byCode).productCode } as String
        identify(dc, byIdentifier, value)
        setUpc(byUpc1, value)
        setUpc(byUpc2, value)

        when:
        List<String> found = lookup(value, dc)

        then:
        found.size() == 4
        found[0] == byCode
        found[1] == byIdentifier
        and: 'products sharing the upc are ordered by product code'
        found[2..3] == tx { [Product.get(byUpc1), Product.get(byUpc2)].sort { it.productCode }*.id }

        and:
        inFacility(dc) { productLookupResolver.lookupProductByTerm(value).id } == byCode
    }

    void 'globalSearch resolves a full printed part number (an inventory level identifier) to its product'() {
        given:
        String dc = depot('LK-GS')
        String p = product('LKG')
        String part = partNumber()
        identify(dc, p, part)

        expect:
        scan(dc, part) == [type: 'Product', id: p]
    }

    // ------------------------------------------------------------------ MobileProductApiController (in-process)

    Map call(String action, Map params, String json = null, String username = 'admin', String facility = null) {
        GrailsWebRequest web = GrailsWebMockUtil.bindMockWebRequest(grails.util.Holders.applicationContext)
        try {
            web.currentRequest.method = json != null ? 'PUT' : 'GET'
            if (json != null) {
                web.currentRequest.contentType = 'application/json'
                web.currentRequest.characterEncoding = 'UTF-8'
                web.currentRequest.content = json.getBytes('UTF-8')
            }
            params.each { k, v -> web.params.put(k, v) }
            def controller = action == 'mobilePutaways' ? grails.util.Holders.applicationContext.getBean(PutawayApiController) :
                    grails.util.Holders.applicationContext.getBean(MobileProductApiController)
            tx {
                if (facility) {
                    web.session.setAttribute('warehouse', Location.get(facility))
                    // As SecurityInterceptor does for a real request
                    authService.setCurrentLocation(Location.get(facility))
                }
                if (username) {
                    web.session.setAttribute('user', User.findByUsername(username))
                }
                controller."${action}"()
            }
            String body = web.currentResponse.contentAsString
            Object parsed = null
            try { parsed = body ? new JsonSlurper().parseText(body) : null } catch (Exception ignored) { }
            return [status: web.currentResponse.status, body: body, json: parsed]
        } finally {
            authService.setCurrentLocation(null)
            RequestContextHolder.resetRequestAttributes()
        }
    }

    void 'details: stock summary for the session facility, images as {id, name, contentType, uri} with uri = the file URI'() {
        given:
        String dc = depot('MS-DET')
        String b = bin(dc, 'DET')
        String p = product('DET')
        stock(dc, p, [[b, 6, 'DET', SOON]])
        tx {
            Product product = Product.get(p)
            product.addToDocuments(new Document(name: 'front', filename: 'front.png', contentType: 'image/png',
                    fileUri: 'https://images.invalid/front.png'))
            product.addToDocuments(new Document(name: 'sheet', filename: 'sheet.pdf', contentType: 'application/pdf',
                    fileUri: 'https://images.invalid/sheet.pdf'))
            product.save(flush: true, failOnError: true)
        }

        when:
        Map r = call('details', [id: p], null, 'admin', dc)
        Map data = r.json.data as Map

        then:
        r.status == 200
        data.quantityOnHand == 6
        data.quantityAvailable == 6
        data.status == 'In Stock'
        data.images.collect { it.subMap(['name', 'contentType', 'uri']) } == [[name: 'front.png', contentType: 'image/png', uri: 'https://images.invalid/front.png']]
        !data.images[0].containsKey('url')
        data.defaultImageUrl == 'https://images.invalid/front.png'
        data.documents*.name as Set == ['front.png', 'sheet.pdf'] as Set

        and: 'quantityAllocated and quantityOnOrder are constants'
        data.quantityAllocated == 0
        data.quantityOnOrder == 0
    }

    void 'details: a product with no stock at the session facility is "Out of Stock"'() {
        given:
        String dc = depot('MS-OOS')
        String p = product('OOS')

        when:
        Map r = call('details', [id: p], null, 'admin', dc)

        then:
        r.json.data.status == 'Out of Stock'
        r.json.data.images == []
        r.json.data.defaultImageUrl == null
    }

    String productManager() {
        String username = "test-pm-${uid().toLowerCase()}".toString()
        RegressionRoleFixtures.ensureUser(username, [RoleType.ROLE_PRODUCT_MANAGER], [:])
        return username
    }

    void 'updateIdentifier: the UPC rules (#label)'() {
        given:
        String p = product('UPC')
        String original = "ORIG-${uid()}".toString()
        tx { Product mine = Product.get(p); mine.upc = original; mine.save(flush: true, failOnError: true) }
        String other = product('UPCO')
        String otherCode = tx { Product.get(other).productCode } as String
        String taken = "TAKEN-${uid()}"
        tx { Product o = Product.get(other); o.upc = taken; o.save(flush: true, failOnError: true) }
        String user = asUser == 'pm' ? productManager() : asUser
        String json = body.replace('<taken>', taken).replace('<code>', otherCode)

        when:
        Map r = call('updateIdentifier', [id: productId == 'unknown' ? "NONE-${uid()}" : p], json, user)

        then:
        r.status == status
        status != 400 || r.json == [errorCode: 400, errorMessage: message]
        tx { Product.get(p).upc } == (status == 200 ? stored : original)

        where:
        label                                    | asUser  | productId | body                                                         || status | message                                              | stored
        'set by a product manager'               | 'pm'    | 'p'       | '{"identifier":{"type":"upc","value":"NEW-1"}}'              || 200    | null                                                 | 'NEW-1'
        'type is case-insensitive and trimmed'   | 'pm'    | 'p'       | '{"identifier":{"type":" UPC ","value":" NEW-2 "}}'          || 200    | null                                                 | 'NEW-2'
        'clear removes it'                       | 'pm'    | 'p'       | '{"identifier":{"type":"upc","clear":true}}'                 || 200    | null                                                 | null
        'clear with a null value'                | 'pm'    | 'p'       | '{"identifier":{"type":"upc","value":null,"clear":true}}'    || 200    | null                                                 | null
        'clear with a blank value'               | 'pm'    | 'p'       | '{"identifier":{"type":"upc","value":" ","clear":true}}'     || 200    | null                                                 | null
        'no session user'                        | null    | 'p'       | '{"identifier":{"type":"upc","value":"NEW-3"}}'              || 401    | null                                                 | null
        'admin without ROLE_PRODUCT_MANAGER'     | 'admin' | 'p'       | '{"identifier":{"type":"upc","value":"NEW-4"}}'              || 403    | null                                                 | null
        'no session user, unparseable body'      | null    | 'p'       | '{"identifier":'                                             || 401    | null                                                 | null
        'not a product manager, unparseable body'| 'admin' | 'p'       | '{"identifier":'                                             || 403    | null                                                 | null
        'unknown product'                        | 'pm'    | 'unknown' | '{"identifier":{"type":"upc","value":"NEW-5"}}'              || 404    | null                                                 | null
        'unknown product, unparseable body'      | 'pm'    | 'unknown' | '{"identifier":'                                             || 404    | null                                                 | null
        'body is not JSON'                       | 'pm'    | 'p'       | '{"identifier":'                                             || 400    | 'Request body must be JSON'                          | null
        'body is a JSON array'                   | 'pm'    | 'p'       | '[{"identifier":{"type":"upc","value":"NEW-6"}}]'            || 400    | 'Identifier type is required'                        | null
        'no identifier'                          | 'pm'    | 'p'       | '{}'                                                         || 400    | 'Identifier type is required'                        | null
        'identifier is not an object'            | 'pm'    | 'p'       | '{"identifier":"upc"}'                                       || 400    | 'Identifier type is required'                        | null
        'missing type'                           | 'pm'    | 'p'       | '{"identifier":{"value":"NEW-6"}}'                           || 400    | 'Identifier type is required'                        | null
        'blank type'                             | 'pm'    | 'p'       | '{"identifier":{"type":"  ","value":"NEW-6"}}'               || 400    | 'Identifier type is required'                        | null
        'type is not a string'                   | 'pm'    | 'p'       | '{"identifier":{"type":7,"value":"NEW-6"}}'                  || 400    | 'Identifier type is required'                        | null
        'unsupported type'                       | 'pm'    | 'p'       | '{"identifier":{"type":"gtin","value":"NEW-7"}}'             || 400    | "Unsupported identifier type 'gtin'"                 | null
        'empty value'                            | 'pm'    | 'p'       | '{"identifier":{"type":"upc","value":""}}'                   || 400    | 'Identifier value is required'                       | null
        'blank value'                            | 'pm'    | 'p'       | '{"identifier":{"type":"upc","value":"   "}}'                || 400    | 'Identifier value is required'                       | null
        'missing value'                          | 'pm'    | 'p'       | '{"identifier":{"type":"upc"}}'                              || 400    | 'Identifier value is required'                       | null
        'null value'                             | 'pm'    | 'p'       | '{"identifier":{"type":"upc","value":null}}'                 || 400    | 'Identifier value is required'                       | null
        'numeric value'                          | 'pm'    | 'p'       | '{"identifier":{"type":"upc","value":96619756803}}'          || 400    | 'Identifier value is required'                       | null
        'clear is not boolean true'              | 'pm'    | 'p'       | '{"identifier":{"type":"upc","clear":"true"}}'               || 400    | 'Identifier value is required'                       | null
        'clear false'                            | 'pm'    | 'p'       | '{"identifier":{"type":"upc","clear":false}}'                || 400    | 'Identifier value is required'                       | null
        'clear with a value'                     | 'pm'    | 'p'       | '{"identifier":{"type":"upc","value":"NEW-8","clear":true}}' || 400    | 'Send either an identifier value or clear, not both' | null
        'clear with a numeric value'             | 'pm'    | 'p'       | '{"identifier":{"type":"upc","value":5,"clear":true}}'       || 400    | 'Send either an identifier value or clear, not both' | null
        'clear with an object value'             | 'pm'    | 'p'       | '{"identifier":{"type":"upc","value":{},"clear":true}}'      || 400    | 'Send either an identifier value or clear, not both' | null
        'value longer than the column'           | 'pm'    | 'p'       | '{"identifier":{"type":"upc","value":"' + '9' * 256 + '"}}'     || 400    | 'Identifier value is not valid'                      | null
        'UPC of another product'                 | 'pm'    | 'p'       | '{"identifier":{"type":"upc","value":"<taken>"}}'            || 409    | null                                                 | null
        'product code of another product'        | 'pm'    | 'p'       | '{"identifier":{"type":"upc","value":"<code>"}}'             || 409    | null                                                 | null
    }

    void 'updateIdentifier: a set UPC is saved trimmed and every product notification recipient is told; an empty or unstorable value is rejected; clear removes it and notifies nobody'() {
        given:
        String p = product('UPCS')
        String pm = productManager()
        RecordingMailService mail = recordMail()
        String upc = "UPC-${uid()}"

        when:
        Map set = call('updateIdentifier', [id: p], """{"identifier":{"type":"upc","value":"  ${upc} "}}""", pm)

        then:
        set.status == 200
        set.json.data.identifier == [type: 'upc', value: upc]
        tx { Product.get(p).upc } == upc
        !mail.sent.isEmpty()
        mail.sent.every { it.body.contains(upc) }

        when: 'the value the app sent before the fix for a hardware scan'
        mail.sent.clear()
        Map empty = call('updateIdentifier', [id: p], '{"identifier":{"type":"upc","value":""}}', pm)

        then:
        empty.status == 400
        tx { Product.get(p).upc } == upc
        mail.sent.isEmpty()

        when: 'a value the product cannot store'
        Map tooLong = call('updateIdentifier', [id: p], '{"identifier":{"type":"upc","value":"' + '9' * 256 + '"}}', pm)

        then:
        tooLong.status == 400
        tx { Product.get(p).upc } == upc
        mail.sent.isEmpty()

        when:
        Map cleared = call('updateIdentifier', [id: p], '{"identifier":{"type":"upc","clear":true}}', pm)

        then:
        cleared.status == 200
        cleared.json.data.identifier == [type: 'upc', value: null]
        tx { Product.get(p).upc } == null
        mail.sent.isEmpty()
    }

    // ------------------------------------------------------------------ mobile putaway listing

    void 'mobilePutaways lists the PENDING putaway orders of the facility only; ?status= selects another status'() {
        given:
        String dc = depot('MS-PUT')
        String elsewhere = depot('MS-PUTX')
        Map mine = putawayOrderFixture(dc)
        Map completed = putawayOrderFixture(dc)
        tx { Order o = Order.get(completed.id); o.status = OrderStatus.COMPLETED; o.save(flush: true, failOnError: true) }
        Map theirs = putawayOrderFixture(elsewhere)

        when:
        Map pending = call('mobilePutaways', ['location.id': dc], null, 'admin', dc)
        Map done = call('mobilePutaways', ['location.id': dc, status: 'COMPLETED'], null, 'admin', dc)
        Map bySession = call('mobilePutaways', [:], null, 'admin', dc)

        then:
        pending.json.data*.putawayNumber == [mine.identifier]
        done.json.data*.putawayNumber == [completed.identifier]
        bySession.json.data*.putawayNumber == [mine.identifier]
        !(theirs.identifier in pending.json.data*.putawayNumber)
    }

    void 'lookup action: every product the code identifies in the session facility, [] when none'() {
        given:
        String dc = depot('LK-API')
        String p = product('LKH')
        String part = partNumber()
        identify(dc, p, part)

        when:
        Map found = call('lookup', [searchTerm: part], null, 'admin', dc)
        Map none = call('lookup', [searchTerm: "NOTHING-${uid()}".toString()], null, 'admin', dc)
        Map elsewhere = call('lookup', [searchTerm: part], null, 'admin', depot('LK-API2'))

        then:
        found.status == 200
        found.json.data*.id == [p]
        none.status == 200
        none.json.data == []
        elsewhere.json.data == []
    }

    void 'lookup action: a missing or blank searchTerm is a validation error'() {
        given:
        String dc = depot('LK-API-BLANK')

        when:
        call('lookup', params, null, 'admin', dc)

        then:
        thrown(ValidationException)

        where:
        params << [[:], [searchTerm: ''], [searchTerm: '   ']]
    }

    void 'search action: exact matches (here an inventory level identifier) come first, before prefix matches'() {
        given:
        String dc = depot('LK-SRCH')
        String identified = product('LKI')
        String prefixed = product('LKJ')
        String part = partNumber()
        identify(dc, identified, part)
        tx {
            Product p = Product.get(prefixed)
            p.productCode = "${part}0".toString()
            p.save(flush: true, failOnError: true)
        }

        when:
        Map r = call('search', [:], groovy.json.JsonOutput.toJson([value: part]), 'admin', dc)

        then:
        r.status == 200
        List<String> ids = r.json.data*.id as List<String>
        ids[0] == identified
        ids.contains(prefixed)
        ids.count(identified) == 1
    }

    void 'search action: an inactive product is not found by its full code or upc, though lookup still identifies it'() {
        given:
        String dc = depot('LK-INACTIVE')
        String inactive = product('LKX')
        String active = product('LKA')
        String code = tx { Product.get(inactive).productCode } as String
        String upc = "UPC${uid()}"
        // Shorter than openboxes.typeahead.minLength (3), so the search answers with the exact matches alone
        String shortUpc = 'Q7'
        tx {
            Product p = Product.get(inactive)
            p.active = false
            p.save(flush: true, failOnError: true)
        }

        when: 'the inactive product shares each value with an active one'
        setUpc(inactive, upc)
        setUpc(active, upc)
        List<String> byCode = call('search', [:], groovy.json.JsonOutput.toJson([value: code]), 'admin', dc).json.data*.id as List<String>
        List<String> byUpc = call('search', [:], groovy.json.JsonOutput.toJson([value: upc]), 'admin', dc).json.data*.id as List<String>
        setUpc(inactive, shortUpc)
        setUpc(active, shortUpc)
        List<String> byShortUpc = call('search', [:], groovy.json.JsonOutput.toJson([value: shortUpc]), 'admin', dc).json.data*.id as List<String>

        then: 'neither the search path nor the short-value path returns it, as the prefix search does not'
        !byCode.contains(inactive)
        !byUpc.contains(inactive)
        byUpc.contains(active)
        !byShortUpc.contains(inactive)
        byShortUpc.contains(active)

        and: 'the lookup endpoint is unchanged and still identifies it'
        lookup(shortUpc, dc).contains(inactive)
        lookup(code, dc) == [inactive]
    }
}
