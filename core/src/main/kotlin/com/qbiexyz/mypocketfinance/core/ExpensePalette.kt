package com.qbiexyz.mypocketfinance.core

/** All configured categories participate, even in months with no spending in that category. */
object ExpensePalette {
    /** Keep stable preferences where possible. Resolve collisions only among visible slices. */
    fun visible(preferred: Map<String, Int>, keys: List<String>, size: Int): Map<String, Int> {
        require(size > 0 && keys.distinct().size <= size)
        val free = (0 until size).toMutableSet()
        val assigned = linkedMapOf<String, Int>()
        val ordered = keys.distinct().sorted()
        ordered.forEach { key ->
            val slot = preferred[key]
            if (slot != null && free.remove(slot)) assigned[key] = slot
        }
        ordered.filterNot(assigned::containsKey).forEach { key ->
            assigned[key] = free.first().also { free.remove(it) }
        }
        return assigned
    }

    fun slots(categories: List<Category>, major: String? = null, size: Int): Map<String, Int> {
        require(size > 0)
        val keys = if (major == null) categories.map { it.major }.distinct()
            else categories.filter { it.major == major }.map { it.id }
        return keys.mapIndexed { index, key -> key to index % size }.toMap()
    }
}
