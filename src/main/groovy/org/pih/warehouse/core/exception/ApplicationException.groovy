package org.pih.warehouse.core.exception

import groovy.transform.InheritConstructors

/**
 * Generic base class for all custom application exceptions.
 *
 * We don't include the HTTP error code at this point, nor do we localize any exception messages. The exception itself
 * is designed to be simple. We leave the processing to {@link org.pih.warehouse.core.CustomErrorsController}.
 */
@InheritConstructors
abstract class ApplicationException extends RuntimeException {

}
