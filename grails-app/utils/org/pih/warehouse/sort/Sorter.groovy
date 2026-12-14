package org.pih.warehouse.sort

import org.apache.commons.lang.StringUtils
import org.hibernate.criterion.Order
import org.springframework.beans.BeanUtils
import org.springframework.stereotype.Component

/**
 * Methods for sorting a dataset via use of {@link SortParam}.
 */
@Component
class Sorter {

    /**
     * Builds a Hibernate {@link Order} for a Criteria query with the direction from the sort param. Sorts by
     * fieldNameInQuery when provided (for when the query name differs from sortParam.fieldName, e.g. an aliased
     * column like "p.productCode"), otherwise falls back to sortParam.fieldName.
     */
    Order getOrder(SortParam sortParam, String fieldNameInQuery = null) {
        String fieldNameToUse = StringUtils.isBlank(fieldNameInQuery) ? sortParam.fieldName : fieldNameInQuery
        return sortParam.ascending ? Order.asc(fieldNameToUse) : Order.desc(fieldNameToUse)
    }

    /**
     * Sorts a given list of objects into a new list using the provided sort parameters.
     *
     * Nulls are sorted first when ascending and last when descending. This matches Groovy's default sorting,
     * and MySQL's ORDER BY.
     *
     * @return A newly created, sorted list.
     */
    public <T> List<T> sort(List<T> toSort, SortParamList sortParams) {
        if (!toSort || !sortParams) {
            return toSort
        }

        T firstNonNull = toSort.find { it != null }
        if (firstNonNull == null) {
            return toSort
        }
        validateClassHasFieldGetters(firstNonNull.class, sortParams.sortParams.fieldName)

        // Returns a new list so as to not modify the given one.
        return toSort.toSorted{ a, b -> compare(a, b, sortParams) }
    }

    /**
     * Validates that each given field has an associated getter on the given class. These can be via
     * fields on the object or its parents (including traits), or via transient fields/getters.
     */
    private void validateClassHasFieldGetters(Class clazz, List<String> fieldNames) {
        for (String fieldName in fieldNames) {
            if (!BeanUtils.getPropertyDescriptor(clazz, fieldName)?.readMethod) {
                throw new IllegalArgumentException("Invalid sort param. Class ${clazz} has no property ${fieldName}")
            }
        }
    }

    /**
     * Compares two object instances using the given list of sorting conditions/fields. Will loop through all of the
     * given conditions until we find a difference between the given objects or we run out of conditions (in which
     * case the objects are deemed to be equivalent for the purposes of sorting).
     *
     * For each field/param:
     * If ascending == true,      returns 1 if a > b, 0 if a == b, and -1 if a < b
     * Else (ascending == false), returns 1 if a < b, 0 if a == b, and -1 if a > b (ie the inverse condition)
     *
     * A null object is treated as having null for every field, and null is less than any non-null value (as per
     * Groovy's <=> operator). As such, a null object is considered equal to an object whose sort fields are all null.
     */
    private <T> Integer compare(T a, T b, SortParamList sortParams) {
        for (SortParam sortParam in sortParams.sortParams) {
            String field = sortParam.fieldName
            Object aValue = a?."${field}"
            Object bValue = b?."${field}"
            Integer comparisonResult = sortParam.ascending ? aValue <=> bValue : bValue <=> aValue
            if (comparisonResult != 0) {
                return comparisonResult
            }
        }
        return 0
    }
}
