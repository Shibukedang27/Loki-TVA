package com.loki.agent.bots

/** The quick "Add bot" flow on Home: name, tasks, rules, behaviour. Any step can be skipped. */
object NewBot {
    val STEPS = listOf(
        "name" to "What should this bot be called?",
        "tasks" to "What should it do for you? (tasks, one per line)",
        "rules" to "Any rules it must follow?",
        "behaviour" to "How should it act with you? (tone, style)",
    )
    val TOOLS = setOf("add_reminder", "read_agenda", "web_search")

    fun build(answers: Map<String, String>): Bot {
        fun a(k: String) = answers[k]?.trim().orEmpty()
        val name = a("name").ifEmpty { "New bot" }.take(30)
        val persona = buildList {
            if (a("behaviour").isNotEmpty()) add("How to act with him: ${a("behaviour")}")
            if (a("tasks").isNotEmpty()) add("Your tasks: ${a("tasks")}")
            if (a("rules").isNotEmpty()) add("Rules you must follow: ${a("rules")}")
        }.joinToString("\n").ifEmpty { "A helpful assistant bot." }
        return Bot("", name, "◆", persona, tools = TOOLS, task = a("tasks").take(300), enabled = true, template = "quick")
    }
}
