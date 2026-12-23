package forage.desktop

import forage.app.AppModel
import forage.app.Models
import forage.core.library.PlaybackPosition
import forage.core.metadata.FetchPolicy
import forage.core.metadata.MetadataFetcher
import forage.core.profile.VideoState
import forage.core.source.VideoStub
import forage.source.youtube.YouTubeSource
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.runBlocking
import java.io.File

/**
 * A library made up of public videos, for the README's screenshots, so nobody's own library has to
 * show: likes on a few topics (each a taste too), those creators followed (two with a bell), a
 * watch-later queue, a history with videos part-watched, a playlist, and a Discover batch.
 * Usage: gradle :desktop:demoLibrary -Pout=DIR, then :desktop:readmeScreenshots -Pdata=DIR.
 */
private class Topic(val taste: String, val emoji: String, val searches: List<String>)

private val TOPICS = listOf(
    Topic("Cooking", "🍳", listOf("easy weeknight dinner recipe", "how to make fresh pasta", "sourdough bread baking guide")),
    Topic("Space", "🔭", listOf("james webb telescope explained", "how rockets work", "solar system documentary")),
    Topic("Making", "🔨", listOf("woodworking project build", "restoring old tools", "building a cabin")),
    Topic("Music", "🎸", listOf("tiny desk concert", "guitar lesson beginner", "how music theory works")),
)

/** For the queue and the history: other things one watches. */
private val ELSEWHERE = listOf("hiking trail travel vlog", "chess strategy explained", "nature documentary birds")

fun main(args: Array<String>) {
    val dir = File(args[0])
    dir.deleteRecursively()
    dir.mkdirs()
    val models = Models(dir, DesktopPlatform)
    val m = AppModel(dir, CoroutineScope(SupervisorJob() + Dispatchers.Default), Dispatchers.IO, DesktopStorage.plain(dir), models, DesktopPlatform)
    runBlocking { m.reload(refresh = false) }
    m.closeWelcome()
    m.hideGuide()
    m.changeUpdateCheck(false)
    val youtube = YouTubeSource()
    val seen = HashSet<String>()

    /** A search's longer videos, one per creator, none seen before. */
    fun videos(query: String, count: Int): List<VideoStub> = runCatching { youtube.search(query) }.getOrDefault(emptyList())
        .filter { !it.isShort && (it.durationSeconds ?: 0) in 240..3600 && it.channel != null }
        .filter { seen.add(it.id.toString()) && seen.add("channel:" + it.channel) }
        .take(count)

    fun remember(v: VideoStub) = m.library.remember(v.id, v.title, v.channel, v.channelName, v.isShort, v.durationSeconds, v.uploadedAt)

    val everything = m.profiles.profile()
    val liked = ArrayList<VideoStub>()
    val byTopic = ArrayList<List<VideoStub>>()
    for (topic in TOPICS) {
        val picks = topic.searches.flatMap { videos(it, 3) }
        picks.forEach(::remember)
        println("${topic.taste}: ${picks.size} liked")
        m.profiles.createWith(topic.taste, topic.emoji, picks.map { it.id })
        m.profiles.mark(everything, picks.map { it.id }, VideoState.LIKED)
        liked += picks
        byTopic += picks
    }

    // Their creators followed: some from each topic, two with a bell.
    val followed = byTopic.flatMap { it.take(3) }
    followed.forEach { m.library.follow(it.channel!!, it.channelName) }
    followed.take(2).forEach { m.library.setBell(it.channel!!, true) }

    // Watched: some of the likes, and others part-way (Continue watching).
    liked.shuffled(kotlin.random.Random(7)).take(10).forEach { m.library.markWatched(it.id) }
    val elsewhere = ELSEWHERE.flatMap { videos(it, 3) }
    elsewhere.forEach(::remember)
    elsewhere.take(3).forEachIndexed { i, v ->
        m.library.markWatched(v.id)
        val length = v.durationSeconds ?: 600
        m.library.savePlaybackPosition(v.id, PlaybackPosition(length * (3 + i * 2) / 10, length))
    }
    // The queue: the rest of those, and a few more.
    (elsewhere.drop(3) + liked.filter { it.id.toString().hashCode() % 5 == 0 }.take(2)).forEach { m.library.saveForLater(it.id) }
    // A playlist.
    m.library.createPlaylist("Weekend projects")
    m.library.addToPlaylist("Weekend projects", liked.drop(18).take(6).map { it.id })

    // Details for every video (what Discover compares), then the model, then a batch.
    val fetcher = MetadataFetcher(youtube, m.cache, FetchPolicy())
    val summary = fetcher.fetchAll((liked + elsewhere).map { it.id }) { id, outcome -> }
    println("details: fetched ${summary.fetched}, failed ${summary.failed}")
    runBlocking { m.reload(refresh = false) }
    fun waitIdle(minutes: Int) {
        val until = System.currentTimeMillis() + minutes * 60_000L
        Thread.sleep(1000)
        while ((m.job != null || m.background != null || m.modelStatus != null) && System.currentTimeMillis() < until) Thread.sleep(500)
    }
    if (!models.downloaded) {
        m.prepareModels()
        waitIdle(20)
    }
    println("model downloaded: ${models.downloaded}")
    m.discover()
    waitIdle(15)
    println("picks: ${m.picks.size}, quick: ${m.picksQuick}")
    m.close()
    Runtime.getRuntime().halt(0)
}
