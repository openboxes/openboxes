package org.pih.warehouse.api.regression.obaf.jobs

import org.grails.web.json.JSONObject
import org.hibernate.SessionFactory
import org.quartz.JobExecutionContext
import org.quartz.JobExecutionException
import org.quartz.impl.matchers.KeyMatcher
import org.quartz.listeners.JobListenerSupport
import org.springframework.beans.factory.annotation.Autowired

import org.pih.warehouse.allocation.AllocationMode
import org.pih.warehouse.allocation.AllocationService
import org.pih.warehouse.api.StockMovement
import org.pih.warehouse.api.regression.obaf.support.ObafIntegrationSpec
import org.pih.warehouse.api.regression.obaf.support.QuartzRunner
import org.pih.warehouse.core.Constants
import org.pih.warehouse.core.Location
import org.pih.warehouse.core.Person
import org.pih.warehouse.core.ReasonCode
import org.pih.warehouse.integration.StateTransitionService
import org.pih.warehouse.jobs.AutomaticStateTransitionJob
import org.pih.warehouse.jobs.AutomaticStateTransitionPollingJob
import org.pih.warehouse.order.Order
import org.pih.warehouse.order.OrderItem
import org.pih.warehouse.order.OrderItemStatusCode
import org.pih.warehouse.order.OrderStatus
import org.pih.warehouse.order.OrderType
import org.pih.warehouse.picklist.Picklist
import org.pih.warehouse.picklist.PicklistItem
import org.pih.warehouse.product.Product
import org.pih.warehouse.requisition.Requisition
import org.pih.warehouse.requisition.RequisitionItem
import org.pih.warehouse.requisition.RequisitionService
import org.pih.warehouse.requisition.RequisitionStatus

/**
 * The state transition poller: which requisitions its query selects (against the unchanged gate of
 * StateTransitionService.triggerStockMovementStatusUpdate), and which of them one poll hands to
 * AutomaticStateTransitionJob, fired through the running scheduler.
 *
 * The poller has no facility filter and the database is shared by the whole run, so other specs' orders are
 * candidates too. A feature that polls puts a stand-in in front of the real query that keeps only the feature's
 * own ids, and looks only at jobs for its own ids. In cleanup a feature cancels its own orders still in PICKING, so
 * it leaves no candidates behind.
 */
class StateTransitionPollingIntegrationSpec extends ObafIntegrationSpec {

    @Autowired
    StateTransitionService stateTransitionService

    @Autowired
    RequisitionService requisitionService

    @Autowired
    AllocationService allocationService

    @Autowired
    SessionFactory sessionFactory

    static final Date SOON = new Date() + 30

    /** The real candidate query, with every id the feature did not create taken off its answer. */
    static class OwnCandidates {
        def real
        Set<String> own

        List<String> findRequisitionIdsWithFullyPickedPicklist() {
            return real.findRequisitionIdsWithFullyPickedPicklist().findAll { it in own }
        }
    }

    /** Records the movements the gate would move, and moves nothing. */
    static class RecordingStockMovementService {
        List<String> transitioned = []

        def transitionRequisitionBasedStockMovement(StockMovement stockMovement, JSONObject params) {
            transitioned << stockMovement.id
        }
    }

    Set<String> ownOrders = [] as Set
    List<String> executed = Collections.synchronizedList([])
    String listenerName
    def realRequisitionService
    def realStockMovementService

    void cleanup() {
        if (listenerName) {
            scheduler().listenerManager.removeJobListener(listenerName)
        }
        if (realRequisitionService) {
            stateTransitionService.requisitionService = realRequisitionService
        }
        if (realStockMovementService) {
            stateTransitionService.stockMovementService = realStockMovementService
        }
        if (ownOrders) {
            tx {
                Requisition.executeUpdate("update Requisition r set r.status = :canceled where r.id in (:ids) and r.status = :picking",
                        [canceled: RequisitionStatus.CANCELED, picking: RequisitionStatus.PICKING, ids: ownOrders.toList()])
            }
        }
    }

    // ------------------------------------------------------------------ helpers

    /** Lets the poller see only the feature's own candidates (the real query still runs). */
    void onlyOwnCandidates() {
        realRequisitionService = stateTransitionService.requisitionService
        stateTransitionService.requisitionService = new OwnCandidates(real: realRequisitionService, own: ownOrders)
    }

    /** Records the requisition id of every finished AutomaticStateTransitionJob. */
    void recordTransitionJobs() {
        listenerName = "test-state-transition-jobs-${uid()}".toString()
        String name = listenerName
        List<String> ids = executed
        scheduler().listenerManager.addJobListener(new JobListenerSupport() {
            @Override
            String getName() { return name }

            @Override
            void jobWasExecuted(JobExecutionContext context, JobExecutionException jobException) {
                ids << (context.mergedJobDataMap.get('id') as String)
            }
        }, KeyMatcher.keyEquals(QuartzRunner.jobKey(scheduler(), AutomaticStateTransitionJob)))
    }

    /** Fires one poll and waits until the transition jobs for {@code expected} own ids have finished. */
    List<String> poll(Collection<String> expected) {
        executed.clear()
        QuartzRunner.Run run = QuartzRunner.fire(scheduler(), AutomaticStateTransitionPollingJob)
        assert run.exception == null
        assert eventually { ownExecuted().containsAll(expected) && !ownPending() }
        return ownExecuted()
    }

    List<String> ownExecuted() {
        synchronized (executed) {
            return executed.findAll { it in ownOrders }
        }
    }

    /** A transition job for an own id is scheduled or running. */
    boolean ownPending() {
        return QuartzRunner.pendingTriggerData(scheduler(), AutomaticStateTransitionJob).any { it.id in ownOrders } ||
                scheduler().currentlyExecutingJobs.any { JobExecutionContext c ->
                    c.jobDetail.key.name == AutomaticStateTransitionJob.name && c.mergedJobDataMap.get('id') in ownOrders
                }
    }

    /**
     * A PICKING requisition with one line per pick, each pick saved through GORM as [quantity, quantityPicked]
     * or [quantity, quantityPicked, reasonCode]; no picks means no picklist. {@code picklists} picklists get the
     * same picks; {@code extraLines} lines get none.
     */
    String pickedOrder(String dc, String productId, List<List> pickRows, Map props = [:], int picklists = 1, int extraLines = 0) {
        List<Map> lines = (pickRows.collect { List row -> [productId: productId, quantity: row[0]] }
                + (0..<extraLines).collect { [productId: productId, quantity: 1] }) as List<Map>
        String req = requisition(dc, lines, [status: RequisitionStatus.PICKING] + props)
        ownOrders << req
        if (pickRows) {
            picklists.times {
                tx {
                    Requisition r = Requisition.get(req)
                    List<RequisitionItem> items = r.requisitionItems.sort { it.orderIndex }
                    Picklist picklist = new Picklist(name: "Test picklist ${uid()}".toString(), requisition: r)
                    pickRows.eachWithIndex { List row, int i ->
                        picklist.addToPicklistItems(new PicklistItem(requisitionItem: items[i], quantity: row[0],
                                quantityPicked: row[1], reasonCode: row.size() > 2 ? row[2] : null))
                    }
                    picklist.save(flush: true, failOnError: true)
                }
            }
        }
        return req
    }

    void setDateCreated(String req, Date date) {
        tx { Requisition.executeUpdate("update Requisition r set r.dateCreated = :d where r.id = :id", [d: date, id: req]) }
    }

    /** A PICKING order allocated from stock, so that the transition job really moves it once it is fully picked. */
    String allocatedOrder(String dc, String productId, int quantity) {
        String req = requisition(dc, [[productId: productId, quantity: quantity]])
        ownOrders << req
        tx { allocationService.allocate(Requisition.get(req), AllocationMode.AUTO, []) }
        tx { Requisition r = Requisition.get(req); r.status = RequisitionStatus.PICKING; r.save(flush: true, failOnError: true) }
        return req
    }

    static final String PICKS_OF_ORDER = "pi.picklist.id in (select p.id from Picklist p where p.requisition.id = :id)"

    /** Sets quantityPicked of every pick of the order, in the database (no GORM event, so no transition event). */
    void setPicked(String req, int quantityPicked) {
        tx { PicklistItem.executeUpdate("update PicklistItem pi set pi.quantityPicked = :q where " + PICKS_OF_ORDER, [id: req, q: quantityPicked]) }
    }

    /** Completes every pick of the order in the database, as {@link #setPicked} does. */
    void completePicks(String req) {
        tx { PicklistItem.executeUpdate("update PicklistItem pi set pi.quantityPicked = pi.quantity where " + PICKS_OF_ORDER, [id: req]) }
    }

    /** {@code notReady} own orders that are not fully picked and {@code ready} own candidates, oldest first by dateCreated. */
    Map fixture(int notReady, int ready) {
        String dc = depot('STP-LIM')
        String p = product('STP-LIM')
        List<String> waiting = (0..<notReady).collect { pickedOrder(dc, p, [[3, it % 2]]) }
        List<String> candidates = (0..<ready).collect { pickedOrder(dc, p, [[3, 3]]) }
        // creation times run against insertion order, so "oldest" does not follow the ids or the insert
        Date base = new Date() - 365
        candidates.eachWithIndex { String req, int i -> setDateCreated(req, new Date(base.time + (ready - i) * 60000L)) }
        return [waiting: waiting, oldestFirst: candidates.reverse()]
    }

    // ------------------------------------------------------------------ the query against the gate

    void 'the candidate query selects every non-template order the gate moves, and none that is not fully picked'() {
        given:
        String dc = depot('STP-GATE')
        String p = product('STP-GATE')
        Map<String, String> rows = [
                'no picklist'                           : pickedOrder(dc, p, []),
                'picklist without items'                : pickedOrder(dc, p, [[3, 3]], [:], 0),
                'one item unpicked'                     : pickedOrder(dc, p, [[3, 0]]),
                'quantityPicked null'                   : pickedOrder(dc, p, [[3, null]]),
                'picked in part'                        : pickedOrder(dc, p, [[3, 1]]),
                'several items, one not done'           : pickedOrder(dc, p, [[3, 3], [2, 1]]),
                'status other than PICKING, full pick'  : pickedOrder(dc, p, [[3, 3]], [status: RequisitionStatus.PICKED]),
                'picked in full'                        : pickedOrder(dc, p, [[3, 3]]),
                'picked over the quantity'              : pickedOrder(dc, p, [[3, 4]]),
                'reason code, nothing picked'           : pickedOrder(dc, p, [[3, 0, 'STOCKOUT']]),
                'reason code, part picked'              : pickedOrder(dc, p, [[3, 1, 'DAMAGED']]),
                'empty-string reason code'              : pickedOrder(dc, p, [[3, 0, '']]),
                'several items, all done'               : pickedOrder(dc, p, [[3, 3], [2, 0, 'STOCKOUT']]),
                'partial allocation, backordered line'  : pickedOrder(dc, p, [[2, 2]], [partialAllocationAllowed: true]),
                'a line without any pick'               : pickedOrder(dc, p, [[3, 3]], [:], 1, 1),
                'two picklists for one requisition'     : pickedOrder(dc, p, [[3, 3]], [:], 2),
                'template'                              : pickedOrder(dc, p, [[3, 3]], [isTemplate: true]),
        ]
        // the 'picklist without items' row gets an empty picklist
        tx { new Picklist(name: "Test picklist ${uid()}".toString(), requisition: Requisition.get(rows['picklist without items'])).save(flush: true, failOnError: true) }
        // the backordered line: 2 of 4 picked, 2 backordered
        tx {
            RequisitionItem ri = Requisition.get(rows['partial allocation, backordered line']).requisitionItems.first()
            ri.quantity = 4
            ri.quantityApproved = 4
            ri.quantityBackordered = 2
            ri.backorderedReasonCode = ReasonCode.BACKORDER.toString()
            ri.save(flush: true, failOnError: true)
        }
        String orderPicklist = orderWithFullPick(dc, p)

        RecordingStockMovementService recorder = new RecordingStockMovementService()
        realStockMovementService = stateTransitionService.stockMovementService
        stateTransitionService.stockMovementService = recorder

        List<String> notCandidates = ['no picklist', 'picklist without items', 'one item unpicked', 'quantityPicked null',
                                      'picked in part', 'several items, one not done', 'status other than PICKING, full pick']
        List<String> movedByBothGates = ['picked in full', 'picked over the quantity', 'reason code, nothing picked',
                                         'reason code, part picked', 'empty-string reason code', 'several items, all done']
        List<String> mayBeDeclinedOrThrow = ['partial allocation, backordered line', 'a line without any pick', 'two picklists for one requisition']

        when:
        List<String> result = requisitionService.findRequisitionIdsWithFullyPickedPicklist()
        Map<String, String> gate = rows.collectEntries { String row, String req -> [(row): gateOutcome(req, recorder)] }
        Set<String> candidates = rows.findAll { it.value in result }.keySet()

        then: 'soundness: every non-template order the gate moves is a candidate'
        gate.findAll { it.key != 'template' && it.value == 'moves' }.keySet().every { it in candidates }

        and: 'the column rule: not fully picked or not PICKING is not a candidate, and the gate does not move it'
        notCandidates.every { !(it in candidates) }
        notCandidates.every { gate[it] != 'moves' }
        !(orderPicklist in result)
        !result.contains(null)

        and: 'fully picked by the column rule: a candidate the gate moves'
        movedByBothGates.every { it in candidates }
        movedByBothGates.every { gate[it] == 'moves' }

        and: 'a template is never a candidate'
        !('template' in candidates)

        and: 'a candidate the gate does not move is one of the declared gaps'
        candidates.findAll { gate[it] != 'moves' }.every { it in mayBeDeclinedOrThrow }
        gate['two picklists for one requisition'] == 'throws'
    }

    /** What the unchanged gate does with the order: moves (reached the recorder), declines, or throws. */
    String gateOutcome(String req, RecordingStockMovementService recorder) {
        try {
            tx { stateTransitionService.triggerStockMovementStatusUpdate(StockMovement.createFromRequisition(Requisition.get(req), true)) }
        } catch (Exception ignored) {
            return 'throws'
        }
        return req in recorder.transitioned ? 'moves' : 'declines'
    }

    /** An order (not a requisition) with a fully picked picklist of its own. */
    String orderWithFullPick(String dc, String productId) {
        return tx {
            String n = uid()
            Location facility = Location.get(dc)
            Order order = new Order(name: "Test order picklist ${n}".toString(), orderNumber: "LOP${n}".toString(),
                    orderType: OrderType.findByCode(Constants.PUTAWAY_ORDER), status: OrderStatus.PENDING,
                    origin: facility, destination: facility, orderedBy: Person.get('1'), dateOrdered: new Date())
            OrderItem item = new OrderItem(product: Product.get(productId), quantity: 3, quantityPerUom: 1,
                    orderItemStatusCode: OrderItemStatusCode.PENDING)
            order.addToOrderItems(item)
            order.save(flush: true, failOnError: true)
            Picklist picklist = new Picklist(name: "Test picklist ${n}".toString(), order: order)
            picklist.addToPicklistItems(new PicklistItem(orderItem: item, quantity: 3, quantityPicked: 3))
            picklist.save(flush: true, failOnError: true)
            return order.id
        } as String
    }

    void 'the candidate query loads no requisition, picklist or picklist item'() {
        given:
        Map f = fixture(100, 12)
        List<String> guarded = [Requisition.name, Picklist.name, PicklistItem.name]

        when:
        Map answer = Requisition.withNewSession { session ->
            assert sessionFactory.currentSession.is(session)
            List<String> ids = requisitionService.findRequisitionIdsWithFullyPickedPicklist()
            return [ids: ids, entities: session.statistics.entityKeys*.entityName]
        } as Map

        then:
        answer.ids.containsAll(f.oldestFirst)
        answer.ids.findAll { it in f.oldestFirst } == f.oldestFirst
        !answer.ids.any { it in f.waiting }
        answer.entities.findAll { it in guarded } == []
    }

    // ------------------------------------------------------------------ polls through the scheduler

    void 'a poll hands off only the fully picked order; the others get no transition job'() {
        given:
        String dc = depot('STP-SEL')
        String b1 = bin(dc, 'B1')
        String p = product('STP-SEL')
        stock(dc, p, [[b1, 20, 'L', SOON]])
        String ready = allocatedOrder(dc, p, 3)
        String unpicked = allocatedOrder(dc, p, 3)
        String partly = allocatedOrder(dc, p, 3)
        setPicked(unpicked, 0)
        setPicked(partly, 1)
        onlyOwnCandidates()
        recordTransitionJobs()

        when:
        List<String> jobs = poll([ready])

        then:
        jobs == [ready]
        eventually { status(ready) == RequisitionStatus.PICKED }
        status(unpicked) == RequisitionStatus.PICKING
        status(partly) == RequisitionStatus.PICKING
    }

    void 'an order picked in full without the event is moved by the next poll'() {
        given:
        String dc = depot('STP-RDY')
        String b1 = bin(dc, 'B1')
        String p = product('STP-RDY')
        stock(dc, p, [[b1, 10, 'L', SOON]])
        String req = allocatedOrder(dc, p, 3)
        setPicked(req, 0)
        onlyOwnCandidates()
        recordTransitionJobs()

        when: 'poll 1: not fully picked'
        List<String> first = poll([])

        then:
        first == []
        status(req) == RequisitionStatus.PICKING

        when: 'the picks are completed in the database, no event published; poll 2'
        completePicks(req)
        List<String> second = poll([req])

        then:
        second == [req]
        eventually { status(req) == RequisitionStatus.PICKED }
    }

    void 'with more candidates than one batch a poll hands off the batch: never handed off first, oldest first, then the ones handed off longest ago'() {
        given:
        config.set('openboxes.jobs.automaticStateTransitionPollingJob.batchSize', 5)
        config.set('openboxes.jobs.automaticStateTransitionJob.enabled', false)
        Map f = fixture(100, 12)
        List<String> c = f.oldestFirst
        onlyOwnCandidates()
        recordTransitionJobs()

        when:
        List<String> poll1 = poll(c[0..4])
        List<String> poll2 = poll(c[5..9])
        List<String> poll3 = poll(c[10..11] + c[0..2])

        then:
        poll1 as Set == c[0..4] as Set
        poll2 as Set == c[5..9] as Set
        poll3 as Set == (c[10..11] + c[0..2]) as Set
        [poll1, poll2, poll3]*.size() == [5, 5, 5]

        and: 'none of the orders that are not fully picked ever got a job'
        !(poll1 + poll2 + poll3).any { it in f.waiting }
        f.oldestFirst.every { status(it) == RequisitionStatus.PICKING }
    }
}
