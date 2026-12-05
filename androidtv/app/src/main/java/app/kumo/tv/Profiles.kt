package app.kumo.tv

import android.util.Log
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import org.json.JSONArray
import org.json.JSONObject
import java.net.URLEncoder

/**
 * Usernames and avatars, kept in the account's Supabase project
 * (tables made by androidtv/supabase/accounts.sql).
 */
object Profiles {
    data class Profile(val id: String, val username: String, val avatar: String?)

    /** null while unknown; false when accounts.sql hasn't been run yet. */
    var available by mutableStateOf<Boolean?>(null)
    var me by mutableStateOf<Profile?>(null)
    var myId by mutableStateOf<String?>(null)
    var version by mutableStateOf(0)

    private const val TAG = "KumoProfile"
    private val base get() = "${Store.SUPABASE}/rest/v1"
    private val anon get() = mapOf("apikey" to Store.KEY)
    private fun enc(s: String) = URLEncoder.encode(s, "UTF-8")
    private fun missing(r: HttpResult) = r.code == 404 || r.body.contains("PGRST205") || r.body.contains("does not exist")

    fun signedOut() { me = null; myId = null }

    /** Loads my username. Brings over the avatar picked on this device if the account has none. */
    suspend fun load() {
        val (id, h) = Store.auth() ?: run { me = null; myId = null; return }
        myId = id
        val r = Net.get("$base/profiles?id=eq.$id&select=id,username,avatar", h)
        if (!r.ok) { if (missing(r)) available = false; Log.d(TAG, "profiles ${r.code}"); return }
        available = true
        me = JSONArray(r.body).optJSONObject(0)?.let(::profile)
        val av = Store.avatar
        if (me != null && av != null && me?.avatar != av) runCatching { saveAvatar(av) }
    }

    private fun profile(o: JSONObject) = Profile(o.getString("id"), o.optString("username"), o.str("avatar"))

    /** Sets or changes my username. Usernames are unique whatever the capitals. */
    suspend fun saveUsername(username: String) {
        val (id, h) = Store.auth() ?: throw Exception("Log in first")
        val name = username.trim().removePrefix("@")
        if (!Regex("^[A-Za-z0-9_]{3,20}$").matches(name)) throw Exception("Usernames are 3–20 letters, numbers or _")
        val o = JSONObject().put("id", id).put("username", name).put("avatar", Store.avatar ?: JSONObject.NULL)
        val r = Net.post("$base/profiles?on_conflict=id", JSONArray().put(o).toString(), h + ("Prefer" to "resolution=merge-duplicates,return=representation"))
        if (!r.ok) throw Exception(when {
            missing(r) -> "Usernames need the one-time database setup first"
            r.body.contains("23505") || r.body.contains("duplicate") -> "@$name is taken. Try another."
            else -> "Couldn't save (${r.code})"
        })
        available = true
        me = JSONArray(r.body).optJSONObject(0)?.let(::profile)
        version++
    }

    suspend fun saveAvatar(url: String?) {
        val (id, h) = Store.auth() ?: return
        val cur = me ?: return
        val r = Net.post("$base/profiles?on_conflict=id", JSONArray().put(JSONObject().put("id", id).put("username", cur.username).put("avatar", url ?: JSONObject.NULL)).toString(), h + ("Prefer" to "resolution=merge-duplicates"))
        if (r.ok) me = cur.copy(avatar = url)
    }

    fun validName(name: String) = Regex("^[A-Za-z0-9_]{3,20}$").matches(name)

    /** False when someone already has the username (any capitals); null when it can't be checked. */
    suspend fun usernameFree(name: String): Boolean? {
        val pattern = name.replace("_", "\\_")
        val r = Net.get("$base/profiles?select=id&username=ilike.${enc(pattern)}&limit=1", anon)
        if (!r.ok) { if (missing(r)) available = false; return null }
        return JSONArray(r.body).length() == 0
    }

    /** The email for a username, only if the password is right (checked by the database). */
    suspend fun emailFor(username: String, password: String): String? {
        val body = JSONObject().put("name", username.trim().removePrefix("@")).put("pass", password).toString()
        val r = Net.post("$base/rpc/login_email", body, anon)
        if (!r.ok) throw Exception(when {
            missing(r) -> "Username log-in needs the one-time database setup. Use your email for now."
            r.body.contains("Too many") -> "Too many tries. Wait 15 minutes."
            else -> "Couldn't log in"
        })
        return r.body.trim().trim('"').takeIf { it.isNotEmpty() && it != "null" }
    }

}

/** Anime characters from AniList to use as avatars, most popular first. */
object Avatars {
    data class Character(val name: String, val image: String, val show: String?)

    suspend fun page(page: Int, search: String? = null): Pair<List<Character>, Boolean> {
        val q = "query(\$p:Int,\$s:String){Page(page:\$p,perPage:48){pageInfo{hasNextPage}characters(sort:FAVOURITES_DESC,search:\$s){name{full} image{large} media(perPage:1,sort:POPULARITY_DESC,type:ANIME){nodes{title{english romaji}}}}}}"
        val v = JSONObject().put("p", page)
        if (!search.isNullOrBlank()) v.put("s", search)
        val body = JSONObject().put("query", q).put("variables", v).toString()
        val r = Net.post("https://graphql.anilist.co", body)
        if (!r.ok) throw Exception("Couldn't load characters")
        val pg = JSONObject(r.body).optJSONObject("data")?.optJSONObject("Page") ?: return emptyList<Character>() to false
        val list = pg.optJSONArray("characters").objects().mapNotNull { c ->
            val img = c.optJSONObject("image")?.str("large") ?: return@mapNotNull null
            if (img.contains("default.jpg")) return@mapNotNull null
            val t = c.optJSONObject("media")?.optJSONArray("nodes")?.optJSONObject(0)?.optJSONObject("title")
            Character(c.optJSONObject("name")?.str("full") ?: "", img, t?.str("english") ?: t?.str("romaji"))
        }
        return list to (pg.optJSONObject("pageInfo")?.optBoolean("hasNextPage") ?: false)
    }
}
