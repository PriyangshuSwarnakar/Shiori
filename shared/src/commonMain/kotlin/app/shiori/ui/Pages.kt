package app.shiori.ui

import androidx.compose.animation.core.Animatable
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.SaveableStateHolder
import androidx.compose.runtime.saveable.Saver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.RoundRect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.geometry.lerp
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.GraphicsLayerScope
import androidx.compose.ui.graphics.Outline
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.withTransform
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.layer.GraphicsLayer
import androidx.compose.ui.graphics.layer.drawLayer
import androidx.compose.ui.graphics.rememberGraphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.layout
import androidx.compose.ui.layout.onPlaced
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.toSize
import androidx.compose.ui.util.lerp
import androidx.compose.ui.zIndex
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelStore
import androidx.lifecycle.ViewModelStoreOwner
import androidx.lifecycle.viewmodel.compose.LocalViewModelStoreOwner
import androidx.lifecycle.viewmodel.compose.viewModel
import app.shiori.data.MotionLevel
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

/*
 * Pages are laid over the four tabs. The page below stays alive, so going back uncovers it instead of building it
 * again, and a new page is built and laid out before it starts to move. While pages move, only their layers are
 * shifted, scaled evenly and clipped: nothing is composed, measured or drawn anew.
 */

/** One page above a tab. [progress] is 0 when closed and 1 when it fills the screen. */
@Stable
class Page(val id: Int, val route: Route, val tab: Int, internal val key: String?) {
    // Stops dead at either end. Without the bounds a spring creeps through the last pixels, which looks like stutter.
    internal val progress = Animatable(0f, visibilityThreshold = 0.001f).apply { updateBounds(0f, 1f) }
    internal var from: Rect? = null
    /** How round the tapped picture is. */
    internal var round = 12.dp
    internal val prepared = CompletableDeferred<Unit>()

    /** True once the page has stopped moving for the first time. Heavy content waits for this. */
    var settled by mutableStateOf(false)
        internal set
    internal var covering by mutableStateOf(false)
    internal var leaving by mutableStateOf(false)

    /** Tells that the first screenful is there, so that the page may start to move. */
    fun ready() { prepared.complete(Unit) }
}

val LocalPage = staticCompositionLocalOf<Page?> { null }

/** Where the posters on screen are, so that a page can grow out of one and shrink back into it. */
@Stable
class Takeoffs {
    internal class Spot { var at: LayoutCoordinates? = null; var picture: GraphicsLayer? = null; var round = 12.dp }
    internal val spots = mutableMapOf<String, Spot>()

    /** The poster that is in the air, and therefore not on its shelf. */
    internal var flying by mutableStateOf<String?>(null)

    /** The card itself as it was last drawn, to lay over the page while that turns into it. */
    internal fun picture(key: String?) = spots[key]?.picture?.takeIf { !it.isReleased }

    internal fun find(key: String?): Rect? = spots[key]?.at?.takeIf { it.isAttached }?.let { Rect(it.positionInRoot(), it.size.toSize()) }
}

val LocalTakeoffs = staticCompositionLocalOf { Takeoffs() }

/** Marks artwork that a details page opens from. [key] names both the shelf and the title. */
@Composable
fun Modifier.travels(key: String, round: Dp = 12.dp): Modifier {
    val takeoffs = LocalTakeoffs.current
    val spot = remember { Takeoffs.Spot() }
    DisposableEffect(takeoffs, key) {
        takeoffs.spots[key] = spot
        onDispose { if (takeoffs.spots[key] === spot) takeoffs.spots.remove(key) }
    }
    val layer = rememberGraphicsLayer()
    spot.picture = layer
    spot.round = round
    return onPlaced { spot.at = it }.drawWithContent {
        layer.record { this@drawWithContent.drawContent() }
        if (takeoffs.flying != key) { layer.alpha = 1f; drawLayer(layer) }
    }
}

@Stable
class Pages internal constructor(private val scope: CoroutineScope, internal val stores: Stores, internal val kept: SaveableStateHolder, internal val takeoffs: Takeoffs, saved: Saved) {
    @Serializable internal class Saved(val tab: Int = 0, val next: Int = 0, val pages: List<Entry> = emptyList())
    @Serializable internal class Entry(val id: Int, val route: Route, val tab: Int)

    internal var motion = MotionLevel.Fluid
    internal val all = mutableStateListOf<Page>()
    private var next = saved.next

    var tab by mutableIntStateOf(saved.tab)
        private set
    internal var lastTab by mutableIntStateOf(saved.tab)
        private set
    internal val fade = Animatable(1f)

    init {
        for (e in saved.pages) all += Page(e.id, e.route, e.tab, null).apply { settled = true; covering = true; scope.launch { progress.snapTo(1f) } }
    }

    internal fun save() = Saved(tab, next, all.filter { !it.leaving }.map { Entry(it.id, it.route, it.tab) })

    internal fun top() = all.lastOrNull { it.tab == tab && !it.leaving }

    /** [key] is the poster it was tapped on, if any. */
    fun open(route: Route, key: String? = null) {
        if (top()?.let { it.route == route && !it.settled } == true) return // a double tap
        val page = Page(next++, route, tab, key)
        all += page
        scope.launch {
            // Give the page a moment to load, then two frames to be laid out and drawn while still invisible.
            withTimeoutOrNull(if (route is DetailRoute || route is GuideRoute) 120 else 40) { page.prepared.await() }
            repeat(2) { withFrameNanos { } }
            takeoffs.spots[key]?.let { page.round = it.round }
            page.from = takeoffs.find(key)
            move(page, 1f)
            page.covering = true
            page.settled = true
        }
    }

    fun back() { top()?.let(::close) }

    private fun close(page: Page) {
        page.leaving = true
        page.covering = false
        scope.launch {
            aim(page)
            move(page, 0f)
            // Taking a page apart costs a few frames, so let the last one of the movement get through first.
            delay(100)
            all -= page
            stores.clear(page.id)
            kept.removeState(page.id)
        }
    }

    private fun aim(page: Page) { takeoffs.spots[page.key]?.let { page.round = it.round }; page.from = takeoffs.find(page.key) ?: page.from }

    private suspend fun move(page: Page, target: Float) {
        page.progress.animateTo(target, motion.spring(0.9f, 270f, 0.001f)) { lift(page) }
        lift(page)
        if (takeoffs.flying == page.key) takeoffs.flying = null
    }

    private fun lift(page: Page) {
        val key = page.key?.takeIf { page.from != null && page.progress.value > if (takeoffs.picture(page.key) != null) 0f else SHOWN }
        if (takeoffs.flying != key) takeoffs.flying = key
    }

    /** Follows a finger that is swiping back. */
    internal suspend fun drag(part: Float) {
        val page = top() ?: return
        if (page.covering) { page.covering = false; aim(page) }
        page.progress.snapTo(1f - part * if (page.route is DetailRoute) 0.38f else 0.5f)
        lift(page)
    }

    internal fun release() { val page = top() ?: return; scope.launch { move(page, 1f); page.covering = true; page.settled = true } }

    fun select(index: Int) {
        if (index == tab) { all.filter { it.tab == index && !it.leaving }.let { open -> // back to the start of this tab
            open.dropLast(1).forEach { all -= it; stores.clear(it.id); kept.removeState(it.id) }
            open.lastOrNull()?.let(::close)
        }; return }
        lastTab = tab
        tab = index
        scope.launch {
            // The new tab appears over the old one, which stays as it is, so that nothing dips to black in between.
            fade.snapTo(if (motion == MotionLevel.Off) 1f else 0f)
            fade.animateTo(1f, androidx.compose.animation.core.tween(180))
            lastTab = tab
        }
    }

    internal companion object {
        const val SHOWN = 0.12f
        val json = Json { ignoreUnknownKeys = true }
    }
}

/** Keeps what each page has loaded, also while the phone is turned. */
class Stores : ViewModel() {
    private class Owner : ViewModelStoreOwner { override val viewModelStore = ViewModelStore() }
    private val owners = mutableMapOf<Int, Owner>()
    fun of(id: Int): ViewModelStoreOwner = owners.getOrPut(id) { Owner() }
    fun clear(id: Int) { owners.remove(id)?.viewModelStore?.clear() }
    override fun onCleared() { owners.values.forEach { it.viewModelStore.clear() } }
}

@Composable
fun rememberPages(): Pages {
    val scope = rememberCoroutineScope()
    val stores = viewModel { Stores() }
    val kept = rememberSaveableStateHolder()
    val takeoffs = remember { Takeoffs() }
    val pages = rememberSaveable(
        saver = Saver<Pages, String>(
            save = { Pages.json.encodeToString(it.save()) },
            restore = { Pages(scope, stores, kept, takeoffs, runCatching { Pages.json.decodeFromString<Pages.Saved>(it) }.getOrDefault(Pages.Saved())) },
        ),
    ) { Pages(scope, stores, kept, takeoffs, Pages.Saved()) }
    pages.motion = LocalSettings.current.motion
    BackGesture(pages.top() != null, { pages.drag(it) }, pages::release, pages::back)
    return pages
}

/** Reports a swipe back from 0 to 1, and then either that it was called off or that it happened. */
@Composable
expect fun BackGesture(enabled: Boolean, onDrag: suspend (Float) -> Unit, onCancel: () -> Unit, onBack: () -> Unit)

/** Draws the tabs, the [bar] over them, and the pages that cover even the bar. */
@Composable
fun PageHost(pages: Pages, under: Modifier, bar: @Composable () -> Unit, tab: @Composable (Int) -> Unit, page: @Composable (Page) -> Unit) {
    val visited = remember { mutableStateListOf<Int>() }
    if (pages.tab !in visited) visited += pages.tab
    // What was left behind is still there, and would otherwise keep the keyboard open.
    val focus = LocalFocusManager.current
    LaunchedEffect(pages.tab, pages.top()) { focus.clearFocus() }
    CompositionLocalProvider(LocalTakeoffs provides pages.takeoffs) {
        Box(Modifier.fillMaxSize()) {
            Box(Modifier.fillMaxSize().then(under)) {
                for (index in visited) key(index) {
                    val current = index == pages.tab
                    val shown = current || index == pages.lastTab
                    // A hidden tab stays composed but is neither measured nor drawn, so it costs next to nothing and cannot be touched.
                    Box(
                        Modifier.zIndex(if (current) 1f else 0f).layout { m, c -> val p = if (shown) m.measure(c) else null; layout(c.maxWidth, c.maxHeight) { p?.place(0, 0) } }
                            .graphicsLayer { alpha = if (current) pages.fade.value else 1f }.background(MaterialTheme.colorScheme.background).blockTouches()
                            .then(if (current) Modifier else Modifier.clearAndSetSemantics { }),
                    ) {
                        val stack = pages.all.filter { it.tab == index }
                        Below(stack.firstOrNull()) { tab(index) }
                        stack.forEachIndexed { i, p -> if (!stack.full(i)) key(p.id) { if (stack.alive(i)) Sheet(p, stack.getOrNull(i + 1), pages, page) } }
                    }
                }
            }
            val copy = rememberGraphicsLayer()
            Box(Modifier.fillMaxSize().drawWithContent { copy.record { this@drawWithContent.drawContent() }; drawLayer(copy) }) { bar() }
            val stack = pages.all.filter { it.tab == pages.tab }
            stack.forEachIndexed { i, p -> if (stack.full(i)) key(p.id) { if (stack.alive(i)) Sheet(p, stack.getOrNull(i + 1), pages, page) } }
            // A card may land behind the bar. The bar comes back over it on the way, instead of all at once at the end.
            val low = stack.singleOrNull()?.takeIf { stack.full(0) && it.route is DetailRoute }
            if (low != null) Spacer(Modifier.fillMaxSize().drawBehind {
                val p = low.progress.value
                if (p > 0f && p < DISSOLVED) { copy.alpha = 1f - p / DISSOLVED; drawLayer(copy); copy.alpha = 1f }
            })
        }
    }
}

private fun List<Page>.full(i: Int) = (0..i).any { this[it].route is DetailRoute || this[it].route is GuideRoute }

/** Far down in a long trail, pages are put away and only remember their place. */
private fun List<Page>.alive(i: Int) = i >= size - 2 || !this[i + 2].settled

private fun Modifier.blockTouches() = pointerInput(Unit) { awaitPointerEventScope { while (true) awaitPointerEvent() } }

/** What lies under [above], which moves aside for a page that slides in. */
@Composable
private fun Below(above: Page?, content: @Composable () -> Unit) {
    Box(
        Modifier.fillMaxSize().graphicsLayer {
            val covered = above?.progress?.value ?: 0f
            alpha = if (covered >= 1f) 0f else 1f
            translationX = if (above == null || above.route is DetailRoute) 0f else -0.22f * size.width * covered
        }.then(if (above?.covering == true) Modifier.clearAndSetSemantics { } else Modifier),
    ) { content() }
}

@Composable
private fun Sheet(page: Page, above: Page?, pages: Pages, content: @Composable (Page) -> Unit) {
    val density = LocalDensity.current
    val status = WindowInsets.statusBars.getTop(density)
    Box(Modifier.fillMaxSize().blockTouches()) {
        Box(Modifier.fillMaxSize().graphicsLayer { alpha = 0.5f * page.progress.value }.background(Color.Black))
        Below(above) {
            Box(
                Modifier.fillMaxSize().graphicsLayer { if (page.route is DetailRoute) grow(page, status, pages.takeoffs.picture(page.key) != null) else slide(page) }
                    .background(MaterialTheme.colorScheme.background),
            ) {
                pages.kept.SaveableStateProvider(page.id) {
                    CompositionLocalProvider(LocalPage provides page, LocalViewModelStoreOwner provides pages.stores.of(page.id)) { content(page) }
                }
                if (page.key != null) Spacer(Modifier.fillMaxSize().drawBehind { overlay(page, status, pages.takeoffs.picture(page.key)) })
            }
        }
    }
}

private fun GraphicsLayerScope.slide(page: Page) {
    val p = page.progress.value
    translationX = size.width * (1f - p)
    clip = p < 1f
    if (clip) shape = Window(Rect(Offset.Zero, size), 28.dp.toPx() * ((1f - p) * 10f).coerceIn(0f, 1f))
}

/** Size and place of the poster on the details page. The page is lined up so that it starts exactly on the tapped one. */
internal val PosterWidth = 176.dp
internal val PosterTop = 72.dp

/** The tapped card over the page's own poster: all there is to see at 0, gone soon after. */
private fun DrawScope.overlay(page: Page, status: Int, card: GraphicsLayer?) {
    val p = page.progress.value
    if (card == null || page.from == null || p <= 0f || p >= DISSOLVED || card.size.width == 0) return
    val landing = landing(size.width, status)
    card.alpha = 1f - p / DISSOLVED
    withTransform({ translate(landing.left, landing.top); (landing.width / card.size.width).let { scale(it, it, Offset.Zero) } }) { drawLayer(card) }
}

private const val DISSOLVED = 0.45f

private fun Density.landing(width: Float, status: Int) = PosterWidth.toPx().let { Rect(Offset((width - it) / 2, status + PosterTop.toPx()), Size(it, it * 1.5f)) }

private fun GraphicsLayerScope.grow(page: Page, status: Int, whole: Boolean) {
    val p = page.progress.value
    clip = p < 1f
    // Fading a whole page is the dearest thing a phone can be asked to draw, so only do it without a card to turn into.
    alpha = if (whole && page.from != null) (if (p > 0f) 1f else 0f) else (p / Pages.SHOWN).coerceIn(0f, 1f)
    if (!clip) return
    val landing = landing(size.width, status)
    val at = growth(p, page.from, landing, size)
    transformOrigin = TransformOrigin(0f, 0f)
    scaleX = at.scale
    scaleY = at.scale
    translationX = at.offset.x
    translationY = at.offset.y
    val corner = lerp(page.round.toPx() / at.start, 28.dp.toPx(), p)
    shape = Window(at.window, corner * ((1f - p) * 10f).coerceIn(0f, 1f))
}

/** How the page is drawn: scaled, moved by [offset], and only the part inside [window] shows. */
internal class Growth(val start: Float, val scale: Float, val offset: Offset, val window: Rect)

/**
 * At 0 the page's own poster, at [landing], lies exactly on the tapped one, at [from]. There is a single scale for both
 * directions, so that nothing is ever squashed. Without a tapped poster the page grows a little around its middle.
 */
internal fun growth(p: Float, from: Rect?, landing: Rect, size: Size): Growth {
    val whole = Rect(Offset.Zero, size)
    val start = if (from == null) 0.88f else from.width / landing.width
    val scale = lerp(start, 1f, p)
    val anchor = if (from == null) whole.center else landing.center
    val at = if (from == null) anchor else lerp(from.center, anchor, p)
    val half = if (from == null) 0f else from.height / start / 2
    val opening = if (from == null) whole else Rect(landing.left, landing.center.y - half, landing.right, landing.center.y + half)
    return Growth(start, scale, Offset(at.x - anchor.x * scale, at.y - anchor.y * scale), lerp(opening, whole, p))
}

/** A rounded window onto part of a page. */
private data class Window(val rect: Rect, val radius: Float) : Shape {
    override fun createOutline(size: Size, layoutDirection: LayoutDirection, density: Density) = Outline.Rounded(RoundRect(rect, CornerRadius(radius)))
}
