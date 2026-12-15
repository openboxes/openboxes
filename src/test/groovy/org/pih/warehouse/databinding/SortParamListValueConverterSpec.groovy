package org.pih.warehouse.databinding

import spock.lang.Specification
import spock.lang.Unroll

import org.pih.warehouse.sort.SortParam
import org.pih.warehouse.sort.SortParamList

@Unroll
class SortParamListValueConverterSpec extends Specification {

    SortParamListValueConverter converter = new SortParamListValueConverter()

    void 'convert should return an empty list when given no sort params: #input'() {
        expect:
        assert ((SortParamList) converter.convert(input)).sortParams == []

        where:
        input << ['', [''] as String[], []]
    }

    void 'convert should ignore descending chars that have no field name: #input'() {
        when:
        SortParamList sortParams = (SortParamList) converter.convert(input)

        then:
        assert sortParams.sortParams*.fieldName == expectedFieldNames

        where:
        input                    || expectedFieldNames
        '-'                      || []
        ' - '                    || []
        '-,a'                    || ['a']
        ['-', '-b'] as String[]  || ['b']
    }

    void 'convert should bind a comma separated string to a list of sort params'() {
        when:
        List<SortParam> sortParams = ((SortParamList) converter.convert("-sortOrder,name")).sortParams

        then:
        assert sortParams.size() == 2
        assert sortParams[0].fieldName == "sortOrder"
        assert !sortParams[0].ascending
        assert sortParams[1].fieldName == "name"
        assert sortParams[1].ascending
    }

    void 'convert should support an input structure like: #scenario'() {
        when:
        SortParamList sortParams = (SortParamList) converter.convert(input)

        then:
        assert sortParams.sortParams*.fieldName == ['a', 'b', 'c']
        assert sortParams.sortParams*.ascending == [true, false, true]

        where:
        input                        || scenario
        'a,-b,c'                     || "single string"
        ['a', '-b', 'c'] as String[] || "string array"
        ['a,-b', 'c'] as String[]    || "both single strings and array"
        ['a', '-b', 'c']             || "collection"
    }

    void 'convert should error when given a collection containing non-strings'() {
        given:
        List input = ['a', 1]

        when:
        converter.convert(input)

        then:
        assert converter.canConvert(input)
        thrown(IllegalArgumentException)
    }
}
