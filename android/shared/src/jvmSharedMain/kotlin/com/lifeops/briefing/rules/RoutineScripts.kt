package com.lifeops.briefing.rules

/** Scripts written before Lua define `function rules(input) {` and stay JavaScript. */
fun isJavaScript(script: String): Boolean =
    Regex("""function\s+rules\s*\([^)]*\)\s*\{|\b(const|let|var)\s+rules\s*=""").containsMatchIn(script)

/** Runs a routine script in whichever language it is written in. */
class RoutineScripts(
    private val lua: ScriptRuntime = LuaRuntime(),
    private val javaScript: ScriptRuntime = JavaScriptRuntime(),
) : ScriptRuntime {
    override suspend fun run(script: String, input: String): String =
        (if (isJavaScript(script)) javaScript else lua).run(script, input)
}
