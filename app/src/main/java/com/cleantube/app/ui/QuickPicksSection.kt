package com.cleantube.app.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.gestures.snapping.SnapPosition
import androidx.compose.foundation.gestures.snapping.rememberSnapFlingBehavior
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Text
import androidx.compose.material3.carousel.HorizontalMultiBrowseCarousel
import androidx.compose.material3.carousel.rememberCarouselState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.cleantube.app.data.Graph
import com.cleantube.app.data.QuickPicks
import com.cleantube.app.data.Session
import com.cleantube.app.data.formatDuration

/**
 * Fetches Quick picks once per clean app start (the first time the New tab shows), and again when the account or the
 * subscriptions change. No timer. Pull-to-refresh on the New tab calls [QuickPicks.refresh] with force = true.
 */
@Composable
private fun QuickPicksAutoRefresh() {
    val subs = Graph.store.subscriptions
    LaunchedEffect(Session.loggedIn, Session.handle, subs) { QuickPicks.request() }
}

/**
 * "Quick picks" carousel at the top of the New tab (under the channel strip): the newest videos of your subscribed channels that you haven't
 * watched yet, as big cards with the neighbours peeking in (Material 3 multi-browse carousel).
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun QuickPicksSection() {
    val nav = LocalNav.current
    QuickPicksAutoRefresh()
    val cards by remember { derivedStateOf { QuickPicks.unwatched(QuickPicks.pool, Graph.store.history) } }
    val loading = QuickPicks.loading
    val error = QuickPicks.error
    if (cards.isEmpty() && !loading && error == null) return

    Column(Modifier.fillMaxWidth().padding(bottom = 6.dp)) {
        Text(
            "Quick picks",
            color = TextPrimary,
            fontSize = 20.sp,
            fontWeight = FontWeight.SemiBold,
            modifier = Modifier.padding(horizontal = 18.dp, vertical = 8.dp)
        )
        val status = when {
            error != null && !loading -> "Couldn't refresh: $error · tap to retry"
            else -> ""
        }
        if (status.isNotEmpty()) {
            Text(
                status,
                color = TextMuted,
                fontSize = 12.sp,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier
                    .padding(start = 18.dp, end = 18.dp, bottom = 8.dp)
                    .clickable(enabled = error != null && !loading) { QuickPicks.request(force = true) }
            )
        }
        BoxWithConstraints(Modifier.fillMaxWidth()) {
            // leaves a small part of the next card visible, so it is clear the row scrolls
            val cardW = (maxWidth - 56.dp).coerceIn(220.dp, 340.dp)
            val shape = RoundedCornerShape(16.dp)
            if (cards.isEmpty()) {
                Box(Modifier.padding(horizontal = 16.dp).width(cardW).aspectRatio(16f / 9f).clip(shape).background(Hairline).shimmer())
            } else {
                val row = rememberLazyListState()
                LazyRow(
                    state = row,
                    flingBehavior = rememberSnapFlingBehavior(row, SnapPosition.Start),
                    contentPadding = PaddingValues(horizontal = 16.dp),
                    horizontalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    items(cards, key = { it.id }) { v ->
                        Column(Modifier.width(cardW).bouncyClickable(pressedScale = 0.97f) { nav.push(Route.Video(v.id, v)) }) {
                            Box(Modifier.fillMaxWidth().aspectRatio(16f / 9f).clip(shape).background(Hairline)) {
                                VideoThumb(v.id, Modifier.fillMaxSize())
                                if (v.id in QuickPicks.freshIds) {
                                    Badge("New", Color(0xFFD32F2F), Modifier.align(Alignment.TopStart).padding(8.dp))
                                }
                                val time = if (v.live) "LIVE" else if (v.durationSec > 0) formatDuration(v.durationSec) else ""
                                if (time.isNotEmpty()) {
                                    Badge(time, if (v.live) Color(0xFFD32F2F) else Color(0xCC000000), Modifier.align(Alignment.BottomEnd).padding(8.dp))
                                }
                            }
                            Text(
                                v.title, color = TextPrimary, fontSize = 15.sp, lineHeight = 21.sp,
                                fontWeight = FontWeight.SemiBold, minLines = 2, maxLines = 2,
                                overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(top = 10.dp, start = 2.dp, end = 2.dp)
                            )
                            val meta = listOf(v.channelTitle, v.ageText.ifEmpty { com.cleantube.app.data.timeAgo(v.publishedAt) })
                                .filter { it.isNotEmpty() }.joinToString(" • ")
                            Text(
                                meta, color = TextMuted, fontSize = 13.sp, maxLines = 1,
                                overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(top = 4.dp, start = 2.dp)
                            )
                        }
                    }
                }
            }
        }
    }
}
