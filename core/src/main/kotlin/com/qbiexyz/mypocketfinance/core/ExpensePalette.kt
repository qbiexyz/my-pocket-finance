package com.qbiexyz.mypocketfinance.core

/** All configured categories participate, even in months with no spending in that category. */
object ExpensePalette {
    fun slots(categories: List<Category>, major: String? = null, size: Int): Map<String, Int> {
        require(size > 0)
        val keys = if (major == null) categories.map { it.major }.distinct()
            else categories.filter { it.major == major }.map { it.id }
        return keys.mapIndexed { index, key -> key to index % size }.toMap()
    }
}
