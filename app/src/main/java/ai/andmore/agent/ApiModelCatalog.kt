package ai.andmore.agent

import ai.andmore.auth.ModelChoice

suspend fun apiModels(http: Http, provider: String, baseUrl: String, key: String): List<ModelChoice> {
    val base = baseUrl.trimEnd('/')
    if (provider != "Gemini") {
        val url = "${base.removeSuffix("/chat/completions").removeSuffix("/responses")}/models"
        val response = http.get(url, headers = mapOf("Authorization" to "Bearer $key"))
        return response["data"].items().mapNotNull { item ->
            val model = item.fields()
            model.str("id").takeIf(String::isNotBlank)?.let { ModelChoice(it, it, declaredReasoning(model)) }
        }.distinctBy { it.id }.sortedBy { it.label }
    }
    val models = mutableListOf<ModelChoice>()
    var next: String? = null
    val seen = mutableSetOf<String>()
    do {
        val response = http.get("$base/models", "pageSize" to "100", "pageToken" to next,
            headers = mapOf("x-goog-api-key" to key))
        models += response["models"].items().mapNotNull {
            val model = it.fields()
            val id = model.str("name").removePrefix("models/")
            if (id.isBlank() || model["supportedGenerationMethods"].items().none { method -> method.text() == "generateContent" }) null
            else ModelChoice(id, model.str("displayName").ifBlank { id })
        }
        next = response.str("nextPageToken").takeIf { it.isNotBlank() && seen.add(it) }
    } while (next != null && seen.size < 10)
    return models.distinctBy { it.id }.sortedBy { it.label }
}
