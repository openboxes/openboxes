package org.pih.warehouse.exporter

import groovy.transform.Immutable
import java.lang.reflect.Field
import org.apache.commons.lang.ClassUtils
import org.apache.poi.ss.usermodel.IndexedColors

import org.pih.warehouse.core.reflection.PropertyFields

/**
 * The individual styling behaviours to apply to an Excel sheet. Each {@link ExcelStyle} has a default config,
 * which can be overridden per style via application config (see {@link ExcelStyleConfigResolver}).
 *
 * The config field's name is the key used to override it in application config.
 */
@Immutable(copyWith = true)
class ExcelStyleConfig {

    /**
     * The default background colour to use for banded rows.
     *
     * LIGHT_TURQUOISE was chosen because all of POI's grey options are too dark.
     * This was the least disruptive option that also (supposedly) prints well.
     */
    static final IndexedColors DEFAULT_BANDING_COLOR = IndexedColors.LIGHT_TURQUOISE

    /**
     * The name and type of every config option, so that we can look up an override for each of them.
     * Primitive types are boxed so that an option without an override can be represented as null.
     */
    static final Map<String, Class> OPTION_TYPES = PropertyFields.getPropertyFields(ExcelStyleConfig)
            .collectEntries { Field field -> [(field.name): ClassUtils.primitiveToWrapper(field.type)] }
            .asImmutable()

    /**
     * true to make the text of the header row bold.
     */
    boolean boldHeader

    /**
     * true to freeze the header row so that it stays visible when scrolling.
     */
    boolean frozenHeader

    /**
     * true to add filter and sort dropdowns to the header row.
     */
    boolean filterableHeader

    /**
     * true to draw borders around every cell (so that the table has a grid when printed).
     */
    boolean borders

    /**
     * true to give every second data row a background colour (for making rows visually distinct from each other).
     */
    boolean banding

    /**
     * The background colour of banded rows. Only used if {@link #banding} is true.
     * When overriding via application config, use the name of the colour. Ex: "LIGHT_GREEN"
     */
    IndexedColors bandingColor

    /**
     * true to size the columns to fit their contents, wrap any text that is too wide for its column,
     * and size the rows to fit their wrapped text.
     */
    boolean fitToContent
}
