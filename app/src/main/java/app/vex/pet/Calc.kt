package app.vex.pet

import org.json.JSONObject
import java.io.File
import java.math.BigDecimal
import java.math.MathContext
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import java.util.Locale
import kotlin.math.abs
import kotlin.math.pow
import kotlin.math.sqrt

class CalcError(msg: String) : Exception(msg)

/**
 * A tiny, safe arithmetic parser (recursive descent). It only understands numbers, + - * / ^ %, brackets
 * and sqrt. Nothing is ever evaluated as code.
 */
object Calc {
    private const val MAX_LEN = 200
    private const val MAX_DEPTH = 40

    private class P(val s: String) {
        var i = 0; var depth = 0
        fun peek(): Char? { while (i < s.length && s[i] == ' ') i++; return if (i < s.length) s[i] else null }
        fun eat(c: Char): Boolean { if (peek() == c) { i++; return true }; return false }

        fun expr(): Pair<Double, Boolean> {
            var (v, _) = term()
            while (true) {
                val c = peek()
                if (c == '+' || c == '-') {
                    i++
                    val (r, pct) = term()
                    // calculator style: 80 + 10% = 88
                    v = if (pct) (if (c == '+') v * (1 + r) else v * (1 - r)) else if (c == '+') v + r else v - r
                } else return v to false
            }
        }
        fun term(): Pair<Double, Boolean> {
            var (v, pct) = power()
            while (true) {
                val c = peek()
                if (c == '*' || c == '/') {
                    i++
                    val (r, _) = power()
                    if (c == '/' && r == 0.0) throw CalcError("Can't divide by zero. Even I know that.")
                    v = if (c == '*') v * r else v / r; pct = false
                } else return v to pct
            }
        }
        fun power(): Pair<Double, Boolean> {
            val (b, pct) = unary()
            if (eat('^')) {
                val (e, _) = power()
                if (abs(e) > 1000) throw CalcError("That exponent is too big.")
                return b.pow(e) to false
            }
            return b to pct
        }
        fun unary(): Pair<Double, Boolean> {
            if (eat('-')) { val (v, p) = unary(); return -v to p }
            if (eat('+')) return unary()
            return postfix()
        }
        fun postfix(): Pair<Double, Boolean> {
            var v = primary()
            if (eat('%')) return v / 100.0 to true
            return v to false
        }
        fun primary(): Double {
            if (++depth > MAX_DEPTH) throw CalcError("Too many brackets.")
            try {
                val c = peek() ?: throw CalcError("That sum ended early.")
                if (c == '(') { i++; val (v, _) = expr(); if (!eat(')')) throw CalcError("Missing a closing bracket."); return v }
                if (c == '√') { i++; val v = primary(); if (v < 0) throw CalcError("No square roots of negatives here."); return sqrt(v) }
                if (s.startsWith("sqrt", i)) { i += 4; val v = primary(); if (v < 0) throw CalcError("No square roots of negatives here."); return sqrt(v) }
                val start = i
                while (i < s.length && (s[i].isDigit() || s[i] == '.')) i++
                if (start == i) throw CalcError("I don't understand '${s.substring(start).take(10)}'.")
                return s.substring(start, i).toDoubleOrNull() ?: throw CalcError("Bad number.")
            } finally { depth-- }
        }
    }

    /** Turn words and symbols people type or say into the parser's alphabet. */
    fun normalise(raw: String): String {
        var s = raw.lowercase(Locale.ROOT).trim().trimEnd('=', '?', '.').trim()
        s = s.replace(Regex("""^(?:calc(?:ulate)?|compute|what(?:'s| is)|whats|how much is|work out)\s+"""), "")
        s = s.replace(Regex("""(\d),(\d{3})"""), "$1$2").replace(Regex("""(\d),(\d{3})"""), "$1$2")
        s = s.replace("×", "*").replace("÷", "/").replace("−", "-").replace("$", "")
        s = s.replace(Regex("""\bsquare root of\b"""), "sqrt ").replace(Regex("""\bmultiplied by\b|\btimes\b"""), "*")
            .replace(Regex("""\bdivided by\b|\bover\b"""), "/").replace(Regex("""\bplus\b|\band\b"""), "+").replace(Regex("""\bminus\b|\btake away\b"""), "-")
            .replace(Regex("""\bpercent\b|\bper cent\b"""), "%").replace(Regex("""\bsquared\b"""), "^2").replace(Regex("""\bcubed\b"""), "^3")
            .replace(Regex("""\bto the power of\b"""), "^")
        s = s.replace(Regex("""(\d)\s*x\s*(\d)"""), "$1*$2").replace(Regex("""(\d)\s*x\s*(\d)"""), "$1*$2")
        return s.replace(Regex("\\s+"), " ").trim()
    }

    fun looksLikeMath(raw: String): Boolean {
        val s = normalise(raw)
        if (s.length > MAX_LEN || s.isEmpty()) return false
        if (!Regex("""^[\d\s.+\-*/^%()√sqrt]+$""").matches(s)) return false
        return s.any { it.isDigit() } && (s.any { it in "+-*/^%√" } || s.contains("sqrt"))
    }

    fun eval(raw: String): Double {
        val s0 = normalise(raw)
        if (s0.length > MAX_LEN) throw CalcError("That's too long for me.")
        // "15% of 80"
        Regex("""^(-?[\d.]+)\s*%\s*of\s+(-?[\d.]+)$""").matchEntire(s0)?.let { m ->
            return m.groupValues[1].toDouble() / 100 * m.groupValues[2].toDouble()
        }
        // "20 is what percent of 80"
        Regex("""^(-?[\d.]+)\s+(?:is\s+)?(?:what|how many)\s*%\s*of\s+(-?[\d.]+)$""").matchEntire(s0)?.let { m ->
            val d = m.groupValues[2].toDouble(); if (d == 0.0) throw CalcError("Can't take a percent of zero.")
            return m.groupValues[1].toDouble() / d * 100
        }
        if (!Regex("""^[\d\s.+\-*/^%()√sqrt]+$""").matches(s0)) throw CalcError("I can only do numbers and + - × ÷ ^ % ( ).")
        val p = P(s0)
        val (v, _) = p.expr()
        if (p.peek() != null) throw CalcError("I got lost at '${s0.substring(p.i).take(10)}'.")
        if (v.isNaN() || v.isInfinite()) throw CalcError("That number is too big for my tentacles.")
        return v
    }

    fun fmt(v: Double): String {
        if (abs(v) >= 1e15 || (abs(v) < 1e-6 && v != 0.0)) return String.format(Locale.ROOT, "%.6g", v)
        val bd = BigDecimal(v).round(MathContext(12)).stripTrailingZeros()
        val plain = bd.toPlainString()
        val neg = plain.startsWith("-"); val body = plain.removePrefix("-")
        val int = body.substringBefore('.'); val frac = body.substringAfter('.', "")
        val grouped = if (int.length > 4) int.reversed().chunked(3).joinToString(",").reversed() else int
        return (if (neg) "-" else "") + grouped + if (frac.isNotEmpty()) ".$frac" else ""
    }

    fun money(v: Double) = "$" + String.format(Locale.ROOT, "%,.2f", v)

    // ---- tips and GST ----
    /** "tip 15% on 80", "tip on 80", "tip 20 percent of 64.50 split 3 ways" */
    fun tip(raw: String): String {
        val s = normalise(raw)
        val pct = Regex("""(\d+(?:\.\d+)?)\s*%""").find(s)?.groupValues?.get(1)?.toDouble() ?: 10.0
        val amount = Regex("""(?:on|of|for)\s+(\d+(?:\.\d+)?)""").find(s)?.groupValues?.get(1)?.toDouble()
            ?: Regex("""(\d+(?:\.\d+)?)(?!\s*%)""").findAll(s).map { it.groupValues[1] }.firstOrNull { "$it%" !in s.replace(" ", "") }?.toDouble()
            ?: throw CalcError("Tip on how much? Try \"tip 15% on 80\".")
        if (pct > 100) throw CalcError("A tip over 100%? Generous, but no.")
        val people = Regex("""split\s+(?:between\s+|by\s+|in\s+)?(\d+)""").find(s)?.groupValues?.get(1)?.toInt()?.coerceIn(1, 100) ?: 1
        val t = amount * pct / 100; val total = amount + t
        val each = if (people > 1) ", or ${money(total / people)} each for $people" else ""
        val hint = if (Regex("""\d\s*%""").containsMatchIn(s)) "" else " (I used 10%, say \"tip 15% on …\" to change)"
        return "Tip ${fmt(pct)}% on ${money(amount)} = ${money(t)}, total ${money(total)}$each$hint"
    }

    /** Australian GST is 10%. add: price + 10%. remove: price / 1.1 (the GST part is price / 11). */
    fun gst(raw: String): String {
        val s = normalise(raw)
        val amount = Regex("""(\d+(?:\.\d+)?)""").find(s)?.groupValues?.get(1)?.toDouble() ?: throw CalcError("GST on how much? Try \"add gst 100\" or \"remove gst 110\".")
        val remove = Regex("""\b(remove|minus|less|ex|excl|exclusive|without|take off|from|inc|incl|inclusive|included|in)\b""").containsMatchIn(s) &&
            !Regex("""\b(add|plus|with|on top)\b""").containsMatchIn(s)
        return if (remove) {
            val ex = amount / 1.1
            "${money(amount)} including GST = ${money(ex)} before GST (GST part ${money(amount - ex)})"
        } else {
            val g = amount * 0.1
            "${money(amount)} + 10% GST (${money(g)}) = ${money(amount + g)}"
        }
    }

    // ---- units ----
    private data class U(val dim: String, val f: Double, val name: String)
    private val UNITS: Map<String, U> = buildMap {
        fun add(dim: String, f: Double, name: String, vararg aliases: String) { aliases.forEach { put(it, U(dim, f, name)) }; put(name, U(dim, f, name)) }
        add("length", 0.001, "mm", "millimetre", "millimetres", "millimeter", "millimeters")
        add("length", 0.01, "cm", "centimetre", "centimetres", "centimeter", "centimeters")
        add("length", 1.0, "m", "metre", "metres", "meter", "meters")
        add("length", 1000.0, "km", "kilometre", "kilometres", "kilometer", "kilometers", "kms", "k")
        add("length", 0.0254, "in", "inch", "inches")
        add("length", 0.3048, "ft", "foot", "feet")
        add("length", 0.9144, "yd", "yard", "yards")
        add("length", 1609.344, "mi", "mile", "miles")
        add("length", 1852.0, "nmi", "nautical mile", "nautical miles")
        add("weight", 0.001, "mg", "milligram", "milligrams")
        add("weight", 1.0, "g", "gram", "grams", "gm")
        add("weight", 1000.0, "kg", "kilo", "kilos", "kilogram", "kilograms", "kgs")
        add("weight", 1_000_000.0, "t", "tonne", "tonnes", "ton", "tons")
        add("weight", 28.349523125, "oz", "ounce", "ounces")
        add("weight", 453.59237, "lb", "lbs", "pound", "pounds")
        add("weight", 6350.29318, "st", "stone", "stones")
        add("volume", 1.0, "ml", "millilitre", "millilitres", "milliliter", "milliliters", "mls")
        add("volume", 1000.0, "l", "litre", "litres", "liter", "liters")
        add("volume", 5.0, "tsp", "teaspoon", "teaspoons")
        add("volume", 20.0, "tbsp", "tablespoon", "tablespoons") // Australian tablespoon
        add("volume", 250.0, "cup", "cups") // metric cup
        add("volume", 29.5735, "fl oz", "floz", "fluid ounce", "fluid ounces")
        add("volume", 3785.41, "gal", "gallon", "gallons") // US gallon
        add("volume", 568.261, "pint", "pints") // imperial pint
        add("speed", 1.0, "km/h", "kmh", "kph", "kmph", "kilometres per hour", "kilometers per hour")
        add("speed", 1.609344, "mph", "miles per hour")
        add("speed", 3.6, "m/s", "mps", "metres per second", "meters per second")
        add("speed", 1.852, "knots", "knot", "kn", "kt")
        add("data", 1.0, "B", "byte", "bytes")
        add("data", 1e3, "KB", "kb", "kilobyte", "kilobytes")
        add("data", 1e6, "MB", "mb", "megabyte", "megabytes", "megs")
        add("data", 1e9, "GB", "gb", "gigabyte", "gigabytes", "gigs")
        add("data", 1e12, "TB", "tb", "terabyte", "terabytes")
        add("data", 1024.0, "KiB", "kib")
        add("data", 1024.0 * 1024, "MiB", "mib")
        add("data", 1024.0 * 1024 * 1024, "GiB", "gib")
        add("data", 0.125, "bit", "bits")
        add("data", 125_000.0, "Mb", "megabit", "megabits", "mbit")
    }
    private val TEMPS = mapOf("c" to "°C", "°c" to "°C", "celsius" to "°C", "centigrade" to "°C", "degrees c" to "°C",
        "f" to "°F", "°f" to "°F", "fahrenheit" to "°F", "degrees f" to "°F", "k" to "K", "kelvin" to "K")

    val CONVERT = Regex("""^(?:convert\s+)?(-?\d+(?:\.\d+)?)\s*([a-z°/$ ]+?)\s+(?:to|in|into|as)\s+([a-z°/$ ]+?)\s*\??$""", RegexOption.IGNORE_CASE)

    data class ConvertReq(val amount: Double, val from: String, val to: String)

    fun convertRequest(raw: String): ConvertReq? {
        val s = raw.trim().replace(Regex("""(\d),(\d{3})"""), "$1$2").trimEnd('?', '.')
        val m = CONVERT.matchEntire(s) ?: return null
        return ConvertReq(m.groupValues[1].toDouble(), m.groupValues[2].trim(), m.groupValues[3].trim())
    }

    private fun unit(s: String): U? {
        val k = s.trim()
        return UNITS[k] ?: UNITS[k.lowercase()] ?: UNITS[k.lowercase().removeSuffix("s")]
    }

    /** Units and temperature. Returns null if these aren't both known units (maybe they're currencies). */
    fun convertUnits(req: ConvertReq): String? {
        val tf = TEMPS[req.from.lowercase().removePrefix("degrees ").let { if (it.length == 1 || it.startsWith("°")) it else it }] ?: TEMPS[req.from.lowercase()]
        val tt = TEMPS[req.to.lowercase().removePrefix("degrees ")] ?: TEMPS[req.to.lowercase()]
        if (tf != null && tt != null) {
            val c = when (tf) { "°C" -> req.amount; "°F" -> (req.amount - 32) * 5 / 9; else -> req.amount - 273.15 }
            if (c < -273.15) throw CalcError("That's colder than absolute zero.")
            val out = when (tt) { "°C" -> c; "°F" -> c * 9 / 5 + 32; else -> c + 273.15 }
            return "${fmt(req.amount)} $tf = ${fmt(Math.round(out * 100) / 100.0)} $tt"
        }
        val a = unit(req.from) ?: return null
        val b = unit(req.to) ?: return null
        if (a.dim != b.dim) throw CalcError("Can't turn ${a.dim} into ${b.dim}.")
        val v = req.amount * a.f / b.f
        val note = when { b.name == "tbsp" || a.name == "tbsp" -> " (Australian 20 ml tablespoon)"; b.name == "cup" || a.name == "cup" -> " (metric 250 ml cup)"; else -> "" }
        return "${fmt(req.amount)} ${a.name} = ${fmt(BigDecimal(v).round(MathContext(6)).toDouble())} ${b.name}$note"
    }
}

/**
 * Exchange rates from the free, key-less Frankfurter API (European Central Bank data, weekdays).
 * The last rates are cached on the phone so conversion still works offline, clearly dated.
 */
class Rates(
    private val dir: File,
    private val transport: HttpTransport = UrlTransport(),
    private val clock: () -> Long = System::currentTimeMillis,
    private val isOnline: () -> Boolean = { true },
) {
    companion object {
        const val URL = "https://api.frankfurter.dev/v1/latest"
        const val REFRESH_MS = 6 * 3_600_000L
        val NAMES = mapOf(
            "dollar" to "AUD", "dollars" to "AUD", "aussie dollars" to "AUD", "bucks" to "AUD", "a$" to "AUD", "au$" to "AUD",
            "us dollars" to "USD", "us dollar" to "USD", "usd$" to "USD", "us$" to "USD", "greenbacks" to "USD",
            "euro" to "EUR", "euros" to "EUR", "€" to "EUR", "pound" to "GBP", "pounds" to "GBP", "quid" to "GBP", "£" to "GBP", "sterling" to "GBP",
            "yen" to "JPY", "¥" to "JPY", "kiwi dollars" to "NZD", "nz dollars" to "NZD", "yuan" to "CNY", "rmb" to "CNY",
            "rupee" to "INR", "rupees" to "INR", "baht" to "THB", "won" to "KRW", "rupiah" to "IDR", "peso" to "MXN", "pesos" to "MXN",
            "canadian dollars" to "CAD", "singapore dollars" to "SGD", "hong kong dollars" to "HKD", "francs" to "CHF", "swiss francs" to "CHF",
        )
    }

    private val file get() = File(dir, "rates.json")
    @Volatile private var cache: JSONObject? = null

    private fun load(): JSONObject? = cache ?: try { if (file.exists()) JSONObject(file.readText()).also { cache = it } else null } catch (_: Exception) { null }

    fun code(s: String): String? {
        val k = s.trim().lowercase()
        NAMES[k]?.let { return it }
        if (Regex("^[a-z]{3}$").matches(k)) {
            val c = k.uppercase()
            val rates = load()?.optJSONObject("rates")
            if (c == "EUR" || rates?.has(c) == true || c in setOf("AUD", "USD", "GBP", "NZD", "JPY", "CAD", "CNY", "INR", "SGD", "HKD", "CHF", "THB", "KRW", "IDR", "MXN", "PHP", "MYR", "SEK", "NOK", "DKK", "ZAR", "BRL", "PLN")) return c
        }
        return null
    }

    /** Blocking (call off the main thread). Returns the date label of the rates used. */
    private fun refreshIfNeeded(): Pair<JSONObject?, Boolean> {
        val c = load()
        val fresh = c != null && clock() - c.optLong("fetched_at") < REFRESH_MS
        if (fresh || !isOnline()) return c to fresh
        return try {
            val r = transport.get(URL, mapOf("Accept" to "application/json"), 5_000, 7_000)
            if (r.code !in 200..299) return c to false
            val o = JSONObject(r.body)
            val rates = o.optJSONObject("rates") ?: return c to false
            if (rates.length() == 0) return c to false
            val keep = JSONObject().put("base", o.optString("base", "EUR")).put("date", o.optString("date")).put("rates", rates).put("fetched_at", clock())
            dir.mkdirs(); file.writeText(keep.toString()); cache = keep
            keep to true
        } catch (_: Exception) { c to false }
    }

    fun convert(amount: Double, from: String, to: String): String {
        val (data, live) = refreshIfNeeded()
        data ?: throw CalcError("I need the internet once to fetch exchange rates. After that I keep the last ones for offline use.")
        val base = data.optString("base", "EUR"); val rates = data.getJSONObject("rates")
        fun rate(c: String): Double = if (c == base) 1.0 else rates.optDouble(c, Double.NaN).also { if (it.isNaN()) throw CalcError("I don't have a rate for $c.") }
        val v = amount / rate(from) * rate(to)
        val date = data.optString("date").let { d ->
            try { LocalDate.parse(d).format(DateTimeFormatter.ofPattern("d MMM yyyy", Locale.ENGLISH)) } catch (_: Exception) { d }
        }
        val two = String.format(Locale.ROOT, "%,.2f", v)
        return "${Calc.fmt(amount)} $from = $two $to (rates from $date${if (live) "" else ", saved offline copy"}; ECB reference rates, banks charge more)"
    }
}
