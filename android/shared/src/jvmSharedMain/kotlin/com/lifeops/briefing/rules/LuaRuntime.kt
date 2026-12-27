package com.lifeops.briefing.rules

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import org.luaj.vm2.Globals
import org.luaj.vm2.LoadState
import org.luaj.vm2.LuaError
import org.luaj.vm2.LuaTable
import org.luaj.vm2.LuaValue
import org.luaj.vm2.Varargs
import org.luaj.vm2.compiler.LuaC
import org.luaj.vm2.lib.Bit32Lib
import org.luaj.vm2.lib.DebugLib
import org.luaj.vm2.lib.OneArgFunction
import org.luaj.vm2.lib.PackageLib
import org.luaj.vm2.lib.StringLib
import org.luaj.vm2.lib.TableLib
import org.luaj.vm2.lib.TwoArgFunction
import org.luaj.vm2.lib.VarArgFunction
import org.luaj.vm2.lib.jse.JseBaseLib
import org.luaj.vm2.lib.jse.JseMathLib
import java.time.LocalDate
import java.time.format.TextStyle
import java.time.temporal.ChronoUnit
import java.util.Locale

private const val MAX_TEXT = 100_000
private const val MAX_DEPTH = 20

/** What scripts must not reach: files, loading code, and ways to swallow the time limit. */
private val REMOVED = listOf(
    "dofile", "loadfile", "load", "loadstring", "require", "module", "package",
    "collectgarbage", "print", "pcall", "xpcall", "debug",
)

/** Thrown from inside the script to stop it; an [Error], so no Lua code can catch it. */
private class TooLong : Error()

/**
 * Lua (LuaJ, plain Java). The script sees each routine by name and the helpers
 * of [LUA_PRELUDE]; it attaches `function gym.check()` and `function gym.done()`.
 * A runaway script is stopped and surfaces as an error.
 */
class LuaRuntime(private val maxInstructions: Int = 3_000_000) : ScriptRuntime {
    override suspend fun run(script: String, input: String): String = withContext(Dispatchers.Default) {
        // LuaJ keeps the string library in a static, so runs take turns.
        synchronized(LuaRuntime::class.java) { evaluate(script, JSONObject(input)) }
    }

    private fun evaluate(script: String, input: JSONObject): String {
        val globals = sandbox()
        val setHook = globals.get("debug").get("sethook")
        REMOVED.forEach { globals.set(it, LuaValue.NIL) }
        try {
            val finish = globals.load(LUA_PRELUDE, "=lifeops").call(toLua(input))
            val chunk = globals.load(script, "=script")
            setHook.invoke(LuaValue.varargsOf(arrayOf(stop, LuaValue.valueOf(""), LuaValue.valueOf(maxInstructions))))
            chunk.call()
            val answer = toJson(finish.call(), 0) as? JSONObject ?: JSONObject()
            return finishAnswer(answer, input)
        } catch (e: TooLong) {
            error("The script ran too long. Look for a loop that never ends.")
        } catch (e: StackOverflowError) {
            error("The script calls itself too deeply.")
        } catch (e: OutOfMemoryError) {
            error("The script uses too much memory.")
        } catch (e: LuaError) {
            error(readable(e.message ?: "The script failed"))
        }
    }

    private val stop = object : VarArgFunction() {
        override fun invoke(args: Varargs): Varargs = throw TooLong()
    }

    private fun sandbox(): Globals {
        val globals = Globals()
        listOf(JseBaseLib(), PackageLib(), Bit32Lib(), TableLib(), StringLib(), JseMathLib(), DebugLib())
            .forEach { globals.load(it) }
        LoadState.install(globals)
        LuaC.install(globals)
        // One call could otherwise take all the memory.
        val string = globals.get("string")
        string.set("rep", object : VarArgFunction() {
            override fun invoke(args: Varargs): Varargs {
                val text = args.checkjstring(1)
                val times = args.checkint(2).coerceAtLeast(0)
                if (text.length.toLong() * times > MAX_TEXT) throw LuaError("string.rep result is too long")
                return LuaValue.valueOf(text.repeat(times))
            }
        })
        globals.set("add_days", object : TwoArgFunction() {
            override fun call(day: LuaValue, n: LuaValue): LuaValue =
                LuaValue.valueOf(date(day).plusDays(n.checklong()).toString())
        })
        globals.set("days_between", object : TwoArgFunction() {
            override fun call(from: LuaValue, to: LuaValue): LuaValue =
                LuaValue.valueOf(ChronoUnit.DAYS.between(date(from), date(to)).toInt())
        })
        globals.set("weekday_of", object : OneArgFunction() {
            override fun call(day: LuaValue): LuaValue =
                LuaValue.valueOf(date(day).dayOfWeek.getDisplayName(TextStyle.SHORT, Locale.US))
        })
        return globals
    }

    private fun date(value: LuaValue): LocalDate = try {
        LocalDate.parse(value.checkjstring().take(10))
    } catch (e: java.time.format.DateTimeParseException) {
        throw LuaError("not a date: ${value.tojstring()} (write it like 2027-01-04)")
    }

    /** The prelude's answer in the shape [RuleEngine] reads, with saved values as a `set_state` action. */
    private fun finishAnswer(answer: JSONObject, input: JSONObject): String {
        val routines = answer.optJSONObject("routines") ?: JSONObject()
        routines.keys().forEach { id ->
            val change = routines.getJSONObject(id)
            if (change.remove("clear_next") != null) change.put("next", JSONObject.NULL)
        }
        val before = input.optJSONObject("state")?.optJSONObject("lua") ?: JSONObject()
        val after = answer.optJSONObject("lua") ?: JSONObject()
        val actions = JSONArray()
        // First, so the cap on actions never drops it.
        if (canonical(before) != canonical(after) && !isEmpty(after)) {
            val key = "lua:state:${input.getString("now")}:${canonical(after).hashCode()}"
            actions.put(
                JSONObject().put("key", key).put("type", "set_state").put("args", JSONObject().put("lua", after)),
            )
        }
        val asked = answer.optJSONArray("actions") ?: JSONArray()
        for (i in 0 until asked.length()) actions.put(asked.get(i))
        return JSONObject()
            .put("routines", routines)
            .put("nudges", answer.optJSONArray("nudges") ?: JSONArray())
            .put("actions", actions)
            .toString()
    }

    /** Nothing saved and no done() to follow. */
    private fun isEmpty(state: JSONObject): Boolean =
        state.keys().asSequence().all { (state.opt(it) as? JSONObject)?.length() == 0 || (state.opt(it) as? JSONArray)?.length() == 0 }

    private fun canonical(value: Any?): String = when (value) {
        is JSONObject -> value.keys().asSequence().toList().sorted()
            .filterNot { (value.opt(it) as? JSONObject)?.length() == 0 || (value.opt(it) as? JSONArray)?.length() == 0 }
            .joinToString(",", "{", "}") { "${JSONObject.quote(it)}:${canonical(value.opt(it))}" }
        is JSONArray -> (0 until value.length()).joinToString(",", "[", "]") { canonical(value.opt(it)) }
        is String -> JSONObject.quote(value)
        is Number -> value.toDouble().toString()
        else -> value.toString()
    }

    private fun toLua(value: Any?): LuaValue = when (value) {
        is JSONObject -> LuaTable().also { table ->
            value.keys().forEach { table.set(it, toLua(value.get(it))) }
        }
        is JSONArray -> LuaTable().also { table ->
            for (i in 0 until value.length()) table.set(i + 1, toLua(value.get(i)))
        }
        is Boolean -> LuaValue.valueOf(value)
        is Int -> LuaValue.valueOf(value)
        is Number -> LuaValue.valueOf(value.toDouble())
        is String -> LuaValue.valueOf(value)
        else -> LuaValue.NIL
    }

    /** A table with keys 1..n is a list; an empty one reads as an empty object. */
    private fun toJson(value: LuaValue, depth: Int): Any {
        if (depth > MAX_DEPTH) throw LuaError("A saved table is nested too deeply, or contains itself")
        return when (value.type()) {
            LuaValue.TBOOLEAN -> value.toboolean()
            LuaValue.TNUMBER -> {
                val n = value.todouble()
                if (!n.isFinite()) JSONObject.NULL else if (n == Math.rint(n)) n.toLong() else n
            }
            LuaValue.TSTRING -> value.tojstring()
            LuaValue.TTABLE -> {
                val table = value.checktable()
                val keys = mutableListOf<LuaValue>()
                var key = LuaValue.NIL
                while (true) {
                    val entry = table.next(key)
                    key = entry.arg1()
                    if (key.isnil()) break
                    keys.add(key)
                }
                val length = table.rawlen()
                if (length > 0 && keys.size == length && keys.all { it.isinttype() && it.toint() in 1..length }) {
                    JSONArray((1..length).map { toJson(table.get(it), depth + 1) })
                } else {
                    JSONObject().also { json -> keys.forEach { json.put(it.tojstring(), toJson(table.get(it), depth + 1)) } }
                }
            }
            else -> JSONObject.NULL
        }
    }

    /** "script:3 attempt to ..." becomes "Line 3: attempt to ...". */
    private fun readable(message: String): String {
        val line = Regex("script:(\\d+):?\\s*").find(message) ?: return message
        val rest = message.removeRange(line.range).trim().removePrefix("lifeops:").trim()
        return "Line ${line.groupValues[1]}: $rest"
    }
}
