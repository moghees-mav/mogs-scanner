package com.mogs.scanner.core.model

/**
 * The closed set of filters the product offers (spec 4.1). Only the names exist in this slice;
 * no filter is implemented yet. The storage layer persists the name, so adding a filter later is
 * a camera/editor/imaging change, not a schema change.
 */
enum class FilterName {
    Original,
    MagicColor,
    BW,
    Grayscale,
    ShadowRemoval,
}

/**
 * A filter selection plus its parameters. Filters are not implemented in T-06; this is the value
 * the editor stores and the future filter pipeline will read.
 *
 * [parameters] is deliberately an open string map: filter tuning parameters are owned by the
 * filter implementation, and the storage layer cannot validate semantics it does not have.
 */
data class FilterSpec(
    val name: FilterName = FilterName.Original,
    val parameters: Map<String, String> = emptyMap(),
) {
    companion object {
        /** The default filter: identity, no parameters. */
        val DEFAULT: FilterSpec = FilterSpec()
    }
}
