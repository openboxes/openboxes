package org.pih.warehouse.exporter

import groovy.transform.Immutable
import org.apache.poi.ss.usermodel.VerticalAlignment

/**
 * Changes to apply on top of a base {@link org.apache.poi.ss.usermodel.CellStyle}.
 * These are overrides. A null means leave that particular setting unchanged.
 *
 * Each field here must be applied to the style in {@link CellStyleProvider#applyOverrides}.
 */
@Immutable
class CellStyleOverrides {

    // Common use cases are made static to avoid reconstructing them per cell.
    static final CellStyleOverrides WRAP_TEXT = new CellStyleOverrides(wrapText: true)
    static final CellStyleOverrides ALIGN_TOP = new CellStyleOverrides(verticalAlignment: VerticalAlignment.TOP)
    static final CellStyleOverrides TABLE_BORDERS = new CellStyleOverrides(tableBorders: true)

    /**
     * true to wrap text that is too wide for the cell onto multiple lines.
     */
    Boolean wrapText

    /**
     * Where to align the content vertically within the cell.
     */
    VerticalAlignment verticalAlignment

    /**
     * true to draw thin borders around all sides of the cell, false to remove all borders from the cell.
     */
    Boolean tableBorders
}
