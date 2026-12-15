package org.pih.warehouse.databinding

import org.apache.commons.lang.StringUtils
import org.springframework.stereotype.Component

import org.pih.warehouse.sort.SortParam
import org.pih.warehouse.sort.SortParamList

/**
 * Binds sort query params into a {@link SortParamList}.
 *
 * Supports both "?sort=x,-y" and "?sort=x&sort=-y" formats.
 *
 * A field prefixed with "-" is sorted descending, otherwise ascending.
 *
 * Order is preserved, with earlier fields taking priority over later ones.
 * For example, "?sort=x,-y" should sort ascending by "x", then descending by "y".
 */
@Component
class SortParamListValueConverter extends StringListValueConverter<SortParamList> {

    private static final String PARAM_SEPARATOR = ','
    private static final String DESCENDING_CHAR = '-'

    @Override
    SortParamList convertStrings(List<String> values) {
        SortParamList sortParams = new SortParamList()
        for (String value in values) {
            if (StringUtils.isBlank(value)) {
                continue
            }

            // Split up the sort options if we were given them as a single comma separated param like: "?sort=x,-y,z"
            // Ignore blanks. "?sort=,x, ,," will resolve to a single SortParam for "x".
            for (String param in value.split(PARAM_SEPARATOR)) {
                SortParam sortParam = bindSortParam(param)
                if (sortParam) {
                    sortParams.add(sortParam)
                }
            }
        }
        return sortParams
    }

    /**
     * Params will either be "x" or "-x". The former means sort ascending, and the latter means descending.
     */
    private SortParam bindSortParam(String param) {
        String paramTrimmed = param.trim()
        if (StringUtils.isBlank(paramTrimmed)) {
            return null
        }

        // Only check the descending character if it is at the start. "-x" means x descending.
        // "y-x" means the field named "y-x" ascending.
        String fieldName = paramTrimmed
        boolean ascending = true
        if (paramTrimmed.startsWith(DESCENDING_CHAR)) {
            fieldName = fieldName.substring(1).trim()
            ascending = false
        }

        // A lone descending char (ex: "?sort=-") is ignored.
        return StringUtils.isBlank(fieldName) ? null : new SortParam(fieldName, ascending)
    }
}
