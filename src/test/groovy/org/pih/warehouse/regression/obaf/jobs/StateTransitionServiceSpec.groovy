package org.pih.warehouse.regression.obaf.jobs

import spock.lang.Specification

import org.pih.warehouse.integration.StateTransitionService

/**
 * StateTransitionService.nextRequisitionIdsForPicked, the selection of the state transition poller, with the
 * candidate query replaced: order, limit, rotation and forgetting.
 */
class StateTransitionServiceSpec extends Specification {

    /** Answers the candidate query with whatever list the feature set last (oldest first, as the query does). */
    static class Candidates {
        List<String> current = []

        List<String> findRequisitionIdsWithFullyPickedPicklist() {
            return new ArrayList<String>(current)
        }
    }

    Candidates candidates = new Candidates()
    StateTransitionService service = new StateTransitionService(requisitionService: candidates)

    List<String> poll(int batchSize) {
        return service.nextRequisitionIdsForPicked(batchSize).ids
    }

    static List<String> ids(String prefix, int count) {
        return (0..<count).collect { "${prefix}${it + 1}".toString() }
    }

    void 'candidates never handed off go first in query order, then the ones handed off longest ago; a new candidate goes before all of them'() {
        given:
        candidates.current = ['a', 'b', 'c', 'd', 'e']

        expect: 'first poll: the oldest two'
        poll(2) == ['a', 'b']

        and: 'never handed off first, in query order'
        poll(2) == ['c', 'd']

        when: 'a new candidate appears after the older ones were handed off'
        candidates.current = ['a', 'b', 'c', 'd', 'e', 'f']

        then: 'the two never handed off go first; then a and b, the ones handed off longest ago'
        poll(4) == ['e', 'f', 'a', 'b']

        and: 'handed off in the same earlier poll: query order kept'
        poll(2) == ['c', 'd']
    }

    void 'a call returns at most batchSize ids and the number of candidates on the list'() {
        given:
        candidates.current = ids('r', count)

        when:
        StateTransitionService.PickedPoll picked = service.nextRequisitionIdsForPicked(batchSize)

        then:
        picked.ids == ids('r', count).take(batchSize)
        picked.candidates == count

        where:
        count | batchSize
        0     | 5
        3     | 5
        5     | 5
        12    | 5
    }

    void 'candidates that never move rotate: every call takes a full batch and each comes back 2 or 3 calls after its last hand-off'() {
        given:
        List<String> all = ids('r', 25)
        candidates.current = all
        Map<String, List<Integer>> handedOffIn = all.collectEntries { [(it): []] }

        when:
        (1..12).each { int call ->
            List<String> batch = poll(10)
            assert batch.size() == 10
            assert batch.unique(false).size() == 10
            batch.each { handedOffIn[it] << call }
        }

        then: 'after three calls each was handed off at least once'
        handedOffIn.every { id, calls -> calls.any { it <= 3 } }

        and: 'from then on the gap between two hand-offs of one candidate is 2 or 3 calls'
        handedOffIn.every { id, calls ->
            (1..<calls.size()).every { int i -> (calls[i] - calls[i - 1]) in [2, 3] }
        }
    }

    void 'a candidate that leaves the list is forgotten and counts as never handed off when it returns'() {
        given:
        candidates.current = ['a', 'b', 'c']

        expect:
        poll(2) == ['a', 'b']
        service.lastHandOff.keySet() == ['a', 'b'] as Set

        when: 'a leaves the list (it moved)'
        candidates.current = ['b', 'c']

        then: 'the record holds only ids of the current list'
        poll(1) == ['c']
        service.lastHandOff.keySet() == ['b', 'c'] as Set

        when: 'a is a candidate again'
        candidates.current = ['a', 'b', 'c']

        then: 'it goes before b and c, which were handed off'
        poll(1) == ['a']
        service.lastHandOff.keySet() == ['a', 'b', 'c'] as Set

        when: 'the list is empty'
        candidates.current = []

        then:
        poll(5) == []
        service.lastHandOff.isEmpty()
    }
}
