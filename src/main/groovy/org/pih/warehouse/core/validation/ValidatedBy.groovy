package org.pih.warehouse.core.validation

import java.lang.annotation.ElementType
import java.lang.annotation.Retention
import java.lang.annotation.RetentionPolicy
import java.lang.annotation.Target

/**
 * Attaches one or more {@link Validator} components to a trait or interface.
 *
 * Any {@link Validatable} class that implements the annotated trait/interface (directly or transitively) will run
 * the given validators in addition to its own. Both validators must be Spring beans.
 *
 * For example:
 *
 *     @ValidatedBy(PaginatesValidator)
 *     trait Paginates { ... }
 *
 *     class XCommand implements Paginates, ObjectValidatable<XCommandValidator> { ... }
 *
 * Calling xCommand.validate() runs both PaginatesValidator and XCommandValidator.
 */
@Retention(RetentionPolicy.RUNTIME)
@Target(ElementType.TYPE)
@interface ValidatedBy {

    /**
     * The validators to run against any {@link Validatable} that implements the annotated trait/interface.
     */
    Class<? extends Validator>[] value()
}
