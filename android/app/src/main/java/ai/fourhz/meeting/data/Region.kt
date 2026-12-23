package ai.fourhz.meeting.data

/**
 * 服务地区：中国大陆（fourhz.cn）和海外（fourhz.ai）是两套独立的服务，Key 和声纹库互不通用，所以每个地区各存一份 Key 和识别名单。
 * [CUSTOM] 是自建或其他环境的地址，同样单独存 Key。
 */
enum class Region(val id: String) {
    CN("cn"), GLOBAL("global"), CUSTOM("custom");

    companion object {
        fun of(id: String?) = entries.firstOrNull { it.id == id }

        /**
         * 老版本只有一组 stream_url / api_key：没改过地址或用的是构建默认地址的归到中国大陆，其余归到自定义。
         * [saved] 是老的 stream_url，[override] 是老的 stream_override。
         */
        fun legacy(saved: String?, override: Boolean, cnDefault: String, globalDefault: String): Region = when {
            saved.isNullOrBlank() || saved == cnDefault -> CN
            globalDefault.isNotEmpty() && saved == globalDefault -> GLOBAL
            // 老版本里没明确改过、只是旧的官方地址，会随构建环境迁到默认地址
            !override && saved.startsWith("wss://solution.") && saved.contains(".fourhz.cn/") -> CN
            else -> CUSTOM
        }

        /** 第一次安装：系统是中文（简体或大陆地区）默认中国大陆，否则默认海外；构建不提供海外时一律中国大陆。 */
        fun initial(language: String, country: String, hasGlobal: Boolean): Region =
            if (!hasGlobal || language == "zh" || country == "CN") CN else GLOBAL
    }
}
