package org.pih.warehouse.sort

import org.hibernate.criterion.Order
import spock.lang.Specification
import spock.lang.Unroll

@Unroll
class SorterSpec extends Specification {

    Sorter sorter = new Sorter()

    void 'getOrder should build an order of the correct direction for sort param #fieldName, ascending: #ascending'() {
        when:
        Order order = sorter.getOrder(new SortParam(fieldName, ascending), fieldNameInQuery)

        then:
        assert order.propertyName == expectedPropertyName
        assert order.ascending == ascending

        where:
        fieldName | ascending | fieldNameInQuery || expectedPropertyName
        'name'    | true      | null             || 'name'
        'name'    | false     | null             || 'name'
        'product' | true      | 'p.name'         || 'p.name'
        'product' | false     | ''               || 'product'
    }

    void 'sort should return the original list when given no sort params'() {
        given:
        List<TestObject> objectsUnsorted = [
                new TestObject(0, "Z", 1),
                new TestObject(1, "A", 1),
                new TestObject(2, "B", 0),
        ]

        when:
        List<TestObject> objectsSorted = sorter.sort(objectsUnsorted, null)

        then:
        assert objectsSorted == objectsUnsorted
    }

    void 'sort should error when given a param that is not a field of the object'() {
        given:
        List<TestObject> objectsUnsorted = [
                new TestObject(0, "A", 0),
        ]

        and:
        SortParamList sortParams = new SortParamList([
                new SortParam("INVALID!", true),
        ])

        when:
        sorter.sort(objectsUnsorted, sortParams)

        then:
        thrown(IllegalArgumentException)
    }

    void 'sort should successfully sort a list of objects by the given sort params'() {
        given:
        List<TestObject> objectsUnsorted = [
                new TestObject(0, "Z", 1),
                new TestObject(1, "A", 1),
                new TestObject(2, "B", 0),
        ]

        and:
        SortParamList sortParams = new SortParamList([
                new SortParam("sortOrder", false),  // descending (ie high to low)
                new SortParam("name", true),        // ascending (ie A-Z)
        ])

        when:
        List<TestObject> objectsSorted = sorter.sort(objectsUnsorted, sortParams)

        then:
        assert objectsSorted.size() == 3
        assert objectsSorted[0].id == 1  // sortOrder: 1, name: A
        assert objectsSorted[1].id == 0  // sortOrder: 1, name: Z
        assert objectsSorted[2].id == 2  // sortOrder: 0, name: B
    }

    void 'sort should treat nulls as the lowest value when sorting ascending'() {
        given:
        TestObject b = new TestObject(0, "B", 0)
        TestObject a = new TestObject(1, "A", 0)
        TestObject nullName = new TestObject(2, null, 0)
        List<TestObject> objectsUnsorted = [b, null, a, nullName]

        and:
        SortParamList sortParams = new SortParamList([new SortParam("name", true)])

        when:
        List<TestObject> objectsSorted = sorter.sort(objectsUnsorted, sortParams)

        then: "null elements and null fields compare as equal, which keeps their original order"
        assert objectsSorted == [null, nullName, a, b]
    }

    void 'sort should handle nulls'() {
        given:
        SortParamList sortParams = new SortParamList([new SortParam("name", true)])
        TestObject a = new TestObject(0, "A", 0)

        expect:
        assert sorter.sort([null, a], sortParams) == [null, a]
        assert sorter.sort([a, null], sortParams) == [null, a]
        assert sorter.sort([null, null], sortParams) == [null, null]
    }

    /**
     * A simple object to use to test sorting behaviour.
     */
    private class TestObject {
        // To uniquely identify a row for making asserts easier.
        int id

        // For use when sorting
        String name
        int sortOrder

        TestObject(int id, String name, int sortOrder) {
            this.id = id
            this.name = name
            this.sortOrder = sortOrder
        }
    }
}
