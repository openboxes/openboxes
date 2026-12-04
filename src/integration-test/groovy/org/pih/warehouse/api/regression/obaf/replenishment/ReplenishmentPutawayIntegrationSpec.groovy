package org.pih.warehouse.api.regression.obaf.replenishment

import grails.validation.ValidationException
import groovy.json.JsonOutput
import io.restassured.RestAssured
import io.restassured.http.ContentType
import io.restassured.http.Cookie
import io.restassured.response.Response
import io.restassured.specification.RequestSpecification
import org.pih.warehouse.api.Putaway
import org.pih.warehouse.api.PutawayItem
import org.pih.warehouse.api.PutawayStatus
import org.pih.warehouse.api.regression.obaf.support.ObafTaskIntegrationSpec
import org.pih.warehouse.api.regression.support.RegressionRoleFixtures
import org.pih.warehouse.core.Location
import org.pih.warehouse.core.Person
import org.pih.warehouse.core.RoleType
import org.pih.warehouse.inventory.InventoryLevel
import org.pih.warehouse.order.Order
import org.pih.warehouse.order.OrderItem
import org.pih.warehouse.order.OrderStatus
import org.pih.warehouse.product.Product

/**
 * Putaway of staged replenishment stock: the stock of a bin replenishment staging lane is offered as putaway
 * candidates, one per bin it was staged for, with that bin preset; putting it all away completes the order.
 *
 * Uses the picking site of the base spec: the replenishment picks from BIN through TOTE into STAGE.
 */
class ReplenishmentPutawayIntegrationSpec extends ObafTaskIntegrationSpec {

    /** Picks every task of the order in full into the tote, then drops the tote at the staging lane. */
    void pickAndStage(PickSite s, ReplenOrder o) {
        o.taskIds.each { String id ->
            assert replenPatch(id, [action: 'start']) == null
            assert replenPatch(id, [action: 'pick', replenishmentContainerId: s.tote]) == null
        }
        tx { replenishmentTaskService.drop(Location.get(s.tote), [action: 'drop', stagingLocationId: s.staging]) }
    }

    /** The putaway candidates of the depot (web list, or mobile list without open tasks) as plain values. */
    List<Map> candidates(PickSite s, boolean mobile = false) {
        onHand(s.dc, s.product) // forces the availability refresh the transfers only queue
        return tx {
            Location depot = Location.get(s.dc)
            List<PutawayItem> items = mobile ? putawayService.getPutawayCandidatesExcludingOpenTasks(depot) :
                    putawayService.getPutawayCandidates(depot)
            items.findAll { it.product?.id == s.product }.collect { PutawayItem item ->
                [from       : prefixOf(item.currentLocation?.name), to: prefixOf(item.putawayLocation?.name),
                 quantity   : item.quantity as Integer, preferredBin: prefixOf(item.preferredBin?.name)]
            }.sort { a, b -> (a.to ?: '') <=> (b.to ?: '') }
        } as List<Map>
    }

    /** Completes a web putaway of the candidate from the staging lane into the given bin. */
    void completePutaway(PickSite s, String toBin, int quantity) {
        tx {
            Location depot = Location.get(s.dc)
            PutawayItem item = putawayService.getPutawayCandidates(depot).find {
                it.product?.id == s.product && it.putawayLocation?.id == toBin
            }
            item.quantity = quantity
            item.putawayStatus = PutawayStatus.COMPLETED
            Putaway putaway = new Putaway(origin: depot, destination: depot, putawayDate: new Date(),
                    putawayStatus: PutawayStatus.COMPLETED, orderedBy: Person.get('1'), putawayAssignee: Person.get('1'))
            putaway.putawayItems.add(item)
            putawayService.completePutaway(putaway)
        }
    }

    void 'a staged task is a candidate from the lane into its destination bin, for the picked quantity'() {
        given:
        PickSite s = pickSite('RP-ONE')
        ReplenOrder o = replenOrder(s, [3])
        pickAndStage(s, o)

        expect:
        candidates(s) == [[from: 'STAGE', to: 'ALT', quantity: 3, preferredBin: null]]
        orderStatus(o.orderId) == 'APPROVED'
    }

    void 'the preferred bin is the location level inventory level of the destination bin'() {
        given:
        PickSite s = pickSite('RP-IL')
        tx {
            new InventoryLevel(product: Product.get(s.product), inventory: Location.get(s.dc).inventory,
                    internalLocation: Location.get(s.alt), minQuantity: 5, maxQuantity: 30).save(flush: true, failOnError: true)
        }
        ReplenOrder o = replenOrder(s, [3])
        pickAndStage(s, o)

        expect:
        candidates(s) == [[from: 'STAGE', to: 'ALT', quantity: 3, preferredBin: 'ALT']]
    }

    void 'tasks into the same bin make one candidate; tasks into different bins stay apart'() {
        given:
        PickSite s = pickSite('RP-GRP')
        String alt2 = bin(s.dc, 'ALT2')
        ReplenOrder o = replenOrder(s, [2, 3])
        ReplenOrder other = replenOrder(s, [4], alt2)
        pickAndStage(s, o)
        pickAndStage(s, other)

        expect:
        candidates(s) == [[from: 'STAGE', to: 'ALT', quantity: 5, preferredBin: null],
                          [from: 'STAGE', to: 'ALT2', quantity: 4, preferredBin: null]]
    }

    void 'putting away one bin leaves the other offered; putting away all of an order completes it'() {
        given:
        PickSite s = pickSite('RP-DONE')
        String alt2 = bin(s.dc, 'ALT2')
        ReplenOrder o = replenOrder(s, [2])
        ReplenOrder other = replenOrder(s, [4], alt2)
        pickAndStage(s, o)
        pickAndStage(s, other)

        when:
        completePutaway(s, s.alt, 2)

        then:
        candidates(s) == [[from: 'STAGE', to: 'ALT2', quantity: 4, preferredBin: null]]
        orderStatus(o.orderId) == 'COMPLETED'
        orderStatus(other.orderId) == 'APPROVED'

        when: 'part of the other is put away'
        completePutaway(s, alt2, 1)

        then:
        candidates(s) == [[from: 'STAGE', to: 'ALT2', quantity: 3, preferredBin: null]]
        orderStatus(other.orderId) == 'APPROVED'

        when:
        completePutaway(s, alt2, 3)

        then:
        candidates(s) == []
        orderStatus(other.orderId) == 'COMPLETED'
        onHand(s.dc, s.product) == [BIN: 14, ALT: 22, ALT2: 4]
    }

    void 'a mobile putaway task out of the lane completes the order'() {
        given:
        PickSite s = pickSite('RP-MOB')
        ReplenOrder o = replenOrder(s, [3])
        pickAndStage(s, o)
        Map po = putawayOrderOf(s.dc, s.product, s.lotId, [[3, s.staging, s.alt]])

        expect: 'only the open putaway task is offered, the ready candidate it covers is gone'
        candidates(s, true) == [[from: 'STAGE', to: 'ALT', quantity: 3, preferredBin: null]]

        when:
        Map r = putawayPatch(po.itemIds[0], [action: 'complete', destination: s.alt, isDirectPutaway: true])

        then:
        r.error == null
        orderStatus(o.orderId) == 'COMPLETED'
        candidates(s, true) == []
        onHand(s.dc, s.product) == [BIN: 17, ALT: 23]
    }

    void 'an open putaway task into one bin hides only that bin on mobile'() {
        given:
        PickSite s = pickSite('RP-OPEN')
        String alt2 = bin(s.dc, 'ALT2')
        ReplenOrder o = replenOrder(s, [2])
        ReplenOrder other = replenOrder(s, [4], alt2)
        pickAndStage(s, o)
        pickAndStage(s, other)
        putawayOrderOf(s.dc, s.product, s.lotId, [[4, s.staging, alt2]])

        expect: 'ALT2 is offered once, as the open task itself, and ALT is still a ready candidate'
        candidates(s, true) == [[from: 'STAGE', to: 'ALT', quantity: 2, preferredBin: null],
                                [from: 'STAGE', to: 'ALT2', quantity: 4, preferredBin: null]]
    }

    void 'a putaway line of earlier stock is not credited to stock staged later, even when its order completes later'() {
        given: 'A (3) is staged and partly put away: the putaway splits into 2 done and 1 still to do'
        PickSite s = pickSite('RP-SPLIT')
        ReplenOrder a = replenOrder(s, [3])
        pickAndStage(s, a)
        Map po = putawayOrderOf(s.dc, s.product, s.lotId, [[3, s.staging, s.alt]])
        Map part = putawayPatch(po.itemIds[0], [action: 'partialComplete', quantity: 2, destination: s.alt,
                                                 reasonCode: 'PUTAWAY_DISCREPANCY', isDirectPutaway: true])
        assert part.error == null

        and: 'B (2) into the same bin is staged afterwards'
        Thread.sleep(1100) // staging times have a precision of a second
        ReplenOrder b = replenOrder(s, [2])
        pickAndStage(s, b)

        when: 'the rest of A is put away, which completes the putaway order'
        Map rest = putawayPatch(part.result as String, [action: 'complete', destination: s.alt, isDirectPutaway: true])
        tx { replenishmentTaskService.completeStagedOrders(Location.get(s.dc)) }

        then: 'A is done; none of that putaway counts for B, whose 2 are still offered from the lane'
        rest.error == null
        orderStatus(po.orderId) == 'COMPLETED'
        orderStatus(a.orderId) == 'COMPLETED'
        orderStatus(b.orderId) == 'APPROVED'
        tx {
            replenishmentTaskService.getStagedForPutaway(Location.get(s.dc)).collect {
                [to: prefixOf((it.destinationLocation as Location).name), quantity: it.quantity as Integer]
            }
        } == [[to: 'ALT', quantity: 2]]
        onHand(s.dc, s.product) == [BIN: 15, ALT: 23, STAGE: 2]
    }

    void 'putaway credit used by a completed list is not credited to a newer one'() {
        given: 'A (2) and then B (2) staged from the same lane into the same bin'
        PickSite s = pickSite('RP-USED')
        ReplenOrder a = replenOrder(s, [2])
        pickAndStage(s, a)
        Thread.sleep(1100) // staging times have a precision of a second
        ReplenOrder b = replenOrder(s, [2])
        pickAndStage(s, b)

        when: 'a putaway of 2 into the bin, created after both were staged, completes A'
        Map po = putawayOrderOf(s.dc, s.product, s.lotId, [[2, s.staging, s.alt]])
        Map done = putawayPatch(po.itemIds[0], [action: 'complete', destination: s.alt, isDirectPutaway: true])
        tx { replenishmentTaskService.completeStagedOrders(Location.get(s.dc)) }

        then: 'that putaway stays with A: B still has its 2 to put away'
        done.error == null
        orderStatus(a.orderId) == 'COMPLETED'
        orderStatus(b.orderId) == 'APPROVED'
        stagedForPutaway(s) == [[to: 'ALT', quantity: 2]]
        onHand(s.dc, s.product) == [BIN: 16, ALT: 22, STAGE: 2]

        when: 'the orders are looked at again, with A gone from the open tasks'
        tx { replenishmentTaskService.completeStagedOrders(Location.get(s.dc)) }

        then:
        orderStatus(b.orderId) == 'APPROVED'
        stagedForPutaway(s) == [[to: 'ALT', quantity: 2]]
    }

    void 'a replenishment putaway into another bin is refused before any stock moves'() {
        given:
        PickSite s = pickSite('RP-OTHER')
        String alt2 = bin(s.dc, 'ALT2')
        ReplenOrder a = replenOrder(s, [3])
        pickAndStage(s, a)
        Map po = putawayOrderOf(s.dc, s.product, s.lotId, [[3, s.staging, s.alt]])

        when:
        Map completed = putawayPatch(po.itemIds[0], [action: 'complete', destination: alt2, isDirectPutaway: true])
        Map partly = putawayPatch(po.itemIds[0], [action: 'partialComplete', quantity: 1, destination: alt2,
                                                   reasonCode: 'PUTAWAY_DISCREPANCY', isDirectPutaway: true])

        then: 'the stock stays in the lane, for the bin it was picked for'
        [completed, partly].every { it.error instanceof ValidationException && it.error.message.contains('must be put away into') }
        putawayTask(po.itemIds[0]).status == 'PENDING'
        orderStatus(a.orderId) == 'APPROVED'
        onHand(s.dc, s.product) == [BIN: 17, ALT: 20, STAGE: 3]
    }

    void 'a replenishment putaway reported as a discrepancy finishes the replenishment'() {
        given:
        PickSite s = pickSite('RP-LNF')
        ReplenOrder a = replenOrder(s, [3])
        pickAndStage(s, a)
        Map po = putawayOrderOf(s.dc, s.product, s.lotId, [[3, s.staging, s.alt]])

        when: 'cancel remaining: the stock goes to lost and found'
        Map r = putawayPatch(po.itemIds[0], [action: 'complete', destination: s.alt, isCancelRemaining: true,
                                              reasonCode: 'PUTAWAY_DISCREPANCY', isDirectPutaway: true])

        then: 'nothing is left in the lane for the list, so it completes'
        r.error == null
        onHand(s.dc, s.product) == [BIN: 17, ALT: 20, LNF: 3]
        orderStatus(a.orderId) == 'COMPLETED'
        stagedForPutaway(s) == []
    }

    void 'a web putaway of replenishment stock into another bin is refused'() {
        given:
        PickSite s = pickSite('RP-WEB')
        String alt2 = bin(s.dc, 'ALT2')
        ReplenOrder a = replenOrder(s, [3])
        pickAndStage(s, a)

        when:
        Throwable e = completePutawayInto(s, s.alt, alt2, 3)

        then:
        e instanceof ValidationException
        e.message.contains('must be put away into')
        orderStatus(a.orderId) == 'APPROVED'
        onHand(s.dc, s.product) == [BIN: 17, ALT: 20, STAGE: 3]
    }

    void 'lane stock no replenishment accounts for can be put away anywhere'() {
        given: 'a replenishment lane (a list is waiting to be picked) holding stock nobody staged'
        PickSite s = pickSite('RP-ANY')
        String alt2 = bin(s.dc, 'ALT2')
        replenOrder(s, [3])
        Thread.sleep(2100) // record stock refuses a count in a second that already has a transaction of the product
        stock(s.dc, s.product, [[s.staging, 2, s.lot, SOON]])
        Map po = putawayOrderOf(s.dc, s.product, s.lotId, [[2, s.staging, alt2]])

        when:
        Map r = putawayPatch(po.itemIds[0], [action: 'complete', destination: alt2, isDirectPutaway: true])

        then:
        r.error == null
        onHand(s.dc, s.product).ALT2 == 2
    }

    /** A web putaway of the lane candidate offered into {@code offeredBin}, sent into {@code intoBin} instead */
    Throwable completePutawayInto(PickSite s, String offeredBin, String intoBin, int quantity) {
        try {
            tx {
                Location depot = Location.get(s.dc)
                PutawayItem item = putawayService.getPutawayCandidates(depot).find {
                    it.product?.id == s.product && it.putawayLocation?.id == offeredBin
                }
                item.quantity = quantity
                item.putawayLocation = Location.get(intoBin)
                item.putawayFacility = depot // a candidate without a destination has none, as the web form fills it in
                item.putawayStatus = PutawayStatus.COMPLETED
                Putaway putaway = new Putaway(origin: depot, destination: depot, putawayDate: new Date(),
                        putawayStatus: PutawayStatus.COMPLETED, orderedBy: Person.get('1'), putawayAssignee: Person.get('1'))
                putaway.putawayItems.add(item)
                putawayService.completePutaway(putaway)
            }
            return null
        } catch (Throwable t) {
            return t
        }
    }

    void 'a list completed without its putaway lines does not take the putaway of a newer list'() {
        given: 'A (3) staged, then completed without any putaway (as earlier code or the web wizard could)'
        PickSite s = pickSite('RP-NOLINES')
        ReplenOrder a = replenOrder(s, [3])
        pickAndStage(s, a)
        tx {
            Order order = Order.get(a.orderId)
            order.status = OrderStatus.COMPLETED
            order.dateCompleted = new Date()
            order.save(flush: true, failOnError: true)
        }
        Thread.sleep(1100) // staging and creation times have a precision of a second

        and: 'B (3) into the same bin staged afterwards'
        ReplenOrder b = replenOrder(s, [3])
        pickAndStage(s, b)

        when: 'a putaway of 3 into the bin is completed'
        Map po = putawayOrderOf(s.dc, s.product, s.lotId, [[3, s.staging, s.alt]])
        Map done = putawayPatch(po.itemIds[0], [action: 'complete', destination: s.alt, isDirectPutaway: true])

        then: 'the putaway is for B: A completed before it existed, so B completes'
        done.error == null
        orderStatus(b.orderId) == 'COMPLETED'
        stagedForPutaway(s) == []
    }

    void 'a putaway of replenishment stock into another bin is refused when it is created, not only on completion'() {
        given: 'A staged for ALT; a worker signed in at the depot, on the mobile putaway candidates screen'
        PickSite s = pickSite('RP-CREATE')
        String alt2 = bin(s.dc, 'ALT2')
        ReplenOrder a = replenOrder(s, [3])
        pickAndStage(s, a)
        String username = "test-rp-create-${uid().toLowerCase()}"
        RegressionRoleFixtures.ensureUser(username, [], [(s.dc): [RoleType.ROLE_ASSISTANT]])
        Cookie session = login(username, s.dc)
        Closure<Map> putawayInto = { String bin ->
            [putawayNumber: '', putawayStatus: 'PENDING', origin: s.dc, destination: s.dc,
             putawayItems : [[putawayStatus  : 'PENDING', product: s.product, inventoryItem: s.lotId, putawayFacility: s.dc,
                              currentLocation: s.staging, putawayLocation: bin, quantity: 3]]]
        }

        when:
        Response intoOther = send(session, 'POST', '/api/putaways', putawayInto(alt2))
        Response intoPlanned = send(session, 'POST', '/api/putaways', putawayInto(s.alt))

        then: 'the putaway into another bin is not created, the one into the planned bin is'
        intoOther.statusCode == 400
        intoOther.body().asString().contains('must be put away into')
        intoPlanned.statusCode == 200
        tx {
            OrderItem.findAllByOriginBinLocation(Location.get(s.staging))*.destinationBinLocation*.id
        } == [s.alt]
    }

    /** Signs in through POST /api/login at the location, and returns the session cookie. */
    private Cookie login(String username, String locationId) {
        Map body = [username: username, password: RegressionRoleFixtures.PASSWORD, location: locationId]
        Response r = request(null).body(JsonOutput.toJson(body)).post('/api/login')
        assert r.statusCode == 200: "login as ${username} failed: ${r.statusCode}"
        return r.getDetailedCookie('JSESSIONID')
    }

    private Response send(Cookie session, String method, String path, Map body = null) {
        RequestSpecification spec = request(session)
        if (body != null) {
            spec.body(JsonOutput.toJson(body))
        }
        return spec.request(method, path)
    }

    private RequestSpecification request(Cookie session) {
        RequestSpecification spec = RestAssured.given()
                .port(serverPort)
                .basePath('/openboxes')
                .redirects().follow(false)
                .accept(ContentType.JSON)
                .contentType(ContentType.JSON)
                .header('X-Requested-With', 'XMLHttpRequest')
        if (session) {
            spec.cookie(session)
        }
        return spec
    }

    /** What the lanes of the depot still have to put away, per destination bin */
    List<Map> stagedForPutaway(PickSite s) {
        return tx {
            replenishmentTaskService.getStagedForPutaway(Location.get(s.dc)).collect {
                [to: prefixOf((it.destinationLocation as Location).name), quantity: it.quantity as Integer]
            }
        } as List<Map>
    }

    void 'lane stock no staged task accounts for is a candidate without a destination'() {
        given:
        PickSite s = pickSite('RP-LOOSE')
        ReplenOrder o = replenOrder(s, [3])
        pickAndStage(s, o)
        Thread.sleep(2100) // record stock refuses a count in a second that already has a transaction of the product
        // A count of 5 in the lane (record stock sets the quantity): 2 more than the staged task accounts for
        stock(s.dc, s.product, [[s.staging, 5, s.lot, SOON]])

        expect:
        onHand(s.dc, s.product).STAGE == 5
        candidates(s) == [[from: 'STAGE', to: null, quantity: 2, preferredBin: null],
                          [from: 'STAGE', to: 'ALT', quantity: 3, preferredBin: null]]
    }

    void 'lane stock no staged task accounts for can go into any bin, up to that surplus'() {
        given: '3 staged for ALT, and a count of 5 in the lane (the count leaves the other bins empty): a surplus of 2'
        PickSite s = pickSite('RP-SURPLUS')
        ReplenOrder o = replenOrder(s, [3])
        pickAndStage(s, o)
        Thread.sleep(2100) // record stock refuses a count in a second that already has a transaction of the product
        stock(s.dc, s.product, [[s.staging, 5, s.lot, SOON]])

        when: 'more than the surplus is put into another bin, then the surplus, then the staged stock into ALT'
        Throwable tooMuch = completePutawayInto(s, null, s.bin, 3)
        Throwable surplus = completePutawayInto(s, null, s.bin, 2)
        String afterSurplus = orderStatus(o.orderId)
        completePutaway(s, s.alt, 3)

        then: 'only the surplus goes elsewhere; the list completes with the staged stock in its bin'
        tooMuch instanceof ValidationException
        tooMuch.message.contains('only 2 not staged for a bin may go elsewhere')
        surplus == null
        afterSurplus == 'APPROVED'
        orderStatus(o.orderId) == 'COMPLETED'
        onHand(s.dc, s.product) == [BIN: 2, ALT: 3]
    }
}
