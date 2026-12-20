package dev.porthub.ports

import java.io.File

/**
 * Generic CPU policy for the heavy setup processes (pmu convert/android-data/unpack/fmod, Unity patcher, shader
 * translation): keeps them off the prime core(s) and little cores, caps their width, and lowers their priority so
 * the UI stays responsive. It reads only standard Linux sysfs paths and Android's toybox tools; when the topology
 * or tools can't be read it returns an empty prefix and leaves the process alone.
 */
internal object LowHeat {
    private const val MAX_CPUS = 4
    private const val NICE = 10

    private val online: List<Int> by lazy { readOnline() }
    private val selected: List<Int> by lazy { selectCpus(online, readCapacity(), readMaxFreq()) }
    private val commandPrefix: List<String> by lazy { buildPrefix() }

    /** CPUs selected for long conversions, capped to four. */
    fun cpus(): List<Int> = selected

    /** Number of worker threads to pass to pmu (`textures.threads`), never more than the selected CPUs. */
    fun threads(): Int = selected.size.takeIf { it > 0 }?.coerceAtMost(MAX_CPUS)
        ?: Runtime.getRuntime().availableProcessors().coerceIn(1, MAX_CPUS)

    /** Prefix (`nice -n 10 taskset <mask>`) for a heavy child process; empty when neither tool is available. */
    fun prefix(): List<String> = commandPrefix

    /** Human-readable effective policy for logs/reports (which CPUs, mask, prefix and tools were found). */
    fun describe(): String {
        val cpus = cpus()
        val mask = mask(cpus) ?: "none"
        val pre = prefix().joinToString(" ").ifEmpty { "none" }
        val nice = findTool("nice") != null
        val taskset = findTool("taskset") != null
        return "cpus=${cpus.joinToString(",")} mask=$mask threads=${threads()} prefix='$pre' nice=$nice taskset=$taskset"
    }

    /** Hex mask for toybox `taskset`, or null when [cpus] is empty or has an index outside a 64-bit mask. */
    internal fun mask(cpus: List<Int>): String? {
        if (cpus.isEmpty() || cpus.any { it < 0 || it >= 64 }) return null
        var mask = 0L
        for (cpu in cpus) mask = mask or (1L shl cpu)
        return java.lang.Long.toHexString(mask)
    }

    /**
     * Picks the coolest cluster without falling back to all cores:
     *  - 3+ clusters: all clusters except the slowest (little) and fastest (prime), capped to four CPUs;
     *  - 2 clusters: the upper one when it has at least two CPUs (there is no separate prime cluster), else the lower;
     *  - 1 cluster or no readable capacities/frequencies: the first four online CPUs.
     * `cpu_capacity` is preferred over `cpuinfo_max_freq`, which some kernels don't expose.
     */
    internal fun selectCpus(online: List<Int>, capacity: Map<Int, Int>, maxFreq: Map<Int, Long>): List<Int> {
        val all = online.filter { it >= 0 }.distinct().sorted()
        if (all.isEmpty()) return emptyList()
        val cap = all.mapNotNull { cpu -> capacity[cpu]?.takeIf { it > 0 }?.let { cpu to it.toLong() } }.toMap()
        val freq = all.mapNotNull { cpu -> maxFreq[cpu]?.takeIf { it > 0 }?.let { cpu to it } }.toMap()
        val metric = when {
            cap.size == all.size && cap.values.distinct().size >= 2 -> cap
            freq.size == all.size && freq.values.distinct().size >= 2 -> freq
            else -> emptyMap()
        }
        if (metric.isEmpty()) return all.take(MAX_CPUS)
        val levels = metric.values.distinct().sorted()
        val groups = levels.map { level -> metric.filterValues { it == level }.keys.sorted() }
        val chosen = when {
            groups.size >= 3 -> groups.subList(1, groups.size - 1).flatten()
            groups.size == 2 -> if (groups[1].size >= 2) groups[1] else groups[0]
            else -> groups[0]
        }
        return chosen.sorted().take(MAX_CPUS)
    }

    private fun buildPrefix(): List<String> {
        val out = ArrayList<String>()
        findTool("nice")?.let { out += listOf(it, "-n", NICE.toString()) }
        val cpus = selected
        val mask = mask(cpus)
        val all = online.filter { it >= 0 }.distinct().sorted()
        if (mask != null && cpus != all) {
            findTool("taskset")?.let { out += listOf(it, mask) }
        }
        return out
    }

    private fun findTool(name: String): String? =
        listOf("/system/bin/$name", "/system/xbin/$name").firstOrNull { File(it).canExecute() }

    private fun readOnline(): List<Int> =
        runCatching {
            File("/sys/devices/system/cpu/online").readText().trim().split(',').flatMap { part ->
                val range = part.trim().split('-', limit = 2)
                when {
                    range.size == 2 -> {
                        val a = range[0].trim().toIntOrNull()
                        val b = range[1].trim().toIntOrNull()
                        if (a != null && b != null && a >= 0 && b >= a) (a..b).toList() else emptyList()
                    }
                    else -> listOfNotNull(part.trim().toIntOrNull()?.takeIf { it >= 0 })
                }
            }
        }.getOrNull()?.takeIf { it.isNotEmpty() }
            ?: (0 until Runtime.getRuntime().availableProcessors()).toList()

    private fun readCapacity(): Map<Int, Int> = readCpuFiles { cpu ->
        File("/sys/devices/system/cpu/cpu$cpu/cpu_capacity").readText().trim().toIntOrNull()
    }

    private fun readMaxFreq(): Map<Int, Long> = readCpuFiles { cpu ->
        File("/sys/devices/system/cpu/cpu$cpu/cpufreq/cpuinfo_max_freq").readText().trim().toLongOrNull()
    }

    private fun <T : Number> readCpuFiles(read: (Int) -> T?): Map<Int, T> =
        online.mapNotNull { cpu ->
            runCatching { read(cpu) }.getOrNull()?.takeIf { it.toLong() > 0 }?.let { cpu to it }
        }.toMap()
}
