package com.example.haribot

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.MediaStore

object MediaCommandHandler {
    fun handleCommand(context: Context, userSpeech: String): Boolean {
        val text = userSpeech.replace(" ", "")

        if (text.contains("스포티파이") && (text.contains("좋아요") || text.contains("플레이리스트"))) {
            playSpotifyLikedSongs(context)
            return true
        }

        if (text.contains("유튜브") && (text.contains("재생") || text.contains("틀어"))) {
            val query = userSpeech
                .replace("유튜브에서", "")
                .replace("유튜브", "")
                .replace("재생해줘", "")
                .replace("틀어줘", "")
                .trim()
            if (query.isNotEmpty()) {
                playYouTubeSearch(context, query)
                return true
            }
        }
        return false
    }

    private fun playSpotifyLikedSongs(context: Context) {
        try {
            val intent = Intent(Intent.ACTION_VIEW, Uri.parse("spotify:user:spotify:collection")).apply {
                setPackage("com.spotify.music")
                flags = Intent.FLAG_ACTIVITY_NEW_TASK
            }
            context.startActivity(intent)
        } catch (_: Exception) {
            val fallback = Intent(Intent.ACTION_VIEW, Uri.parse("https://open.spotify.com/collection/tracks")).apply {
                flags = Intent.FLAG_ACTIVITY_NEW_TASK
            }
            context.startActivity(fallback)
        }
    }

    private fun playYouTubeSearch(context: Context, query: String) {
        try {
            val intent = Intent(MediaStore.INTENT_ACTION_MEDIA_PLAY_FROM_SEARCH).apply {
                putExtra(MediaStore.EXTRA_MEDIA_FOCUS, "vnd.android.cursor.item/*")
                putExtra(MediaStore.EXTRA_MEDIA_TITLE, query)
                putExtra(android.app.SearchManager.QUERY, query)
                setPackage("com.google.android.youtube")
                flags = Intent.FLAG_ACTIVITY_NEW_TASK
            }
            context.startActivity(intent)
        } catch (_: Exception) {
            val searchIntent = Intent(Intent.ACTION_SEARCH).apply {
                setPackage("com.google.android.youtube")
                putExtra("query", query)
                flags = Intent.FLAG_ACTIVITY_NEW_TASK
            }
            context.startActivity(searchIntent)
        }
    }
}
