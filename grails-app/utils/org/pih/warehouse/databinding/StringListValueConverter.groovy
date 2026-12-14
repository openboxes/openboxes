package org.pih.warehouse.databinding

import grails.databinding.converters.ValueConverter
import org.springframework.core.GenericTypeResolver

/**
 * A convenience base class for ValueConverters whose input can be given either as a single String or as multiple
 * Strings, such as in a repeated query param: "?x=a&x=b".
 *
 * Use {@link StringValueConverter} instead when the input should only ever be a single value.
 *
 * @param <T> The type that we're converting to.
 */
abstract class StringListValueConverter<T> implements ValueConverter {

    /**
     * Defines how to convert a list of user-input Strings to the necessary data type.
     * If only a single String was given, the list will contain just that one element.
     */
    abstract T convertStrings(List<String> values)

    @Override
    boolean canConvert(Object value) {
        return value instanceof String || value instanceof String[] || value instanceof Collection
    }

    @Override
    Class<?> getTargetType() {
        // The Spring *magic* way of extracting the type from a class.
        return (Class<T>) GenericTypeResolver.resolveTypeArgument(getClass(), StringListValueConverter.class)
    }

    @Override
    Object convert(Object value) {
        return convertStrings(toList(value))
    }

    private static List<String> toList(Object value) {
        if (value instanceof String) {
            return [(String) value]
        }

        // Grails passes repeated query params ("?x=a&x=b") as a String[] (in the order that they appear in the URI).
        if (value instanceof String[]) {
            return ((String[]) value).toList()
        }

        // We can get Collections when the field come from a request body
        Collection collection = (Collection) value
        if (!collection.every { it == null || it instanceof String }) {
            throw new IllegalArgumentException("Expected a list of strings but got: ${collection}")
        }
        return new ArrayList<String>(collection)
    }
}
