package com.example.mikucamera.ai

import org.junit.Assert.assertEquals
import org.junit.Test
import java.net.SocketTimeoutException

class AiModelFetcherTest {

    @Test
    fun buildModelsUrlSupportsAllPresets() {
        assertEquals(
            "https://api.openai.com/v1/models",
            AiModelFetcher.buildModelsUrl("https://api.openai.com/v1/", AiServicePreset.OPENAI)
        )
        assertEquals(
            "https://proxy.example.com/v1/models",
            AiModelFetcher.buildModelsUrl("https://proxy.example.com/v1", AiServicePreset.CUSTOM_OPENAI)
        )
        assertEquals(
            "https://ark.cn-beijing.volces.com/api/v3/models",
            AiModelFetcher.buildModelsUrl("https://ark.cn-beijing.volces.com/api/v3", AiServicePreset.VOLCENGINE_ARK)
        )
        assertEquals(
            "https://generativelanguage.googleapis.com/v1beta/models",
            AiModelFetcher.buildModelsUrl("https://generativelanguage.googleapis.com", AiServicePreset.GEMINI)
        )
        assertEquals(
            "https://generativelanguage.googleapis.com/v1beta/models",
            AiModelFetcher.buildModelsUrl("https://generativelanguage.googleapis.com/v1beta", AiServicePreset.GEMINI)
        )
        assertEquals(
            "https://dashscope.aliyuncs.com/compatible-mode/v1/models",
            AiModelFetcher.buildModelsUrl("https://dashscope.aliyuncs.com", AiServicePreset.QWEN)
        )
        assertEquals(
            "https://dashscope.aliyuncs.com/compatible-mode/v1/models",
            AiModelFetcher.buildModelsUrl("https://dashscope.aliyuncs.com/compatible-mode/v1", AiServicePreset.QWEN)
        )
    }

    @Test(expected = IllegalArgumentException::class)
    fun buildModelsUrlRejectsBlankUrl() {
        AiModelFetcher.buildModelsUrl("   ", AiServicePreset.OPENAI)
    }

    @Test
    fun filterModelsPreservesOrderFiltersCaseInsensitivelyAndCapsAtEight() {
        val models = (1..12).map { "model-$it" } + listOf("GPT-Image-1", "gpt-image-2", "gpt-image-2.5", "gpt-4o", "gpt-image-3", "gpt-image-4", "gpt-image-5", "gpt-image-6", "gpt-image-7")

        val unfiltered = AiModelFetcher.filterModels(models, "")
        assertEquals((1..8).map { "model-$it" }, unfiltered)

        val filtered = AiModelFetcher.filterModels(models, "GPT-IMAGE")
        assertEquals(
            listOf(
                "GPT-Image-1",
                "gpt-image-2",
                "gpt-image-2.5",
                "gpt-image-3",
                "gpt-image-4",
                "gpt-image-5",
                "gpt-image-6",
                "gpt-image-7"
            ),
            filtered
        )
        assertEquals(emptyList<String>(), AiModelFetcher.filterModels(models, "nonexistent-model"))
    }

    @Test
    fun classifyFailureMapsCommonStatusesAndFallback() {
        assertEquals("自动获取失败（Key 无效或无权限）", AiModelFetcher.classifyFailure(statusCode = 401))
        assertEquals("自动获取失败（Key 无效或无权限）", AiModelFetcher.classifyFailure(statusCode = 403))
        assertEquals("自动获取失败（接口不支持）", AiModelFetcher.classifyFailure(statusCode = 404))
        assertEquals("自动获取失败（请求过多）", AiModelFetcher.classifyFailure(statusCode = 429))
        assertEquals("自动获取失败（网络超时）", AiModelFetcher.classifyFailure(error = SocketTimeoutException("timeout")))
        assertEquals("自动获取失败", AiModelFetcher.classifyFailure(statusCode = 500))
        assertEquals("自动获取失败", AiModelFetcher.classifyFailure(error = IllegalStateException("boom")))
    }
}
