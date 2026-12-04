package app.kumo.tv

import android.util.Log
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import org.json.JSONArray
import org.json.JSONObject
import java.net.URLEncoder

/**
 * Usernames and comments, kept in the account's Supabase project
 * (tables made by androidtv/supabase/accounts.sql).
 */
object Profiles {
    data class Profile(val id: String, val username: String, val avatar: String?)

    data class Comment(val id: Long, val user: Profile, val body: String, val spoiler: Boolean, val at: Long)

    /** null while unknown; false when accounts.sql hasn't been run yet. */
    var available by mutableStateOf<Boolean?>(null)
    var me by mutableStateOf<Profile?>(null)
    var myId by mutableStateOf<String?>(null)
    var version by mutableStateOf(0)

    private const val TAG = "KumoProfile"
    private val base get() = "${Store.SUPABASE}/rest/v1"
    private val anon get() = mapOf("apikey" to Store.KEY)
    private fun enc(s: String) = URLEncoder.encode(s, "UTF-8")
    private fun utc() = java.text.SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss", java.util.Locale.US).apply { timeZone = java.util.TimeZone.getTimeZone("UTC") }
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

    // ---- comments on an anime's page: anyone can read, signed-in users post ----

    private const val SELECT = "id,body,spoiler,created_at,author:profiles(id,username,avatar)"

    private fun comment(o: JSONObject): Comment? {
        val a = o.optJSONObject("author") ?: return null
        val at = runCatching { utc().parse(o.getString("created_at").take(19))!!.time }.getOrDefault(0L)
        return Comment(o.getLong("id"), profile(a), o.optString("body"), o.optBoolean("spoiler"), at)
    }

    /** Newest first, 40 at a time; [before] is the time of the last one shown. */
    suspend fun comments(animeId: Int, before: Long? = null): List<Comment> {
        val h = Store.auth()?.second ?: anon
        var url = "$base/comments?select=${enc(SELECT)}&anime_id=eq.$animeId&order=created_at.desc&limit=40"
        if (before != null) url += "&created_at=lt.${enc(utc().format(java.util.Date(before)) + "Z")}"
        val r = Net.get(url, h)
        if (!r.ok) { if (missing(r)) { available = false; throw Exception("Comments need the one-time database setup.") }; throw Exception("Couldn't load comments") }
        available = true
        return JSONArray(r.body).objects().mapNotNull(::comment)
    }

    suspend fun commentCount(animeId: Int): Int? {
        val h = Store.auth()?.second ?: anon
        val r = Net.get("$base/comments?select=id&anime_id=eq.$animeId&limit=1000", h)
        return if (r.ok) JSONArray(r.body).length() else null
    }

    suspend fun addComment(animeId: Int, body: String, spoiler: Boolean) {
        val (_, h) = Store.auth() ?: throw Exception("Log in first")
        val o = JSONObject().put("anime_id", animeId).put("body", body.trim()).put("spoiler", spoiler)
        val r = Net.post("$base/comments", o.toString(), h)
        if (!r.ok) throw Exception(if (r.body.contains("comments_body_check")) "Comments can be up to 500 characters." else "Couldn't post (${r.code})")
        version++
    }

    suspend fun deleteComment(c: Comment) {
        val (_, h) = Store.auth() ?: return
        if (Net.delete("$base/comments?id=eq.${c.id}", h).ok) version++
    }

    suspend fun report(c: Comment, reason: String) {
        val (_, h) = Store.auth() ?: return
        Net.post("$base/comment_reports", JSONObject().put("comment_id", c.id).put("reason", reason).toString(), h)
    }

    fun ago(at: Long): String {
        val s = (System.currentTimeMillis() - at) / 1000
        return when {
            s < 60 -> "now"
            s < 3600 -> "${s / 60}m ago"
            s < 86400 -> "${s / 3600}h ago"
            s < 7 * 86400 -> "${s / 86400}d ago"
            else -> java.text.SimpleDateFormat("d MMM yyyy", java.util.Locale.UK).format(java.util.Date(at))
        }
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
