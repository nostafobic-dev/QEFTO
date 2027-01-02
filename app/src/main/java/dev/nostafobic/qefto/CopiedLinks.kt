package dev.nostafobic.qefto

/**
 * Which copied links Qefto offers to download (N-456): those of sites it knows, and of sites something came from before. Every link
 * was offered, a news page or a shop too. Any other can still be pasted: the downloader tries far more sites than these.
 */
internal object CopiedLinks {
    /** Sites for videos and sound that the downloader has a way in for, with their short addresses; their subdomains count too. */
    private val SITES = setOf(
        "youtube.com", "youtu.be", "instagram.com", "facebook.com", "fb.watch", "tiktok.com", "twitter.com", "x.com", "reddit.com", "redd.it",
        "vimeo.com", "dailymotion.com", "dai.ly", "twitch.tv", "kick.com", "rumble.com", "odysee.com", "bitchute.com", "streamable.com", "loom.com",
        "bilibili.com", "bilibili.tv", "b23.tv", "nicovideo.jp", "weibo.com", "douyin.com", "youku.com", "aparat.com", "vk.com", "vkvideo.ru", "ok.ru", "rutube.ru",
        "soundcloud.com", "bandcamp.com", "mixcloud.com", "audiomack.com", "hearthis.at", "vocaroo.com", "clyp.it",
        "pinterest.com", "pin.it", "tumblr.com", "snapchat.com", "likee.video", "bsky.app", "linkedin.com", "imgur.com", "9gag.com", "coub.com", "medal.tv",
        "ted.com", "archive.org", "newgrounds.com", "nebula.tv",
    )
    /** A file itself, wherever it lies. */
    private val FILES = setOf("mp4", "m4v", "mkv", "webm", "mov", "mp3", "m4a", "aac", "opus", "ogg", "flac", "wav", "m3u8", "mpd")

    private fun host(link: String): String? = runCatching { java.net.URI(link).host?.lowercase() }.getOrNull()

    /** [before]: links something was downloaded from. */
    fun offers(link: String, before: Collection<String>): Boolean {
        val uri = runCatching { java.net.URI(link) }.getOrNull() ?: return false
        val host = host(link) ?: return false
        val path = uri.path.orEmpty().trim('/')
        // A site's front page has nothing to download.
        if (path.isEmpty() && uri.query.isNullOrEmpty()) return false
        if (path.substringAfterLast('/').substringAfterLast('.', "").lowercase() in FILES) return true
        return SITES.any { host == it || host.endsWith(".$it") } || before.any { host(it)?.removePrefix("www.") == host.removePrefix("www.") }
    }
}
