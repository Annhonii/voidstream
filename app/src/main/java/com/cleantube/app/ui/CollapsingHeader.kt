package com.cleantube.app.ui

import androidx.compose.foundation.border
import androidx.compose.foundation.layout.padding
import androidx.compose.ui.text.font.FontWeight

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.layout.offset
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInParent
import kotlinx.coroutines.launch
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.wrapContentWidth
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.LocalFireDepartment
import androidx.compose.material.icons.rounded.NotificationsNone
import androidx.compose.material.icons.rounded.PersonOutline
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.layout.positionInWindow
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.RoundRect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.addPathNodes
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.layout.layout
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.cleantube.app.data.Session
import kotlin.math.roundToInt

// Collapsing top header, one for the whole app (drawn above the tab pager, see App.kt):
//
//  expanded (New tab, feed at the top):      collapsed (New scrolled, and every other tab):
//    ( photo, big )      (search) (bell)       ( photo, small ) ( search bar, wide ) (bell)
//    Welcome back,                             ( shorts ) ( New | Library | Downloads )
//    <First name>!
//    ( shorts ) ( New | Library | Downloads )
//
// Everything is driven by ONE number (0 = expanded, 1 = collapsed) that follows the New feed's scroll through a spring.
// The header never rests half way: the feed's scroll only decides between the two states (see TrackHeaderScroll),
// and the size / position of every part is worked out from that number in the layout phase (no recomposition per frame).

private val PadH = 20.dp            // screen edge -> content
private val Gap = 10.dp
private val TopPad = 10.dp          // status bar -> photo
private val AvatarBig = 62.dp
private val AvatarSmall = 42.dp
private val BtnBig = 46.dp          // round search / bell buttons
private val BtnSmall = 42.dp
private val GreetGapTop = 10.dp     // photo -> greeting
private val GreetH = 60.dp          // two lines of the greeting
private val GreetGapBottom = 14.dp  // greeting -> navigation row
private val NavH = 50.dp          // height (thickness) of the navigation pill and the round Shorts button
private val NavPadH = 12.dp         // screen edge -> navigation row (smaller than PadH, so the pill is wider than the rows above)
private val ShortsGap = 8.dp
private val NavGapSmall = 10.dp     // photo row -> navigation row when collapsed
private val BottomBig = 10.dp
private val BottomSmall = 8.dp

private val NoGreetGap = 18.dp      // photo row -> navigation row when there is no greeting (signed out)

/** The greeting only exists for a signed-in account with a name; signed out, nothing is shown there. */
private fun hasGreeting() = Session.loggedIn && Session.name.isNotBlank()

private fun navTopBigDp(greeting: Boolean): Dp =
    if (greeting) TopPad + AvatarBig + GreetGapTop + GreetH + GreetGapBottom else TopPad + AvatarBig + NoGreetGap
private val NavTopSmall = TopPad + AvatarSmall + NavGapSmall
private fun cardBig(greeting: Boolean): Dp = navTopBigDp(greeting) + NavH + BottomBig   // below the status bar
private val CardSmall = NavTopSmall + NavH + BottomSmall

// Rounded top corners of the feed (every tab page): the page's content is cut with rounded top-left / top-right corners
// right under the header bar, so a video that scrolls up under the header looks rounded there. It is part of the page
// (see [feedTopCorners]), so it moves with the page when tabs are switched or swiped.
val FeedCorner = 24.dp   // radius of the rounded top corners of every tab page (0.dp = straight)
// The feed tabs (Home / New / Library): the rounded top corners under the header are as round as a YouTube thumbnail (12dp).
val FeedCornerFeed = 12.dp

private val SearchIconSize = 24.dp
private val SearchIconLeft = 16.dp    // icon's place inside the wide search bar
private val SearchTextLeft = SearchIconLeft + SearchIconSize + 10.dp

// One spring for the header and for the list padding under it, so the feed follows the header exactly.
private val HeaderSpring = spring<Float>(dampingRatio = 0.9f, stiffness = 380f)

/**
 * Current height of the header for the feed of [route]: use it as the top padding of that feed. On the New tab it follows
 * the header (big -> small with the same spring), so the feed moves up together with the header and no empty gap is
 * left under the collapsed bar. Every other tab always sits under the collapsed header.
 */
@Composable
fun collapsingHeaderHeight(route: Route = Route.Feed): Dp {
    val sb = WindowInsets.statusBars.asPaddingValues().calculateTopPadding()
    val target = if (route == Route.Feed) HeaderScroll.get(Route.Feed) else 1f
    val p by animateFloatAsState(target, HeaderSpring, label = "headerHeight")
    return sb + androidx.compose.ui.unit.lerp(cardBig(hasGreeting()), CardSmall, p)
}

/**
 * Bottom edge of the header bar (px from the top of the screen) for the page of [route], read when drawing: it follows
 * the header's own spring, so the page's rounded corners stay glued to the bar while it collapses.
 */
@Composable
fun rememberHeaderBarBottom(route: Route): () -> Float {
    val density = LocalDensity.current
    val sbPx = WindowInsets.statusBars.getTop(density)
    val bigPx = with(density) { cardBig(hasGreeting()).toPx() }
    val smallPx = with(density) { CardSmall.toPx() }
    val target = if (route == Route.Feed) HeaderScroll.get(Route.Feed) else 1f
    val p = animateFloatAsState(target, HeaderSpring, label = "headerBarBottom")
    return { sbPx + bigPx + (smallPx - bigPx) * p.value }
}

/** Cuts the content with rounded top corners at [top] (px); everything above [top] is left to the header bar. */
fun Modifier.feedTopCorners(top: () -> Float, radius: Float): Modifier = drawWithContent {
    val y = top()
    val path = Path().apply {
        addRoundRect(
            RoundRect(
                0f, y, size.width, size.height,
                topLeftCornerRadius = CornerRadius(radius, radius),
                topRightCornerRadius = CornerRadius(radius, radius),
                bottomRightCornerRadius = CornerRadius.Zero,
                bottomLeftCornerRadius = CornerRadius.Zero
            )
        )
    }
    clipPath(path) { this@drawWithContent.drawContent() }
}

private fun li(a: Int, b: Int, t: Float) = (a + (b - a) * t).roundToInt()
private fun lf(a: Float, b: Float, t: Float) = a + (b - a) * t

/** Scroll state of the New feed as 0 (header expanded) or 1 (collapsed); written by [TrackHeaderScroll]. */
object HeaderScroll {
    private val feed = androidx.compose.runtime.mutableFloatStateOf(0f)

    /** Collapse value (0 / 1) of the feed that belongs to [route]; tabs without a scroll-following feed are always 1 (collapsed). */
    fun get(route: Route): Float = when (route) {
        Route.Feed -> feed.floatValue
        else -> 1f
    }

    fun set(route: Route, v: Float) {
        when (route) {
            Route.Feed -> feed.floatValue = v
            else -> Unit
        }
    }
}

/** Reports a list's scroll to the header. Call it from the screen whose feed the header should follow. */
@Composable
fun TrackHeaderScroll(listState: LazyListState, route: Route = Route.Feed) {
    val density = LocalDensity.current
    // Only two states, never in between: as soon as the feed is scrolled a little the header glides to the collapsed
    // state, and it only grows back when the feed is (almost) back at the top. The gap between the two numbers stops flicker.
    val collapseAtPx = with(density) { 16.dp.toPx() }
    val expandAtPx = with(density) { 4.dp.toPx() }
    androidx.compose.runtime.LaunchedEffect(listState, collapseAtPx, expandAtPx, route) {
        var collapsed = HeaderScroll.get(route) >= 0.5f
        androidx.compose.runtime.snapshotFlow {
            if (listState.firstVisibleItemIndex > 0) Float.MAX_VALUE
            else listState.firstVisibleItemScrollOffset.toFloat()
        }.collect { offset ->
            if (!collapsed && offset > collapseAtPx) collapsed = true
            else if (collapsed && offset < expandAtPx) collapsed = false
            HeaderScroll.set(route, if (collapsed) 1f else 0f)
        }
    }
}

// The YouTube Shorts logo; if the path can't be parsed for any reason the tab's own icon is used instead.
private val ShortsIcon: ImageVector by lazy {
    runCatching {
        ImageVector.Builder(
            name = "Shorts", defaultWidth = 24.dp, defaultHeight = 24.dp, viewportWidth = 24f, viewportHeight = 24f
        ).addPath(
            pathData = addPathNodes(
                "M17.77,10.32l-1.2,-0.5L18,9.06c1.84,-0.96 2.53,-3.23 1.56,-5.06s-3.24,-2.53 -5.07,-1.56L6,6.94" +
                    "c-1.29,0.68 -2.07,2.04 -2,3.49 0.07,1.42 0.93,2.67 2.22,3.25 0.03,0.01 1.2,0.5 1.2,0.5L6,14.93" +
                    "c-1.83,0.97 -2.53,3.24 -1.56,5.07 0.97,1.83 3.24,2.53 5.07,1.56l8.5,-4.5c1.29,-0.68 2.06,-2.04 1.99,-3.49" +
                    "-0.07,-1.42 -0.94,-2.68 -2.23,-3.25zM10,14.65v-5.3L15,12l-5,2.65z"
            ),
            fill = SolidColor(Color.Black)
        ).build()
    }.getOrElse { Icons.Rounded.LocalFireDepartment }
}

/** The Shorts logo for other screens (history); tint it, the path itself is black. */
internal val ShortsLogoVector: ImageVector get() = ShortsIcon

/**
 * The header. [pagerPosition] is the tab pager's position (page + offset): while swiping between the New tab and another
 * tab the header glides between its expanded and collapsed look in step with the pages.
 */
@Composable
fun CollapsingHeader(
    pagerPosition: () -> Float,
    shortsIndex: Int,
    routes: List<Route>,
    tabs: List<TabSpec>,
    modifier: Modifier = Modifier
) {
    val nav = LocalNav.current
    val density = LocalDensity.current
    val sbPx = WindowInsets.statusBars.getTop(density)

    // spring smoothing: the header glides to the state the feed's scroll wants instead of snapping
    val feedF = animateFloatAsState(HeaderScroll.get(Route.Feed), HeaderSpring, label = "headerFeed")
    // 0 = expanded .. 1 = collapsed. The New tab follows its feed's scroll; every other page always shows the collapsed header.
    // While swiping between two pages the value glides between theirs.
    val pageValue: (Int) -> Float = { i ->
        when (routes.getOrNull(i)) {
            Route.Feed -> feedF.value
            else -> 1f
        }
    }
    val fOf: () -> Float = {
        val pos = pagerPosition().coerceAtLeast(0f)
        val lo = kotlin.math.floor(pos).toInt()
        lf(pageValue(lo), pageValue(lo + 1), pos - lo).coerceIn(0f, 1f)
    }

    // The account's first name comes from the saved copy of the Google account (see Session), so it is there at once
    val firstName = if (hasGreeting()) Session.name.trim().substringBefore(' ') else ""
    val thumb = Session.thumb

    // Colours follow the pager: t = 0 on Home / the other tabs, 1 on Shorts, and in between while the pages slide, so the
    // header fades Home <-> Shorts (white <-> black) together with the finger instead of flipping when the swipe ends.
    val shortsT by remember(shortsIndex) {
        androidx.compose.runtime.derivedStateOf {
            if (shortsIndex < 0) 0f else (1f - kotlin.math.abs(pagerPosition() - shortsIndex)).coerceIn(0f, 1f)
        }
    }
    val t = shortsT
    val shortsSurface = Color(0x33FFFFFF)
    val surface = lerp(Card, shortsSurface, t)
    val fg = lerp(TextPrimary, Color.White, t)
    val muted = lerp(TextMuted, Color(0xB3FFFFFF), t)
    val selBg = lerp(Accent, Color.White, t)
    val onSel = lerp(OnAccent, Color.Black, t)
    val barColor = lerp(Bg, Color.Black, t)
    // follows the system font size up to 1.3x; beyond that the greeting would run into the tabs
    val textFit = (1.3f / androidx.compose.ui.platform.LocalDensity.current.fontScale).coerceAtMost(1f)
    val greetingStyle = androidx.compose.ui.text.TextStyle(
        fontSize = 32.sp, lineHeight = 40.sp, fontWeight = FontWeight.Medium, letterSpacing = (-0.8).sp
    )

    Layout(
        content = {
            // 0: greeting (under the photo; fades out completely while the header collapses). Two lines: "Welcome back,"
            // quieter, the account's first name stronger. Nothing at all when signed out.
            Column(
                Modifier.graphicsLayer {
                    val p = fOf()
                    alpha = (1f - p * 2.2f).coerceIn(0f, 1f)
                    translationY = -p * 16.dp.toPx()
                }
            ) {
                if (firstName.isNotEmpty()) {
                    Text(
                        "Welcome back,", style = greetingStyle.copy(fontSize = 15.sp * textFit, lineHeight = 21.sp * textFit, fontWeight = FontWeight.Medium, letterSpacing = 0.sp), color = fg.copy(alpha = 0.65f),
                        maxLines = 1, softWrap = false, overflow = TextOverflow.Ellipsis
                    )
                    Text(
                        "$firstName!", style = greetingStyle.copy(fontSize = 28.sp * textFit, lineHeight = 36.sp * textFit, fontWeight = FontWeight.SemiBold, letterSpacing = (-0.5).sp), color = fg,
                        maxLines = 1, softWrap = false, overflow = TextOverflow.Ellipsis
                    )
                }
            }
            // 1: profile photo (the Google account's), opens Settings
            Box(
                Modifier
                    .bouncyClickable(pressedScale = 0.92f, onClick = { if (nav.current != Route.Settings) nav.push(Route.Settings) })
                    .clip(CircleShape)
                    .background(surface),
                contentAlignment = Alignment.Center
            ) {
                if (thumb.isNotEmpty()) AppImage(thumb, Modifier.fillMaxSize().border(1.dp, fg.copy(alpha = 0.12f), CircleShape).padding(3.dp), CircleShape)
                else Icon(Icons.Rounded.PersonOutline, contentDescription = "Account", tint = fg, modifier = Modifier.size(28.dp))
            }
            // 2: search bar (round at first, grows to the left into a wide bar); tap opens the search page
            Box(
                Modifier
                    .bouncyClickable(pressedScale = 0.97f, onClick = { if (nav.current != Route.Search()) nav.push(Route.Search()) })
                    .clip(CircleShape)
                    .background(surface)
            )
            // 3: search icon (centred in the round button, slides to the left edge of the wide bar)
            Icon(Icons.Rounded.Search, contentDescription = "Search", tint = fg, modifier = Modifier.size(SearchIconSize))
            // 4: "Search..." (appears while the bar is wide)
            Text(
                "Search...", color = muted, fontSize = 16.sp, maxLines = 1, softWrap = false, overflow = TextOverflow.Clip,
                modifier = Modifier.graphicsLayer { alpha = ((fOf() - 0.55f) / 0.35f).coerceIn(0f, 1f) }
            )
            // 5: notifications
            Box(
                Modifier
                    .bouncyClickable(pressedScale = 0.9f, onClick = { if (nav.current != Route.Notifications) nav.push(Route.Notifications) })
                    .clip(CircleShape)
                    .background(surface),
                contentAlignment = Alignment.Center
            ) {
                Icon(Icons.Rounded.NotificationsNone, contentDescription = "Notifications", tint = fg, modifier = Modifier.size(24.dp))
            }
            // 6: navigation row: Shorts button + New | Library | Downloads, with ONE indicator that follows the pager
            NavRow(tabs, nav, pagerPosition, surface, selBg, onSel, muted)
        },
        modifier = modifier
            .fillMaxWidth()
            .drawBehind {
                // flat bar over the full screen width (status bar included): the screen colour, black on Shorts
                // (the video is dark, white icons)
                drawRect(barColor)
            }
    ) { measurables, c ->
        val p = fOf()
        val w = c.maxWidth
        val pad = PadH.roundToPx()
        val gap = Gap.roundToPx()
        val top = sbPx + TopPad.roundToPx()

        // photo + round buttons: big -> small
        val avBig = AvatarBig.roundToPx()
        val avSm = AvatarSmall.roundToPx()
        val av = li(avBig, avSm, p)
        val btn = li(BtnBig.roundToPx(), BtnSmall.roundToPx(), p)
        val cy = top + av / 2   // the photo is the tallest part of the top row; the buttons share its centre line

        val avatar = measurables[1].measure(Constraints.fixed(av, av))

        // bell: always at the right edge
        val bellX = w - pad - btn
        val bell = measurables[5].measure(Constraints.fixed(btn, btn))

        // search: round button left of the bell -> wide bar from just right of the (small) photo to the bell.
        // Its right edge stays put, its left edge slides to the left.
        val searchRight = bellX - gap
        val searchLeftBig = searchRight - BtnBig.roundToPx()
        val searchLeftSmall = pad + avSm + gap
        val searchLeft = li(searchLeftBig, searchLeftSmall, p)
        val searchW = (searchRight - searchLeft).coerceAtLeast(0)
        val searchBg = measurables[2].measure(Constraints.fixed(searchW, btn))
        val iconSz = SearchIconSize.roundToPx()
        val searchIcon = measurables[3].measure(Constraints.fixed(iconSz, iconSz))
        val iconX = searchLeft + li((searchW - iconSz) / 2, SearchIconLeft.roundToPx(), p)
        val textLeft = SearchTextLeft.roundToPx()
        val searchText = measurables[4].measure(
            Constraints(maxWidth = (searchW - textLeft - 12.dp.roundToPx()).coerceAtLeast(0))
        )

        // greeting: under the photo, at the left edge
        val hasGreet = firstName.isNotEmpty()
        val greetTop = top + avBig + GreetGapTop.roundToPx()
        val greeting = measurables[0].measure(Constraints(maxWidth = (w - 2 * pad).coerceAtLeast(0)))

        // navigation row: Shorts button + pill; moves up to sit under the small photo row
        val navH = NavH.roundToPx()
        val navTopBig = top + navTopBigDp(hasGreet).roundToPx() - TopPad.roundToPx()
        val navTopSmall = top + avSm + NavGapSmall.roundToPx()
        val navTop = li(navTopBig, navTopSmall, p)
        val navPad = NavPadH.roundToPx()
        val navRow = measurables[6].measure(Constraints.fixed((w - 2 * navPad).coerceAtLeast(0), navH))

        val h = navTop + navH + li(BottomBig.roundToPx(), BottomSmall.roundToPx(), p)
        layout(w, h) {
            if (hasGreet && p < 0.999f) greeting.place(pad, greetTop)
            avatar.place(pad, cy - av / 2)
            searchBg.place(searchLeft, cy - btn / 2)
            searchIcon.place(iconX, cy - iconSz / 2)
            if (searchText.width > 0) searchText.place(searchLeft + textLeft, cy - searchText.height / 2)
            bell.place(bellX, cy - btn / 2)
            navRow.place(navPad, navTop)
        }
    }
}

/**
 * The navigation row: a round Shorts button and, next to it, the pill with New | Library | Downloads.
 * ONE filled indicator sits behind the open tab and is driven straight by the pager position: while you swipe it is
 * between the two tabs by exactly as much as the pages are, so it sticks to the finger (and when a tab is tapped it
 * follows the pager's own glide). From Home to Shorts it slides out of the pill into the round Shorts button, changing
 * its shape and colour on the way. The icon / label colours follow the same number.
 */
@Composable
private fun NavRow(
    tabs: List<TabSpec>,
    nav: Nav,
    pagerPosition: () -> Float,
    surface: Color,
    selBg: Color,
    onSel: Color,
    idle: Color
) {
    val n = tabs.size
    val hasShorts = tabs.firstOrNull()?.route == Route.Shorts
    val density = LocalDensity.current
    // bounds of every item (window px), measured once laid out; index = the pager page of that tab
    val bX = remember(n) { androidx.compose.runtime.mutableStateListOf(*Array(n) { 0f }) }
    val bTop = remember(n) { androidx.compose.runtime.mutableStateListOf(*Array(n) { 0f }) }
    val bW = remember(n) { androidx.compose.runtime.mutableStateListOf(*Array(n) { 0f }) }
    val bH = remember(n) { androidx.compose.runtime.mutableStateListOf(*Array(n) { 0f }) }
    var root by remember { mutableStateOf(androidx.compose.ui.geometry.Offset.Zero) }
    val pos = pagerPosition().coerceIn(0f, (n - 1).coerceAtLeast(0).toFloat())
    // text that never gets cut ("Library" in full): the label size ignores the phone's font scale
    val labelSp = (15f / density.fontScale).sp
    val navH = NavH
    // exact label widths: a cell grows by its label's width as the tab opens, so the label always fits inside its indicator
    val measurer = androidx.compose.ui.text.rememberTextMeasurer()
    val labelStyle = androidx.compose.ui.text.TextStyle(fontSize = labelSp, fontWeight = FontWeight.Medium)
    val labelPx = remember(tabs, labelSp) {
        tabs.map { measurer.measure(androidx.compose.ui.text.AnnotatedString(it.label), labelStyle, maxLines = 1, softWrap = false).size.width.toFloat() }
    }
    val collapsedPx = with(density) { 44.dp.toPx() }   // icon 20dp + 12dp padding each side

    Box(Modifier.fillMaxSize().onGloballyPositioned { root = it.positionInWindow() }) {
        // 1: resting backgrounds: the round Shorts button and the pill behind the other tabs
        Row(Modifier.fillMaxSize(), horizontalArrangement = Arrangement.spacedBy(ShortsGap), verticalAlignment = Alignment.CenterVertically) {
            if (hasShorts) Box(Modifier.size(navH).clip(CircleShape).background(surface))
            Box(Modifier.weight(1f).fillMaxHeight().clip(CircleShape).background(surface))
        }
        // 2: the indicator: ONE filled pill behind the open tab. Its position AND size are the bounds of the two tabs
        // it is between (mixed by the pager position), and those bounds keep changing while a label opens / closes, so
        // it slides and stretches together with the labels, and sticks to the finger while swiping.
        Box(
            Modifier.fillMaxSize().drawBehind {
                if (n == 0) return@drawBehind
                val pp = pagerPosition().coerceIn(0f, (n - 1).coerceAtLeast(0).toFloat())
                val lo = kotlin.math.floor(pp).toInt().coerceIn(0, n - 1)
                val hi = (lo + 1).coerceAtMost(n - 1)
                val f = pp - lo
                if (bW[lo] <= 0f || bW[hi] <= 0f) return@drawBehind
                val x = lf(bX[lo], bX[hi], f) - root.x
                val y = lf(bTop[lo], bTop[hi], f) - root.y
                val w = lf(bW[lo], bW[hi], f)
                val h = lf(bH[lo], bH[hi], f)
                drawRoundRect(selBg, Offset(x, y), Size(w, h), CornerRadius(h / 2f, h / 2f))
            }
        )
        // 3: the tabs on top. The pill tabs show their icon; the label of a tab opens next to the icon as the indicator
        // arrives and closes as it leaves (same number as the indicator: the pager position). Shorts is just the round icon.
        val gapPx = with(density) { 4.dp.roundToPx() }
        Row(
            Modifier.fillMaxSize(),
            horizontalArrangement = Arrangement.spacedBy(ShortsGap),
            verticalAlignment = Alignment.CenterVertically
        ) {
            if (hasShorts) {
                val t = tabs[0]
                val tint = lerp(idle, onSel, (1f - kotlin.math.abs(pos - 0)).coerceIn(0f, 1f))
                Box(
                    Modifier
                        .size(navH)
                        .onGloballyPositioned { c ->
                            // The indicator sits INSIDE the round button with the same 4dp margin it has inside the pill, so
                            // it has the same height on every tab. Moving between the button and the pill it only slides and
                            // stretches; it never grows / shrinks (that jump is what looked cut off and misaligned).
                            val o = c.positionInWindow()
                            val m = gapPx.toFloat()
                            bX[0] = o.x + m; bTop[0] = o.y + m
                            bW[0] = c.size.width - 2f * m; bH[0] = c.size.height - 2f * m
                        }
                        .bouncyClickable(pressedScale = 0.9f, onClick = { if (nav.current != t.route) nav.selectTab(t.route) }),
                    contentAlignment = Alignment.Center
                ) {
                    Icon(t.icon, contentDescription = t.label, tint = tint, modifier = Modifier.size(22.dp))
                }
            }
            // three EQUAL cells: a tab never changes the place of the others, only its own label opens inside its cell
            Row(
                Modifier.weight(1f).fillMaxHeight().padding(4.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                tabs.forEachIndexed { i, t ->
                    if (hasShorts && i == 0) return@forEachIndexed
                    val k = (1f - kotlin.math.abs(pos - i)).coerceIn(0f, 1f)
                    val tint = lerp(idle, onSel, k)
                    val cellWeight = collapsedPx + k * (with(density) { 4.dp.toPx() } + labelPx.getOrElse(i) { 0f })
                    androidx.compose.foundation.layout.BoxWithConstraints(
                        Modifier
                            .weight(cellWeight.coerceAtLeast(1f))
                            .fillMaxHeight()
                            .onGloballyPositioned { c ->
                                if (i < bX.size) {
                                    val o = c.positionInWindow()
                                    bX[i] = o.x; bTop[i] = o.y; bW[i] = c.size.width.toFloat(); bH[i] = c.size.height.toFloat()
                                }
                            }
                            .bouncyClickable(pressedScale = 0.94f, onClick = { if (nav.current != t.route) nav.selectTab(t.route) }),
                        contentAlignment = Alignment.Center
                    ) {
                        // full-size labels (never shrunk); all three labels are short enough for their equal cells
                        Row(
                            Modifier.wrapContentWidth(unbounded = true),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Icon(t.icon, contentDescription = t.label, tint = tint, modifier = Modifier.size(20.dp))
                            Text(
                                t.label, color = tint, fontSize = labelSp, fontWeight = FontWeight.Medium, maxLines = 1, softWrap = false,
                                modifier = Modifier
                                    .layout { m, c ->
                                        val kk = (1f - kotlin.math.abs(pagerPosition() - i)).coerceIn(0f, 1f)
                                        val pl = m.measure(androidx.compose.ui.unit.Constraints())
                                        val w = ((pl.width + gapPx) * kk).roundToInt()
                                        layout(w, pl.height) { pl.placeRelative((gapPx * kk).roundToInt(), 0) }
                                    }
                                    .graphicsLayer {
                                        alpha = (1f - kotlin.math.abs(pagerPosition() - i)).coerceIn(0f, 1f)
                                    }
                            )
                        }
                    }
                }
            }
        }
    }
}
