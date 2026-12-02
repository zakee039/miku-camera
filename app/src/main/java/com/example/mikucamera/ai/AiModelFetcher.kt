package com.example.mikucamera.ai

import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.SocketTimeoutException
import java.net.URL
import java.util.concurrent.atomic.AtomicReference

/** Fetches and filters available model IDs from the configured API endpoint. */
object AiModelFetcher {
    const val MAX_VISIBLE_MODELS = 8

    sealed class ModelFetchResult {
        data class Success(val models: List<String>) : ModelFetchResult()
        data class Failure(val displayMessage: String) : ModelFetchResult()
    }

    fun buildModelsUrl(baseUrl: String, preset: AiServicePreset): String {
        require(baseUrl.trim().isNotBlank()) { "Base URL 不能为空" }
        val base = AiImageClient.normalizeBaseUrl(baseUrl)
        return when {
            preset.useGeminiProtocol -> {
                if (base.endsWith("/v1beta") || base.endsWith("/v1")) "$base/models" else "$base/v1beta/models"
            }
            preset.useQwenProtocol -> {
                if (base.endsWith("/compatible-mode/v1") || base.endsWith("/v1")) "$base/models" else "$base/compatible-mode/v1/models"
            }
            else -> "$base/models"
        }
    }

    fun parseModelIds(body: String): List<String> {
        val root = runCatching { JSONObject(body) }.getOrNull() ?: return emptyList()
        val parsed = ArrayList<String>()
        val dataArray = root.optJSONArray("data")
        if (dataArray != null) {
            for (i in 0 until dataArray.length()) {
                val obj = dataArray.optJSONObject(i)
                val id = obj?.optString("id")?.takeIf { it.isNotBlank() }
                    ?: dataArray.optString(i).takeIf { it.isNotBlank() }
                if (id != null) parsed.add(id.trim())
            }
        }
        if (parsed.isEmpty()) {
            val modelsArray = root.optJSONArray("models")
            if (modelsArray != null) {
                for (i in 0 until modelsArray.length()) {
                    val obj = modelsArray.optJSONObject(i)
                    val name = obj?.optString("name")?.takeIf { it.isNotBlank() }?.removePrefix("models/")
                        ?: obj?.optString("id")?.takeIf { it.isNotBlank() }
                    if (name != null) parsed.add(name.trim())
                }
            }
        }
        return parsed.filter { it.isNotBlank() }.distinct()
    }

    fun filterModels(models: List<String>, query: String, limit: Int = MAX_VISIBLE_MODELS): List<String> {
        val q = query.trim()
        val filtered = if (q.isEmpty()) {
            models
        } else {
            models.filter { it.contains(q, ignoreCase = true) }
        }
        return filtered.take(limit)
    }

    fun classifyFailure(statusCode: Int? = null, error: Throwable? = null): String = when {
        statusCode == 401 || statusCode == 403 -> "自动获取失败（Key 无效或无权限）"
        statusCode == 404 -> "自动获取失败（接口不支持）"
        statusCode == 429 -> "自动获取失败（请求过多）"
        error is SocketTimeoutException -> "自动获取失败（网络超时）"
        else -> "自动获取失败"
    }

    fun fetchModels(
        baseUrl: String,
        apiKey: String,
        preset: AiServicePreset,
        activeConnection: AtomicReference<HttpURLConnection?>
    ): ModelFetchResult {
        var connection: HttpURLConnection? = null
        return try {
            val url = buildModelsUrl(baseUrl, preset)
            connection = (URL(url).openConnection() as HttpURLConnection).apply {
                requestMethod = "GET"
                connectTimeout = 10_000
                readTimeout = 15_000
                useCaches = false
                setRequestProperty("Accept", "application/json")
                setRequestProperty("Connection", "close")
                if (preset.useGeminiProtocol) {
                    setRequestProperty("x-goog-api-key", apiKey.trim())
                } else {
                    setRequestProperty("Authorization", "Bearer ${apiKey.trim()}")
                }
            }
            activeConnection.set(connection)
            val status = connection.responseCode
            if (status !in 200..299) {
                runCatching { connection.errorStream?.close() }
                return ModelFetchResult.Failure(classifyFailure(statusCode = status))
            }
            val body = connection.inputStream.bufferedReader().use { it.readText() }
            ModelFetchResult.Success(parseModelIds(body))
        } catch (error: Throwable) {
            ModelFetchResult.Failure(classifyFailure(error = error))
        } finally {
            activeConnection.compareAndSet(connection, null)
            runCatching { connection?.disconnect() }
        }
    }
}
