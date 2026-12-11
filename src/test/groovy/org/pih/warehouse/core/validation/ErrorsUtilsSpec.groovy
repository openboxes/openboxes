package org.pih.warehouse.core.validation

import org.springframework.validation.BeanPropertyBindingResult
import org.springframework.validation.Errors
import org.springframework.validation.ObjectError
import spock.lang.Specification

class ErrorsUtilsSpec extends Specification {

    void 'rejectWithErrorsOf should add every source error to the target keeping its codes and arguments'() {
        given:
        Errors source = new BeanPropertyBindingResult(new Object(), 'inventoryItem')
        source.reject('inventoryItem.lotNumber.maxSize.exceeded', ['lotNumber', 'Inventory Item', 'LOT', 100] as Object[], 'default')
        Errors target = new BeanPropertyBindingResult(new Object(), 'recordInventoryCommand')

        when:
        ErrorsUtils.rejectWithErrorsOf(target, source)

        then:
        assert target.errorCount == 1
        ObjectError error = target.globalError
        assert error.objectName == 'recordInventoryCommand'
        assert error.codes == source.globalError.codes
        assert error.arguments == ['lotNumber', 'Inventory Item', 'LOT', 100] as Object[]
        assert error.defaultMessage == 'default'
    }
}
