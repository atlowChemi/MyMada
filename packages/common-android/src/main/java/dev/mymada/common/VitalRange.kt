package dev.mymada.common

data class VitalRange(val low: Int, val high: Int) {
    init { require(low >= 0 && low <= high) }

    fun contains(input: String): Boolean? = input.takeIf { it.isNotEmpty() }?.let {
        it.toIntOrNull()?.let { value -> value in low..high } ?: false
    }

    companion object {
        val ages = listOf("adult", "child", "baby")
        val metrics = listOf("pulse", "breathing", "systolic", "diastolic")
    }
}
