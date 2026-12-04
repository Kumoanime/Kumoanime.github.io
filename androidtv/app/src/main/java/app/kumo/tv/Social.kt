package app.kumo.tv

import android.util.Log
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import org.json.JSONArray
import org.json.JSONObject
import java.net.URLEncoder

/**
 * Kumo Community: posts, reviews, replies, likes and follows, kept in the
 * account's Supabase project (tables made by androidtv/supabase/community.sql).
 */
object Social {
    data class Profile(val id: String, val username: String, val avatar: String?, val bio: String?)

    data class Post(
        val id: Long, val user: Profile, val body: String,
        val animeId: Int?, val animeTitle: String?, val animeCover: String?,
        val rating: Int?, val spoiler: Boolean, val tags: List<String>,
        val parentId: Long?, val at: Long, val likes: Int, val replies: Int,
    )

    sealed class Feed {
        data object Latest : Feed()
        data object Following : Feed()
        data object Reviews : Feed()
        data class Tag(val tag: String) : Feed()
        data class Anime(val id: Int) : Feed()
        data class User(val id: String) : Feed()
    }

    /** null while unknown; false when the Community tables haven't been set up. */
    var available by mutableStateOf<Boolean?>(null)
    var me by mutableStateOf<Profile?>(null)
    var myId by mutableStateOf<String?>(null)
    val liked = mutableStateMapOf<Long, Boolean>()
    val likeCounts = mutableStateMapOf<Long, Int>()
    val following = mutableStateListOf<String>()
    var version by mutableStateOf(0)

    private const val TAG = "KumoSocial"
    private val base get() = "${Store.SUPABASE}/rest/v1"
    private const val SELECT = "id,body,anime_id,anime_title,anime_cover,rating,spoiler,tags,parent_id,created_at," +
        "author:profiles(id,username,avatar,bio),likes(count),replies:posts!parent_id(count)"

    private fun utc() = java.text.SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss", java.util.Locale.US).apply { timeZone = java.util.TimeZone.getTimeZone("UTC") }

    private fun enc(s: String) = URLEncoder.encode(s, "UTF-8")

    fun signedOut() { me = null; myId = null; liked.clear(); following.clear(); available = null }

    /** Loads my profile and who I follow. Works out whether Community is set up at all. */
    suspend fun load() {
        val (id, h) = Store.auth() ?: run { me = null; myId = null; return }
        myId = id
        val r = Net.get("$base/profiles?id=eq.$id&select=id,username,avatar,bio", h)
        if (!r.ok) { available = !(r.code == 404 || r.body.contains("does not exist") || r.body.contains("PGRST205")); Log.d(TAG, "profiles ${r.code}"); return }
        available = true
        me = JSONArray(r.body).optJSONObject(0)?.let(::profile)
        // The avatar picked before Community existed comes along.
        val av = Store.avatar
        if (me != null && av != null && me?.avatar != av) runCatching { saveAvatar(av) }
        val f = Net.get("$base/follows?follower=eq.$id&select=followee", h)
        if (f.ok) { following.clear(); JSONArray(f.body).objects().forEach { following.add(it.getString("followee")) } }
    }

    private fun profile(o: JSONObject) = Profile(o.getString("id"), o.optString("username"), o.str("avatar"), o.str("bio"))

    private fun count(o: JSONObject, key: String) = o.optJSONArray(key)?.optJSONObject(0)?.optInt("count") ?: 0

    private fun parse(o: JSONObject): Post? {
        val a = o.optJSONObject("author") ?: return null
        val at = runCatching { utc().parse(o.getString("created_at").take(19))!!.time }.getOrDefault(0L)
        return Post(
            o.getLong("id"), profile(a), o.optString("body"),
            if (o.isNull("anime_id")) null else o.optInt("anime_id"), o.str("anime_title"), o.str("anime_cover"),
            if (o.isNull("rating")) null else o.optInt("rating"), o.optBoolean("spoiler"),
            o.optJSONArray("tags")?.let { t -> (0 until t.length()).map { t.getString(it) } } ?: emptyList(),
            if (o.isNull("parent_id")) null else o.optLong("parent_id"), at, count(o, "likes"), count(o, "replies"),
        )
    }

    /** One page of a feed, newest first. [before] is the created_at of the last post already shown. */
    suspend fun feed(feed: Feed, before: Long? = null): List<Post> {
        val (_, h) = Store.auth() ?: return emptyList()
        val q = StringBuilder("$base/posts?select=${enc(SELECT)}&order=created_at.desc&limit=30")
        when (feed) {
            Feed.Latest -> q.append("&parent_id=is.null")
            Feed.Following -> { if (following.isEmpty()) return emptyList(); q.append("&parent_id=is.null&user_id=in.(${following.joinToString(",")})") }
            Feed.Reviews -> q.append("&parent_id=is.null&rating=not.is.null")
            is Feed.Tag -> q.append("&parent_id=is.null&tags=cs.${enc("{${feed.tag}}")}")
            is Feed.Anime -> q.append("&parent_id=is.null&anime_id=eq.${feed.id}")
            is Feed.User -> q.append("&parent_id=is.null&user_id=eq.${feed.id}")
        }
        if (before != null) q.append("&created_at=lt.${enc(utc().format(java.util.Date(before)) + "Z")}")
        return posts(q.toString(), h)
    }

    suspend fun post(id: Long): Post? {
        val (_, h) = Store.auth() ?: return null
        return posts("$base/posts?select=${enc(SELECT)}&id=eq.$id", h).firstOrNull()
    }

    suspend fun replies(id: Long): List<Post> {
        val (_, h) = Store.auth() ?: return emptyList()
        return posts("$base/posts?select=${enc(SELECT)}&parent_id=eq.$id&order=created_at.asc&limit=200", h)
    }

    private suspend fun posts(url: String, h: Map<String, String>): List<Post> {
        val r = Net.get(url, h)
        if (!r.ok) { Log.d(TAG, "posts ${r.code} ${r.body.take(200)}"); throw Exception("Couldn't load posts") }
        val list = JSONArray(r.body).objects().mapNotNull(::parse)
        list.forEach { likeCounts[it.id] = it.likes }
        markLiked(list.map { it.id })
        return list
    }

    private suspend fun markLiked(ids: List<Long>) {
        val (me, h) = Store.auth() ?: return
        if (ids.isEmpty()) return
        val r = Net.get("$base/likes?select=post_id&user_id=eq.$me&post_id=in.(${ids.joinToString(",")})", h)
        if (!r.ok) return
        val mine = JSONArray(r.body).objects().map { it.getLong("post_id") }.toSet()
        ids.forEach { liked[it] = it in mine }
    }

    /** Posts the text; #words become tags. A rating makes it a review. */
    suspend fun create(body: String, anime: Media?, rating: Int?, spoiler: Boolean, parent: Long?): Post {
        val (_, h) = Store.auth() ?: throw Exception("Log in first")
        val tags = Regex("#([A-Za-z0-9_]{2,30})").findAll(body).map { it.groupValues[1].lowercase() }.distinct().take(10).toList()
        val o = JSONObject().put("body", body.trim()).put("spoiler", spoiler).put("tags", JSONArray(tags))
        anime?.let { o.put("anime_id", it.id).put("anime_title", it.title).put("anime_cover", it.cover ?: JSONObject.NULL) }
        rating?.let { o.put("rating", it) }
        parent?.let { o.put("parent_id", it) }
        val r = Net.post("$base/posts?select=${enc(SELECT)}", o.toString(), h + ("Prefer" to "return=representation"))
        if (!r.ok) throw Exception(if (r.body.contains("posts_body_check")) "Posts can be up to 500 characters." else "Couldn't post (${r.code})")
        version++
        return JSONArray(r.body).optJSONObject(0)?.let(::parse) ?: throw Exception("Couldn't post")
    }

    suspend fun delete(p: Post) {
        val (_, h) = Store.auth() ?: return
        if (Net.delete("$base/posts?id=eq.${p.id}", h).ok) version++
    }

    suspend fun toggleLike(p: Post) {
        val (me, h) = Store.auth() ?: return
        val on = liked[p.id] == true
        liked[p.id] = !on
        likeCounts[p.id] = (likeCounts[p.id] ?: p.likes) + if (on) -1 else 1
        val ok = if (on) Net.delete("$base/likes?post_id=eq.${p.id}&user_id=eq.$me", h).ok
        else Net.post("$base/likes", JSONObject().put("post_id", p.id).toString(), h).ok
        if (!ok) { liked[p.id] = on; likeCounts[p.id] = (likeCounts[p.id] ?: 0) + if (on) 1 else -1 }
    }

    suspend fun toggleFollow(user: String) {
        val (me, h) = Store.auth() ?: return
        if (user == me) return
        val on = user in following
        if (on) following.remove(user) else following.add(user)
        val ok = if (on) Net.delete("$base/follows?follower=eq.$me&followee=eq.$user", h).ok
        else Net.post("$base/follows", JSONObject().put("followee", user).toString(), h).ok
        if (!ok) { if (on) following.add(user) else following.remove(user) }
    }

    suspend fun report(p: Post, reason: String) {
        val (_, h) = Store.auth() ?: return
        Net.post("$base/reports", JSONObject().put("post_id", p.id).put("reason", reason.take(200)).toString(), h)
    }

    suspend fun profileOf(id: String): Profile? {
        val (_, h) = Store.auth() ?: return null
        val r = Net.get("$base/profiles?id=eq.$id&select=id,username,avatar,bio", h)
        return if (r.ok) JSONArray(r.body).optJSONObject(0)?.let(::profile) else null
    }

    /** Followers and following counts. */
    suspend fun counts(id: String): Pair<Int, Int> {
        val (_, h) = Store.auth() ?: return 0 to 0
        val a = Net.get("$base/follows?followee=eq.$id&select=follower", h)
        val b = Net.get("$base/follows?follower=eq.$id&select=followee", h)
        return (if (a.ok) JSONArray(a.body).length() else 0) to (if (b.ok) JSONArray(b.body).length() else 0)
    }

    /** Sets username and bio; makes the profile if there isn't one. */
    suspend fun saveProfile(username: String, bio: String?) {
        val (id, h) = Store.auth() ?: throw Exception("Log in first")
        if (!Regex("^[A-Za-z0-9_]{3,20}$").matches(username)) throw Exception("Usernames are 3–20 letters, numbers or _")
        val o = JSONObject().put("id", id).put("username", username).put("bio", bio?.take(160) ?: JSONObject.NULL).put("avatar", Store.avatar ?: JSONObject.NULL)
        val r = Net.post("$base/profiles?on_conflict=id", JSONArray().put(o).toString(), h + ("Prefer" to "resolution=merge-duplicates,return=representation"))
        if (!r.ok) throw Exception(if (r.body.contains("duplicate") || r.body.contains("23505")) "That username is taken" else "Couldn't save (${r.code})")
        me = JSONArray(r.body).optJSONObject(0)?.let(::profile)
        version++
    }

    suspend fun saveAvatar(url: String?) {
        val (id, h) = Store.auth() ?: return
        val cur = me ?: return
        val r = Net.post("$base/profiles?on_conflict=id", JSONArray().put(JSONObject().put("id", id).put("username", cur.username).put("avatar", url ?: JSONObject.NULL)).toString(), h + ("Prefer" to "resolution=merge-duplicates"))
        if (r.ok) me = cur.copy(avatar = url)
    }

    /** The tags used most in recent posts. */
    suspend fun trendingTags(): List<String> {
        val (_, h) = Store.auth() ?: return emptyList()
        val r = Net.get("$base/posts?select=tags&order=created_at.desc&limit=300", h)
        if (!r.ok) return emptyList()
        val n = HashMap<String, Int>()
        JSONArray(r.body).objects().forEach { o -> o.optJSONArray("tags")?.let { t -> for (i in 0 until t.length()) n.merge(t.getString(i), 1, Int::plus) } }
        return n.entries.sortedByDescending { it.value }.take(12).map { it.key }
    }

    /** Average of the Kumo reviews for a show, and how many. */
    suspend fun reviewScore(animeId: Int): Pair<Double, Int>? {
        val (_, h) = Store.auth() ?: return null
        val r = Net.get("$base/posts?select=rating&anime_id=eq.$animeId&rating=not.is.null&limit=1000", h)
        if (!r.ok) return null
        val all = JSONArray(r.body).objects().map { it.optInt("rating") }
        return if (all.isEmpty()) null else all.average() to all.size
    }

    fun ago(at: Long): String {
        val s = (System.currentTimeMillis() - at) / 1000
        return when {
            s < 60 -> "now"
            s < 3600 -> "${s / 60}m"
            s < 86400 -> "${s / 3600}h"
            s < 7 * 86400 -> "${s / 86400}d"
            else -> java.text.SimpleDateFormat("d MMM", java.util.Locale.UK).format(java.util.Date(at))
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
