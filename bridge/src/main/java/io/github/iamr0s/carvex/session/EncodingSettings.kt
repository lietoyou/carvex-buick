package io.github.iamr0s.carvex.session

/** Playback preferences sampled once per session. Null means keep the negotiated default. */
data class EncodingSettings(
    val bitrateMbps: Int? = null,
    val outputFps: Int? = null,
    val keyframeSeconds: Int? = null,
    val avc: AvcOptions = AvcOptions.automatic,
) {
    companion object {
        val bitrates = listOf(2, 4, 8, 12, 16, 24)
        val frameRates = 1..240
        val keyframeIntervals = listOf(1, 2, 3)
    }

    fun startingBitrate(automatic: Int, ceiling: Int?): Int {
        val target = bitrateMbps?.times(1_000_000) ?: automatic
        return minOf(target, ceiling ?: target).coerceAtLeast(1_000_000)
    }

    fun canvasFps(receiver: Int, supported: (Int) -> Int?): Int {
        val fixed = outputFps ?: return requireNotNull(supported(receiver)) { "当前画布没有可用的 H.264 帧率" }
        require(fixed in frameRates) { "底层画布输出帧率须在 ${frameRates.first}–${frameRates.last} fps 之间" }
        require(supported(fixed) == fixed) { "当前画布的 H.264 编码器不支持 $fixed fps。请修改画布尺寸或输出帧率。" }
        return fixed
    }

    fun keyframeInterval(host: Int?): Int = keyframeSeconds ?: host ?: 1
}
