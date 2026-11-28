package cn.adgry.maling.data

import java.security.MessageDigest
import java.util.concurrent.ConcurrentHashMap

/**
 * Key 轮转器：同一供应商多 Key 线程安全自动轮转。
 * - 选 Key：优先「未限速且未冷却」的（窗口计数最小优先，负载均衡）
 * - 池合并：主 apiKey 非空且不在 apiKeys 中时，自动纳入轮转池（不再被忽略）
 * - RPM 限速：60s 滑动窗口内请求数达上限 → 本分钟不再选
 * - 冷却：调用方报告 429/超限时 cooldown(key, 60s)，期间跳过
 * - 全部不可用 → 按 (cooldownUntil, count) 均衡回退，避免持续打死首个 Key
 * - 隐私与内存保护：内部状态与最近选 Key 仅以 SHA-256 摘要索引，不常驻明文密钥，并自动清理已移出池的旧状态
 */
object KeyRotator {
    private class KeyState(
        var windowStart: Long = 0L,
        var count: Long = 0L,
        var cooldownUntil: Long = 0L,
    )

    private val states = ConcurrentHashMap<String, KeyState>()  // providerId:sha256(key) -> state
    private val locks = ConcurrentHashMap<String, Any>()        // providerId -> monitor
    private val lastPicked = ConcurrentHashMap<String, String>() // providerId -> stateKey(providerId, key)

    private val HEX_CHARS = "0123456789abcdef".toCharArray()

    /** 测试可替换时钟源 */
    @Volatile
    internal var clock: () -> Long = { System.currentTimeMillis() }

    private const val WINDOW_MS = 60_000L

    private fun lockFor(providerId: String): Any = locks.computeIfAbsent(providerId) { Any() }

    internal fun stateKey(providerId: String, rawKey: String): String {
        val digest = MessageDigest.getInstance("SHA-256")
            .digest(rawKey.toByteArray(Charsets.UTF_8))
        val hex = StringBuilder(digest.size * 2)
        for (b in digest) {
            val v = b.toInt() and 0xFF
            hex.append(HEX_CHARS[v ushr 4])
            hex.append(HEX_CHARS[v and 0x0F])
        }
        return "$providerId:$hex"
    }

    private fun pruneStaleStatesLocked(providerId: String, activeStateKeys: Set<String>) {
        val prefix = "$providerId:"
        states.keys.removeIf { k -> k.startsWith(prefix) && k !in activeStateKeys }
    }

    /** 合并有效 Key 池：保留 apiKeys 顺序，若主 apiKey 非空且未重复则并入池中 */
    internal fun effectivePool(p: ProviderConfig): List<KeyEntry> {
        val seen = LinkedHashSet<String>()
        val result = ArrayList<KeyEntry>(p.apiKeys.size + 1)
        p.apiKeys.forEach { ke ->
            val trimmed = ke.key.trim()
            if (trimmed.isNotEmpty() && seen.add(trimmed)) {
                result.add(if (trimmed == ke.key) ke else ke.copy(key = trimmed))
            }
        }
        val primary = p.apiKey.trim()
        if (primary.isNotEmpty() && seen.add(primary)) {
            result.add(0, KeyEntry(key = primary, label = "主 Key", rpm = 0))
        }
        return result
    }

    fun reportSuccess(p: ProviderConfig, key: String) {
        val trimmed = key.trim()
        if (trimmed.isEmpty()) return
        synchronized(lockFor(p.id)) {
            val st = states[stateKey(p.id, trimmed)] ?: return
            if (st.cooldownUntil <= clock()) {
                st.cooldownUntil = 0L
            }
        }
    }

    fun reportLimit(p: ProviderConfig, key: String, coolMs: Long = 60_000L) {
        val trimmed = key.trim()
        if (trimmed.isEmpty()) return
        synchronized(lockFor(p.id)) {
            val st = states.computeIfAbsent(stateKey(p.id, trimmed)) { KeyState() }
            st.cooldownUntil = clock() + coolMs.coerceAtLeast(0L)
        }
    }

    /** 最近一次 acquire 选中的 Key（兼容旧调用方；内部仅保存 SHA-256 摘要不常驻明文） */
    fun lastKey(p: ProviderConfig): String {
        val lastHash = lastPicked[p.id] ?: return p.apiKey
        val pool = effectivePool(p)
        return pool.firstOrNull { stateKey(p.id, it.key) == lastHash }?.key ?: p.apiKey
    }

    /** 记录一次使用并返回应该用的 Key（按 provider 粒度加锁保证原子性） */
    fun acquire(p: ProviderConfig): String {
        val pool = effectivePool(p)
        if (pool.isEmpty()) {
            synchronized(lockFor(p.id)) {
                pruneStaleStatesLocked(p.id, emptySet())
                lastPicked.remove(p.id)
            }
            return p.apiKey
        }
        synchronized(lockFor(p.id)) {
            val now = clock()
            val activeKeys = HashSet<String>(pool.size * 2)
            val candidates = pool.map { ke ->
                val id = stateKey(p.id, ke.key)
                activeKeys.add(id)
                val st = states.computeIfAbsent(id) { KeyState(windowStart = now) }
                if (now - st.windowStart >= WINDOW_MS) {
                    st.windowStart = now
                    st.count = 0L
                }
                Triple(ke, st, st.cooldownUntil <= now)
            }
            pruneStaleStatesLocked(p.id, activeKeys)
            // 可用 = 未冷却 && (不限速 || 窗口内计数 < rpm)
            val usable = candidates.filter { (ke, st, ok) -> ok && (ke.rpm <= 0 || st.count < ke.rpm) }
            val picked = when {
                usable.isNotEmpty() -> {
                    val (ke, st, _) = usable.minByOrNull { (_, st, _) -> st.count }!!
                    st.count += 1L
                    ke.key
                }
                else -> {
                    val fallback = candidates.minWithOrNull(
                        compareBy<Triple<KeyEntry, KeyState, Boolean>> { (_, st, _) -> st.cooldownUntil }
                            .thenBy { (_, st, _) -> st.count },
                    )
                    fallback?.let { (ke, st, _) ->
                        st.count += 1L
                        ke.key
                    } ?: p.apiKey
                }
            }
            if (picked.isNotBlank()) {
                lastPicked[p.id] = stateKey(p.id, picked)
            }
            return picked
        }
    }

    /** 全部 Key 的即时状态（自动感知 60s 窗口过期，不显示过期 RPM，并清理过期旧 Key 状态） */
    fun snapshot(p: ProviderConfig): List<Pair<KeyEntry, String>> {
        val pool = effectivePool(p)
        synchronized(lockFor(p.id)) {
            val now = clock()
            val activeKeys = pool.mapTo(HashSet(pool.size * 2)) { stateKey(p.id, it.key) }
            pruneStaleStatesLocked(p.id, activeKeys)
            return pool.map { ke ->
                val st = states[stateKey(p.id, ke.key)]
                val status = when {
                    st == null -> "空闲"
                    st.cooldownUntil > now -> "冷却 ${((st.cooldownUntil - now) / 1000L + 1L)}s"
                    else -> {
                        val effectiveCount = if (now - st.windowStart >= WINDOW_MS) 0L else st.count
                        when {
                            ke.rpm > 0 -> "已用 $effectiveCount/${ke.rpm} 每分"
                            effectiveCount == 0L -> "空闲"
                            else -> "活跃"
                        }
                    }
                }
                ke to status
            }
        }
    }

    internal fun stateKeysSnapshotForTest(): Set<String> = states.keys.toSet()

    internal fun lastPickedValuesSnapshotForTest(): Collection<String> = lastPicked.values.toList()

    /** 清空状态（测试或重置配置时使用） */
    internal fun clear(providerId: String? = null) {
        if (providerId == null) {
            states.clear()
            lastPicked.clear()
            locks.clear()
        } else {
            synchronized(lockFor(providerId)) {
                val prefix = "$providerId:"
                states.keys.removeIf { it.startsWith(prefix) }
                lastPicked.remove(providerId)
            }
        }
    }
}
