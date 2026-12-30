// SPDX-License-Identifier: AGPL-3.0-or-later
// Copyright (C) 2026 the "Tableau de bord moto" contributors.
// Added in the "Tableau de bord moto" modified version of OpenCfMoto (2026-12-30).
// Free software under the GNU AGPL v3 or later; see LICENSE and NOTICE.
package dev.zanderp.opencfmoto

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.location.Location
import android.location.LocationManager
import org.json.JSONArray
import org.json.JSONObject
import java.security.SecureRandom
import java.util.Base64
import java.util.Locale
import java.util.concurrent.Executors
import java.util.concurrent.ScheduledFuture
import java.util.concurrent.TimeUnit
import javax.crypto.Cipher
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.PBEKeySpec
import javax.crypto.spec.SecretKeySpec
import kotlin.math.cos
import kotlin.math.hypot

/**
 * Other riders on the map. Two separate things, both off until the rider asks for them:
 *
 * - "Mes potes": a ride with a code. Everyone who has the code sees the others, live. Each position is
 *   encrypted on the phone with a key made from the code, so the server only stores boxes it cannot open.
 *   It ends when the rider leaves, or after twelve hours.
 * - "Autour de toi": the other riders who chose to be seen, within thirty kilometres or so. The position is
 *   rounded to about 500 m before it leaves the phone and again by the server, never sent near home, and
 *   erased fifteen minutes after the last one. Whoever does not show himself sees nobody.
 *
 * The server is a small Postgres database at Supabase; everything it can do is in `serveur/motiq.sql`.
 * Its address is in assets/tdb/serveur.json. While that file is empty nothing here ever goes online.
 */
object TdbRiders {
    private const val PREFS = "tdb_riders"
    private const val LETTERS = "BCDFGHJKLMNPQRSTVWXZ" // no vowels: a code never spells a word
    internal const val CODE_LENGTH = 8
    private const val RIDE_MS = 12 * 3600_000L
    private const val TURN_MS = 5_000L
    private const val STILL_MS = 20_000L
    private const val AROUND_MS = 60_000L
    private const val HOME_M = 1_000.0
    /** Without moving for this long, a rider is stopped. */
    private const val MOVED_MS = 3 * 60_000L
    private const val OLD_FIX_MS = 5 * 60_000L

    internal class Server(val url: String, val key: String)
    internal class Group(val code: String, val since: Long) {
        private val bits = SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256")
            .generateSecret(PBEKeySpec(code.toCharArray(), "motiq-potes-1".toByteArray(), 120_000, 384)).encoded
        val key = SecretKeySpec(bits, 0, 32, "AES")
        val room = hex(bits.copyOfRange(32, 48))
    }

    /** What the rider chose for "Autour de toi". [home] is latitude and longitude, kept on the phone. */
    internal class Around(val nearHome: Boolean, val onlyRiding: Boolean, val home: DoubleArray?)

    /** The page's callbacks: JSON for `__tdbPotes` and `__tdbAutour`. Any thread. */
    @Volatile var friendsListener: ((String) -> Unit)? = null
    @Volatile var aroundListener: ((String) -> Unit)? = null

    @Volatile internal var server: Server? = null
    @Volatile internal var group: Group? = null
    @Volatile internal var around: Around? = null
    private var app: Context? = null
    private var turn: ScheduledFuture<*>? = null
    private var friendsAt = 0L
    private var aroundAt = 0L
    private var movedAt = 0L
    private var shown = false // our line is on the server
    private val random = SecureRandom()
    private val worker = Executors.newSingleThreadScheduledExecutor { job -> Thread(job, "tdb-riders").apply { isDaemon = true } }

    /** True when a server is set. Reads the file once. */
    @Synchronized
    fun ready(context: Context): Boolean {
        if (app == null) {
            app = context.applicationContext
            server = try { config(context.assets.open("tdb/serveur.json").bufferedReader().use { it.readText() }) } catch (_: Exception) { null }
            val p = prefs()
            val code = p?.getString("code", "").orEmpty()
            val since = p?.getLong("since", 0L) ?: 0L
            // The app was closed during the ride: carry on.
            if (server != null && code.isNotEmpty() && System.currentTimeMillis() - since in 0 until RIDE_MS) worker.execute { join(code, since) }
        }
        return server != null
    }

    internal fun config(text: String): Server? {
        val o = JSONObject(text)
        val url = o.optString("url").trim().trimEnd('/')
        val key = o.optString("cle").trim()
        return if (Regex("https://[a-z0-9.-]+").matches(url) && key.length >= 20) Server(url, key) else null
    }

    // ----- A ride with friends -----

    /** "cree", "rejoint" (with [code]) or "quitte". */
    fun friends(context: Context, what: String, code: String) {
        if (!ready(context)) return
        worker.execute {
            when (what) {
                "cree" -> join(newCode(), System.currentTimeMillis())
                "rejoint" -> clean(code)?.let { join(it, System.currentTimeMillis()) } ?: tellFriends("err", "Ce code n'est pas complet.")
                "quitte" -> leave()
            }
        }
    }

    internal fun newCode(): String = String(CharArray(CODE_LENGTH) { LETTERS[random.nextInt(LETTERS.length)] })

    internal fun clean(code: String): String? =
        code.uppercase(Locale.ROOT).filter { it in LETTERS }.takeIf { it.length == CODE_LENGTH && code.count { c -> c.isLetterOrDigit() } == CODE_LENGTH }

    private fun join(code: String, since: Long) {
        if (group != null) leave()
        val g = Group(code, since)
        group = g
        friendsAt = 0L
        prefs()?.edit()?.putString("code", code)?.putLong("since", since)?.apply()
        tellFriends("on", null)
        plan()
        turn()
    }

    private fun leave() {
        val g = group ?: return
        group = null
        prefs()?.edit()?.remove("code")?.remove("since")?.apply()
        tellFriends("off", null)
        try {
            call("motiq_potes_fin", JSONObject().put("p_salon", g.room).put("p_membre", me("membre", 16)).put("p_secret", me("secret", 32)))
        } catch (e: Exception) {
            LogBus.log("[TDB] friends: leaving: $e") // the server forgets us by itself, two hours later at most
        }
    }

    private fun tellFriends(state: String, error: String?, list: JSONArray = JSONArray()) {
        val out = JSONObject().put("etat", if (group != null) "on" else if (state == "err") "err" else "off").put("code", group?.code.orEmpty()).put("l", list)
        if (error != null) out.put("err", error)
        friendsListener?.invoke(out.toString())
    }

    // ----- Riders around -----

    /** `{"on":true,"nearHome":true,"onlyRiding":true,"home":[la,lo]}`, from the page. */
    fun aroundSet(context: Context, json: String) {
        if (!ready(context)) return
        val o = try { JSONObject(json) } catch (_: Exception) { return }
        val h = o.optJSONArray("home")
        val wanted = if (!o.optBoolean("on")) null else Around(
            o.optBoolean("nearHome", true),
            o.optBoolean("onlyRiding", true),
            if (h != null && h.length() == 2) doubleArrayOf(h.optDouble(0), h.optDouble(1)).takeIf { it.all { v -> v.isFinite() } } else null,
        )
        worker.execute {
            around = wanted
            aroundAt = 0L
            if (wanted == null) hide()
            plan()
            turn()
        }
    }

    /** Hide this rider from us, and us from him. An empty [id] shows everyone again. */
    fun mask(context: Context, id: String) = aboutRider(context, "motiq_autour_masque", id)

    fun report(context: Context, id: String) = aboutRider(context, "motiq_autour_signale", id)

    private fun aboutRider(context: Context, function: String, id: String) {
        if (!ready(context) || !Regex("[0-9a-f]{0,16}").matches(id)) return
        worker.execute {
            try { call(function, JSONObject().put("p_id", me("id", 32)).put("p_secret", me("secret", 32)).put("p_vu", id)) } catch (e: Exception) { LogBus.log("[TDB] riders: $e") }
        }
    }

    private fun hide() {
        if (!shown) return
        shown = false
        try { call("motiq_autour_fin", JSONObject().put("p_id", me("id", 32)).put("p_secret", me("secret", 32))) } catch (e: Exception) { LogBus.log("[TDB] riders: hiding: $e") }
    }

    /** Why our position must not go out now, or null. */
    internal fun silent(a: Around, lat: Double, lon: Double, moving: Boolean): String? = when {
        a.onlyRiding && !moving -> "arret"
        a.nearHome && a.home != null && metres(lat, lon, a.home[0], a.home[1]) < HOME_M -> "maison"
        else -> null
    }

    // ----- One turn every five seconds, only while there is something to do -----

    private fun plan() {
        val needed = group != null || around != null
        if (needed && turn == null) turn = worker.scheduleWithFixedDelay({ turn() }, TURN_MS, TURN_MS, TimeUnit.MILLISECONDS)
        else if (!needed) { turn?.cancel(false); turn = null }
    }

    internal fun turn(now: Long = System.currentTimeMillis()) {
        try {
            val here = position()
            if (here != null && here.hasSpeed() && here.speed > 2.5f && now - here.time < OLD_FIX_MS) movedAt = now
            val moving = now - movedAt < MOVED_MS
            group?.let { g ->
                if (now - g.since > RIDE_MS) { leave(); return@let }
                if (now - friendsAt >= (if (moving) TURN_MS - 500 else STILL_MS - 500)) { friendsAt = now; sendFriends(g, here, moving, now) }
            }
            around?.let { a -> if (now - aroundAt >= AROUND_MS - 1_000) { aroundAt = now; sendAround(a, here, moving) } }
        } catch (e: Exception) {
            LogBus.log("[TDB] riders: $e")
        }
    }

    private fun sendFriends(g: Group, here: Location?, moving: Boolean, now: Long) {
        val self = self()
        if (here != null) {
            self.put("la", round(here.latitude, 1e5)).put("lo", round(here.longitude, 1e5)).put("go", moving).put("at", here.time)
            if (here.hasBearing() && here.hasSpeed() && here.speed > 1.5f) self.put("br", Math.round(here.bearing) % 360)
        }
        val answer = JSONArray(
            call("motiq_potes", JSONObject().put("p_salon", g.room).put("p_membre", me("membre", 16)).put("p_secret", me("secret", 32)).put("p_boite", seal(g.key, self.toString()))),
        )
        if (group !== g) return
        val list = JSONArray()
        for (i in 0 until answer.length()) {
            val o = answer.optJSONObject(i) ?: continue
            val inside = open(g.key, o.optString("b")) ?: continue // not one of ours
            if (!inside.has("la")) continue // he has no position yet
            val age = o.optLong("a", 0L)
            list.put(inside.put("id", o.optString("i")).put("at", now - age * 1000).put("go", inside.optBoolean("go") && age < 120))
        }
        tellFriends("on", null, list)
    }

    private fun sendAround(a: Around, here: Location?, moving: Boolean) {
        if (here == null) return
        val why = silent(a, here.latitude, here.longitude, moving)
        if (why != null) {
            hide()
            aroundListener?.invoke(JSONObject().put("l", JSONArray()).put("muet", why).toString())
            return
        }
        val s = self()
        val body = JSONObject()
            .put("p_id", me("id", 32)).put("p_secret", me("secret", 32))
            .put("p_pseudo", s.optString("n")).put("p_marque", s.optString("b")).put("p_modele", s.optString("m")).put("p_couleur", s.optString("c"))
            .put("p_la", round(here.latitude, 200.0)).put("p_lo", round(here.longitude, 200.0)).put("p_roule", moving)
        val answer = JSONArray(call("motiq_autour", body))
        if (around !== a) { shown = true; hide(); return }
        shown = true
        aroundListener?.invoke(JSONObject().put("l", answer).toString())
    }

    /** Name and motorcycle, as the rider wrote them in the app. */
    private fun self(): JSONObject {
        val s = try { JSONObject(TdbState.json).optJSONObject("s") } catch (_: Exception) { null } ?: JSONObject()
        val bike = s.optJSONObject("bike") ?: JSONObject()
        return JSONObject()
            .put("n", s.optString("pseudo").trim().take(20).ifEmpty { "Motard" })
            .put("b", bike.optString("brand").take(24))
            .put("m", bike.optString("model").take(30))
            .put("c", bike.optString("color").takeIf { Regex("#[0-9A-Fa-f]{6}").matches(it) } ?: "#0A84FF")
    }

    private fun position(): Location? {
        val c = app ?: return null
        if (c.checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION) != PackageManager.PERMISSION_GRANTED) return null
        val lm = c.getSystemService(Context.LOCATION_SERVICE) as? LocationManager ?: return null
        return try { TdbHome.best(lm.getLastKnownLocation(LocationManager.GPS_PROVIDER), lm.getLastKnownLocation(LocationManager.NETWORK_PROVIDER)) } catch (_: Exception) { null }
    }

    // ----- Small tools -----

    /** Calls one function of the database. Only the functions of motiq.sql exist for this key: no table can be read. */
    private fun call(function: String, body: JSONObject): String {
        val s = checkNotNull(server) { "no server" }
        val headers = HashMap<String, String>()
        headers["apikey"] = s.key
        if (s.key.startsWith("eyJ")) headers["Authorization"] = "Bearer ${s.key}" // the older kind of key
        return AppHttp.postJson("${s.url}/rest/v1/rpc/$function", body.toString(), accept = "application/json", maxBytes = 200_000, extraHeaders = headers)
    }

    internal fun seal(key: SecretKeySpec, text: String): String {
        val iv = ByteArray(12).also { random.nextBytes(it) }
        val c = Cipher.getInstance("AES/GCM/NoPadding")
        c.init(Cipher.ENCRYPT_MODE, key, GCMParameterSpec(128, iv))
        return Base64.getEncoder().encodeToString(iv + c.doFinal(text.toByteArray()))
    }

    internal fun open(key: SecretKeySpec, box: String): JSONObject? = try {
        val b = Base64.getDecoder().decode(box)
        val c = Cipher.getInstance("AES/GCM/NoPadding")
        c.init(Cipher.DECRYPT_MODE, key, GCMParameterSpec(128, b, 0, 12))
        JSONObject(String(c.doFinal(b, 12, b.size - 12)))
    } catch (_: Exception) { null }

    /** A random name of our own, drawn once and kept on this phone. */
    private fun me(what: String, length: Int): String {
        val p = checkNotNull(prefs())
        p.getString(what, null)?.takeIf { it.length == length }?.let { return it }
        val fresh = hex(ByteArray(length / 2).also { random.nextBytes(it) })
        p.edit().putString(what, fresh).apply()
        return fresh
    }

    private fun prefs() = app?.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
    private fun hex(b: ByteArray) = b.joinToString("") { "%02x".format(Locale.ROOT, it) }
    private fun round(v: Double, steps: Double) = Math.round(v * steps) / steps
    internal fun metres(a: Double, b: Double, c: Double, d: Double): Double {
        val k = 111_320.0
        return hypot((c - a) * k, (d - b) * k * cos(Math.toRadians((a + c) / 2)))
    }
}
