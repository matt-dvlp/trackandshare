package dev.samuelq.gpx.ui.map

import android.animation.ValueAnimator
import android.view.ViewConfiguration
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.Saver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.view.ViewCompat
import androidx.lifecycle.compose.LifecycleResumeEffect
import dev.samuelq.gpx.R
import dev.samuelq.gpx.core.analysis.bearingDegrees
import dev.samuelq.gpx.core.analysis.haversineMeters
import dev.samuelq.gpx.core.model.TrackPoint
import dev.samuelq.gpx.core.model.TrackPoints
import dev.samuelq.gpx.core.model.Waypoint
import dev.samuelq.gpx.data.map.OfflineMap
import dev.samuelq.gpx.data.map.maxViewZoom
import java.util.concurrent.atomic.AtomicReference
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.oscim.android.MapView
import org.oscim.android.canvas.AndroidBitmap
import org.oscim.core.BoundingBox
import org.oscim.core.MapPosition
import org.oscim.core.MercatorProjection
import org.oscim.core.Tile
import org.oscim.layers.marker.ItemizedLayer
import org.oscim.layers.marker.MarkerInterface
import org.oscim.layers.marker.MarkerSymbol
import org.oscim.map.Map

/**
 * Routes over an offline basemap, or over nothing if none is imported. Each layer lives in
 * a fixed [LayerGroup] so it can be swapped alone: the tile layer is expensive to recreate,
 * and the routes change every few seconds during a recording.
 */
@Composable
internal fun OfflineMapCanvas(
    /** Drawn in this order, the last on top. */
    routes: List<RouteOverlay>,
    basemaps: List<OfflineMap>,
    contentDescription: String,
    controller: MapController,
    modifier: Modifier = Modifier,
    /**
     * True while [routes] may still be missing tracks. Without it an empty first frame would
     * frame the basemap and latch there.
     */
    tracksLoading: Boolean,
    /** The recording, apart from [routes] so its growth rebuilds only its own geometry. */
    liveRoute: RouteOverlay?,
    /** In [routes], or [liveRoute]. */
    focusedTrackId: Long?,
    /** Highlighted point within [focusedTrackId]'s route, as an index into its points. */
    selectedIndex: Int?,
    /** A trim being set up on [focusedTrackId], whose route in [routes] is then only the part kept; its ends are marked. */
    trim: TrimMarks?,
    /** [focusedTrackId]'s colour, for its selected point and its [trackWaypoints]. */
    markerColor: Color,
    /** Whether to mark [liveRoute]'s last point. */
    showPuck: Boolean,
    /** [liveRoute]'s colour, for the puck, [position] and [liveWaypoints]. */
    puckColor: Color,
    /** The user's position, marked like the puck: it becomes one when a recording starts. */
    position: TrackPoint?,
    /** [focusedTrackId]'s waypoints. */
    trackWaypoints: List<Waypoint>,
    /** [liveRoute]'s waypoints. */
    liveWaypoints: List<Waypoint>,
    /** Of [trackWaypoints], those a trim would drop. */
    cutWaypoints: Set<Waypoint>,
    onSelect: (trackId: Long, index: Int) -> Unit,
    onSelectNothing: () -> Unit,
    onSelectWaypoint: (Waypoint) -> Unit,
    /** A waypoint whose pin's screen position goes to [onFollowedWaypointMove] on every camera move. */
    followedWaypoint: Waypoint?,
    /** The pin's tip, not the tap. Also called as soon as [followedWaypoint] changes. */
    onFollowedWaypointMove: (Offset) -> Unit,
    /** Space kept clear of routes, for the sheet and the controls. */
    contentPadding: PaddingValues,
    /** A track to frame once, then [onFramed]. Map taps pass null. */
    frameTrackId: Long?,
    /** [contentPadding] as it will be once the sheet or panel has settled. */
    framePadding: PaddingValues,
    onFramed: () -> Unit,
    /** A map to frame once, then [onMapFramed]. */
    frameMap: OfflineMap?,
    onMapFramed: () -> Unit,
    /** Bottom covered by a sheet; panning is clamped to its top edge. */
    sheetHeight: Dp,
    /** The same for the landscape side panel. */
    panelWidth: Dp,
    basemapStyle: BasemapStyle,
    onScaleChange: (metersPerPixel: Double) -> Unit,
    /** Kept centred through zooms and sheet moves while followed; centring on each new one is the caller's. */
    followed: TrackPoint?,
    /** Turns the map to the direction of travel while [followed]. */
    turnToHeading: Boolean,
    /** A user's drag, which ends following; never a move the app makes. */
    onDrag: () -> Unit,
    /** The map's bearing as VTM has it, on every camera move: 0 is north up. */
    onBearingChange: (Float) -> Unit,
    /** Cold-start camera, if remembered; takes priority over fitting to tracks or maps. */
    initialCamera: CameraSnapshot?,
    onCameraChange: (CameraSnapshot) -> Unit,
) {
    val density = LocalDensity.current
    val context = LocalContext.current
    val layoutDirection = LocalLayoutDirection.current

    val mapView = rememberMapViewWithLifecycle()
    val map = mapView.map()

    var basemap by remember { mutableStateOf<Basemap?>(null) }
    // Framed once: re-fitting on every route change would yank the map out from under a pan.
    var hasFramed by remember { mutableStateOf(false) }
    // From layout: first composition precedes it, and fitting to 0 x 0 zooms to the world.
    var viewSize by remember { mutableStateOf<IntSize?>(null) }

    val currentRoutes by rememberUpdatedState(routes)
    val currentLiveRoute by rememberUpdatedState(liveRoute)
    val currentFocusedId by rememberUpdatedState(focusedTrackId)
    val currentTrim by rememberUpdatedState(trim)
    val currentWaypoints by rememberUpdatedState(trackWaypoints + liveWaypoints)
    val select by rememberUpdatedState(onSelect)
    val selectNothing by rememberUpdatedState(onSelectNothing)
    val selectWaypoint by rememberUpdatedState(onSelectWaypoint)
    val currentFollowedWaypoint by rememberUpdatedState(followedWaypoint)
    val reportWaypointAt by rememberUpdatedState(onFollowedWaypointMove)
    val reportScale by rememberUpdatedState(onScaleChange)
    val reportCamera by rememberUpdatedState(onCameraChange)
    val drag by rememberUpdatedState(onDrag)
    val reportBearing by rememberUpdatedState(onBearingChange)
    // Plain, not state: a drag clears it at once, before the GL thread's next update reads it.
    val followedNow = remember { AtomicReference<TrackPoint?>(null) }

    val tapReach = remember(density) { with(density) { TAP_REACH_DP.dp.toPx() } }
    val pinHeadRadius = remember(density) { with(density) { WaypointPinHeadRadius.toPx() } }
    val pinTipLength = remember(density) { with(density) { PIN_TIP_LENGTH_DP.dp.toPx() } }
    val doublingPx = remember(density) { with(density) { QUICK_ZOOM_DOUBLING_DP.dp.toPx() } }
    // A 48dp target, the pin itself being narrower.
    val pinMinHalf = remember(density) { with(density) { 24.dp.toPx() } }
    val followMargin = remember(density) { with(density) { FOLLOW_MARGIN_DP.dp.roundToPx() } }
    val trimEndReach = remember(density) { with(density) { TRIM_END_REACH_DP.dp.toPx() } }
    // Whole levels only: the scrub dot's distance from a trim's end is judged in pixels, and a
    // finer key would rebuild the markers every frame of a pinch.
    var zoomLevel by remember { mutableIntStateOf(0) }

    val insets = remember(contentPadding, layoutDirection, density) {
        contentPadding.toInsets(density, layoutDirection)
    }
    val frameInsets = remember(framePadding, layoutDirection, density) {
        framePadding.toInsets(density, layoutDirection)
    }
    val framed by rememberUpdatedState(onFramed)

    val routeLayer = remember(map) { LineLayer(map) }
    val traceLayer = remember(map) { LineLayer(map) }
    // Bottom first; separate layers since VTM z-sorts a layer's markers by screen y. The
    // selected dot sits under the pins, unless a tapped pin put it there: then it's over the
    // rest, under only that pin. The puck is always over pins, or a waypoint dropped where
    // the user stands would hide them.
    // A trim's ends, under the scrub dot.
    val trimEndsLayer = remember(map) { markerLayer(map) }
    val belowPinsLayer = remember(map) { markerLayer(map) }
    val pinLayer = remember(map) { markerLayer(map) }
    val abovePinsLayer = remember(map) { markerLayer(map) }
    val onTopLayer = remember(map) { markerLayer(map) }

    DisposableEffect(map) {
        val layers = map.layers()
        LayerGroup.entries.forEach { layers.addGroup(it.ordinal) }
        layers.add(routeLayer.layer, LayerGroup.Routes.ordinal)
        layers.add(traceLayer.layer, LayerGroup.Trace.ordinal)
        listOf(trimEndsLayer, belowPinsLayer, pinLayer, abovePinsLayer, onTopLayer)
            .forEach { layers.add(it, LayerGroup.Markers.ordinal) }
        val taps = TapDetector(
            ViewConfiguration.get(context),
            map,
            doublingPx,
            onDrag = {
                if (followedNow.getAndSet(null) != null) drag()
            },
        ) { x, y ->
            // Waypoints first: a pin sits on its own track's line and is the more specific hit.
            val waypointHit = pickWaypoint(
                x,
                y,
                { map.screenPosition(it) },
                currentWaypoints,
                pinHeadRadius,
                pinTipLength,
                pinMinHalf,
                onTop = currentFollowedWaypoint,
            )
            if (waypointHit != null) {
                selectWaypoint(waypointHit)
            } else {
                val hit = pick(x, y, map, currentRoutes, currentLiveRoute, currentFocusedId, tapReach)
                if (hit == null) selectNothing() else select(hit.first, hit.second)
            }
        }
        map.input.bind(taps)
        // Flat, so a route keeps a recognisable shape.
        map.eventLayer.enableTilt(false)
        onDispose { map.input.unbind(taps) }
    }

    // Before layout, so a newly followed pin (maybe from a scrub, with no camera move) is placed.
    SideEffect {
        followedWaypoint?.let { reportWaypointAt(map.screenPosition(it.point)) }
    }

    // New files, colours or font scale need a new theme and data source; the only reason to
    // rebuild tiles. Font scale changes without recreating the activity.
    LaunchedEffect(map, basemaps, basemapStyle, density.fontScale) {
        basemap?.let(map::detach)
        basemap = null
        map.attachBasemap(basemaps, basemapStyle, density) { basemap = it }
    }

    val routeStyles = remember(density) { RouteStyles(density) }

    // Built off the main thread: a long track is hundreds of thousands of coordinates.
    LaunchedEffect(routeLayer, routes, focusedTrackId) {
        val built = withContext(Dispatchers.Default) { routes.toLines(routeStyles, focusedTrackId) }
        routeLayer.replaceWith(built)
    }

    // Separate so the per-few-seconds live update touches nothing else.
    LaunchedEffect(traceLayer, liveRoute) {
        val built = withContext(Dispatchers.Default) {
            listOfNotNull(liveRoute).toLines(routeStyles)
        }
        traceLayer.replaceWith(built)
    }

    // Per colour, not per selection: a new bitmap per scrub frame is a texture upload per frame.
    val symbols = remember(markerColor, puckColor, basemapStyle.land, density) {
        MarkerSymbols(markerColor, puckColor, basemapStyle.land, density)
    }

    LaunchedEffect(
        trimEndsLayer, belowPinsLayer, pinLayer, abovePinsLayer, onTopLayer, symbols, routes, liveRoute, showPuck,
        focusedTrackId, selectedIndex, trim, trackWaypoints, liveWaypoints, cutWaypoints, followedWaypoint,
        position, zoomLevel,
    ) {
        val puckRoute = liveRoute?.takeIf { showPuck }
        val here = symbols.puck(position, bearing = null)
        // An out-and-back's kept part lies over its cut part; only its ends tell them apart.
        val trimStart = trim?.start
        val trimEnd = trim?.end
        trimEndsLayer.show(symbols.trimEnds(trimStart, trimEnd))
        // Not over an end's mark, or near enough to cover it, as while that end is moved: its shape says which it is.
        val reach = trimEndReach * MercatorProjection.groundResolution(map.mapPosition)
        val markerAt = focusedPoints(focusedTrackId, routes, liveRoute, trim)?.getOrNull(selectedIndex ?: -1)
            ?.takeIf { at ->
                listOfNotNull(trimStart, trimEnd).none {
                    haversineMeters(at.latitude, at.longitude, it.latitude, it.longitude) < reach
                }
            }

        val selected = symbols.selectedDot(markerAt)
        val pinTapped = followedWaypoint != null
        belowPinsLayer.show(if (pinTapped) emptyList() else selected)
        pinLayer.show(symbols.pins(trackWaypoints, liveWaypoints, cutWaypoints, followedWaypoint))
        abovePinsLayer.show(
            symbols.puck(puckRoute?.points?.lastOrNull(), puckRoute?.headingDegrees()) + here +
                if (pinTapped) selected else emptyList(),
        )
        onTopLayer.show(symbols.onTopPin(followedWaypoint, liveWaypoints, cutWaypoints))
        map.render()
    }

    // Everything shown, unioned: bounds for both the pan clamp and the zoom-out floor.
    val extent = remember(routes, liveRoute, basemaps) {
        extentOf(routes, liveRoute, basemaps)
    }

    // Past a file's deepest zoom, magnification invents detail.
    LaunchedEffect(map, basemaps) {
        map.viewport().setMaxZoomLevel(basemaps.maxOfOrNull { it.maxViewZoom } ?: DEFAULT_MAX_ZOOM)
        map.updateMap(true)
    }

    // A frame fitted into the uncovered part, say beside the side panel, can need further out
    // than the floor below. Clamped to it, it kept its centre at the closer zoom, off screen.
    // Saved, as is framedView: back from the list, the remembered camera is restored against them.
    var framedScale by rememberSaveable { mutableStateOf<Double?>(null) }

    // Zoom-out floor: everything fits on the tighter axis, as turned. Against the whole view,
    // not the uncovered part, since the sheet comes and goes; lowered for the last frame if need be.
    val currentFramedScale by rememberUpdatedState(framedScale)
    val currentViewSize by rememberUpdatedState(viewSize)
    val floorBearing = remember { floatArrayOf(Float.NaN) }
    fun applyFloor(bearing: Float, extent: BoundingBox?) {
        val size = currentViewSize ?: return
        if (extent == null || size.width <= 0 || size.height <= 0) return
        floorBearing[0] = bearing
        val viewport = map.viewport()
        val floor = fitScale(extent, size, bearing)
        viewport.setMinScale(minOf(floor, currentFramedScale ?: floor, viewport.maxScale))
    }
    LaunchedEffect(map, extent, basemaps, viewSize, framedScale) {
        applyFloor(map.mapPosition.bearing, extent)
    }

    // Lowers the floor now, not after recomposing, or this move would be clamped to it.
    fun allowScale(scale: Double) {
        framedScale = scale
        val viewport = map.viewport()
        if (scale < viewport.minScale) viewport.setMinScale(scale)
    }

    // Clamp panning to the extent, measuring covered edges from the sheet/panel so anything
    // under one can be pulled out. Re-checked on every move since the range depends on scale.
    val cover = with(density) {
        val panel = panelWidth.roundToPx()
        Insets(
            left = if (layoutDirection == LayoutDirection.Ltr) panel else 0,
            top = 0,
            right = if (layoutDirection == LayoutDirection.Rtl) panel else 0,
            bottom = sheetHeight.roundToPx(),
        )
    }
    // The clamp admits the last framed view, or a track at the extent's edge couldn't be centred.
    var framedView by rememberSaveable(stateSaver = BoundingBoxSaver) { mutableStateOf<BoundingBox?>(null) }
    val currentExtent by rememberUpdatedState(extent)

    // Read fresh, not via recomposition: a framing move's own update must already see its view.
    fun currentClamp() = currentExtent?.including(framedView)
    val currentCover by rememberUpdatedState(cover)
    val currentInsets by rememberUpdatedState(insets)

    fun frameTo(position: MapPosition, size: IntSize) {
        allowScale(position.scale)
        framedView = position.visibleBox(size)
        map.moveTo(position, currentClamp(), currentCover)
    }

    // Tracks first, else the maps. Far apart, they're framed as marks to zoom in on.
    fun frameAll(): Boolean {
        val size = viewSize ?: return false
        val usable = size.usable(insets) ?: return false
        val maxScale = map.viewport().maxScale
        val target = extentOf(currentRoutes, currentLiveRoute, emptyList())
            ?: extentOf(emptyList(), null, basemaps)
            ?: return false
        // Replacing the last framed view, as a framed track does: one left from following a
        // recording elsewhere would stretch the clamp and pull this frame off centre.
        frameTo(fit(target, usable, insets, maxScale, map.mapPosition.bearing), size)
        hasFramed = true
        return true
    }

    // Centred in the uncovered part; with zoomIn, zooming in to [scale] if further out. Admitted
    // to the clamp like a framed track, but only if some of the extent would show: a blank view says
    // nothing about where the user is.
    fun centreOn(
        point: TrackPoint,
        zoomIn: Boolean,
        camera: MapPosition = map.mapPosition,
        scale: Double = LOCATE_SCALE,
    ): CentreResult {
        // Fresh: the update listener, bound once, calls this too.
        val clear = currentInsets
        val size = viewSize?.takeIf { it.usable(clear) != null } ?: return CentreResult.NotLaidOut
        camera.setPosition(point.latitude, point.longitude)
        if (zoomIn) camera.setScale(maxOf(camera.scale, scale).coerceAtMost(map.viewport().maxScale))
        camera.centreIn(clear)
        val view = camera.visibleBox(size)
        if (currentExtent?.intersects(view) == false) return CentreResult.OutOfBounds
        framedView = view
        map.moveTo(camera, currentClamp(), currentCover)
        return CentreResult.Centred
    }

    // For the screen reader actions: pinching needs two fingers, and nothing else zooms out.
    fun zoomBy(factor: Double): Boolean {
        val position = map.mapPosition
        val viewport = map.viewport()
        position.setScale((position.scale * factor).coerceIn(viewport.minScale, viewport.maxScale))
        val followed = followedNow.get()
        if (followed == null || centreOn(followed, zoomIn = false, position) != CentreResult.Centred) {
            map.moveTo(position, currentClamp(), currentCover)
        }
        return true
    }

    // Turns about the followed point, if any, else the view's centre.
    fun turnTo(bearing: Float) {
        val camera = map.mapPosition
        // Wrapped: VTM clamps a bearing past ±180 rather than wrapping it.
        camera.setBearing(bearing)
        val followed = followedNow.get()
        if (followed == null || centreOn(followed, zoomIn = false, camera) != CentreResult.Centred) {
            map.moveTo(camera, currentClamp(), currentCover)
        }
    }

    // Not VTM's animator: it gives up when anything else moves the camera, as the clamp does.
    val northTurn = remember { arrayOfNulls<ValueAnimator>(1) }
    DisposableEffect(Unit) { onDispose { northTurn[0]?.cancel() } }
    fun northUp() {
        val from = map.mapPosition.bearing
        if (from == 0f) return
        northTurn[0]?.cancel()
        // VTM keeps bearings within ±180, so straight to 0 is the short way.
        northTurn[0] = ValueAnimator.ofFloat(from, 0f).apply {
            duration = NORTH_UP_MS
            addUpdateListener { turnTo(it.animatedValue as Float) }
            start()
        }
    }

    val turning = followed != null && turnToHeading
    SideEffect {
        controller.zoomBy = ::zoomBy
        controller.showAll = ::frameAll
        controller.centre = { point, zoomIn -> centreOn(point, zoomIn) }
        controller.northUp = ::northUp
        followedNow.set(followed)
        // Zooms pivot on the view's centre then, so the followed point drifts least.
        map.eventLayer.setFixOnCenter(followed != null)
        // The heading turns it then; a twist mid-pinch would fight it.
        map.eventLayer.enableRotation(!turning)
    }

    // Each frame of a sheet's slide, or the point jumps to the new centre at the next turn.
    LaunchedEffect(insets) {
        followedNow.get()?.let { centreOn(it, zoomIn = false) }
    }

    // VTM's bearing is the map's turn, the negated heading.
    val headings = remember { HeadingFilter() }
    LaunchedEffect(turning) {
        if (turning) headings.startAt(-map.mapPosition.bearing.toDouble())
    }
    fun headTo(heading: Double) {
        val bearing = (-heading).toFloat()
        if (kotlin.math.abs(turn(map.mapPosition.bearing.toDouble(), bearing.toDouble())) >= HEADING_STEP_DEGREES) {
            turnTo(bearing)
        }
    }
    HeadingSensorEffect(enabled = turning, near = followed) { degrees, at ->
        headTo(headings.compass(degrees, at))
    }
    // The course between fixes, when moving fast enough for it to be sound.
    val lastFix = remember { arrayOfNulls<Pair<TrackPoint, Long>>(1) }
    LaunchedEffect(followed) {
        // Forgotten between follows, or the first course would span the break.
        val at = followed ?: return@LaunchedEffect lastFix.fill(null)
        val now = android.os.SystemClock.elapsedRealtime()
        val previous = lastFix[0]
        lastFix[0] = at to now
        if (previous == null) return@LaunchedEffect
        val (from, then) = previous
        val seconds = if (from.time != null && at.time != null) {
            java.time.Duration.between(from.time, at.time).toMillis() / 1000.0
        } else {
            (now - then) / 1000.0
        }
        val meters = haversineMeters(from.latitude, from.longitude, at.latitude, at.longitude)
        val course = headings.course(bearingDegrees(from, at), meters, seconds, now)
        if (turning) course?.let(::headTo)
    }

    // Also as screen reader actions, so a TalkBack or switch user needn't turn the buttons on.
    // On the view: Compose semantics on an AndroidView don't reach its native node.
    val zoomIn = stringResource(R.string.map_zoom_in)
    val zoomOut = stringResource(R.string.map_zoom_out)
    val showAll = stringResource(R.string.map_show_all)
    DisposableEffect(mapView, controller, zoomIn, zoomOut, showAll) {
        val ids = listOf(
            zoomIn to controller::zoomIn,
            zoomOut to controller::zoomOut,
            // Asked for, like a drag, so it ends following.
            showAll to {
                drag()
                controller.showAllTracks()
            },
        ).map { (label, act) -> ViewCompat.addAccessibilityAction(mapView, label) { _, _ -> act() } }
        onDispose { ids.forEach { ViewCompat.removeAccessibilityAction(mapView, it) } }
    }

    AndroidView(
        factory = { mapView },
        update = { it.contentDescription = contentDescription },
        modifier = modifier.onSizeChanged { viewSize = it },
    )
    DisposableEffect(map) {
        val listener = Map.UpdateListener { event, position ->
            // Back onto the followed point after a pinch or a double tap's zoom, which pivot elsewhere.
            val followed = followedNow.get()
            if (followed != null &&
                (
                    event == Map.SCALE_EVENT || event == Map.ROTATE_EVENT || event == Map.ANIM_END ||
                        map.animator().isActive
                    )
            ) {
                centreOn(followed, zoomIn = false, MapPosition().apply { copy(position) })
            }
            reportScale(MercatorProjection.groundResolution(position))
            reportBearing(position.bearing)
            // The floor depends on the bearing; a degree's turn moves it little.
            if (!(kotlin.math.abs(turn(floorBearing[0].toDouble(), position.bearing.toDouble())) < 1.0)) {
                applyFloor(position.bearing, currentExtent)
            }
            zoomLevel = position.zoomLevel
            currentFollowedWaypoint?.let { reportWaypointAt(map.screenPosition(it.point, position)) }
            // Not before first framing: until then VTM sits at whole-world, and remembering that
            // would feed back in as initialCamera.
            if (hasFramed) {
                val area = viewSize?.let { position.uncoveredArea(it, currentInsets) }
                reportCamera(CameraSnapshot(position.latitude, position.longitude, position.zoom, area))
            }
            currentClamp()?.let { map.keepInView(it, currentCover) }
        }
        map.events.bind(listener)
        onDispose { map.events.unbind(listener) }
    }
    // Fresh too: launched for a new extent, it can run after a centring in the same frame
    // widened the clamp, and would pull the camera back to the old one.
    LaunchedEffect(map, extent, framedView, viewSize, cover) {
        currentClamp()?.let { map.keepInView(it, cover) }
    }

    // Only used until a camera is remembered, i.e. once per process. Tracks first; the maps'
    // extent only once tracksLoading confirms there are none.
    val initialExtent = remember(routes, liveRoute, basemaps) {
        extentOf(routes, liveRoute, emptyList()) ?: extentOf(emptyList(), null, basemaps)
    }

    // Read once: the camera is republished as the map moves, so keying on it would restore
    // the map to its own current position.
    val rememberedCamera = remember { initialCamera }

    LaunchedEffect(map, initialExtent, tracksLoading, insets, viewSize) {
        if (hasFramed) return@LaunchedEffect

        val remembered = rememberedCamera
        if (remembered != null) {
            map.moveTo(
                MapPosition().setPosition(remembered.latitude, remembered.longitude).setZoom(remembered.zoom),
                currentClamp(),
                currentCover,
            )
            hasFramed = true
            return@LaunchedEffect
        }
        if (tracksLoading || initialExtent == null) return@LaunchedEffect
        frameAll()
    }

    // After the cold-start frame, so it wins when both land on the same composition.
    LaunchedEffect(map, frameTrackId, frameInsets, routes, viewSize) {
        val id = frameTrackId ?: return@LaunchedEffect
        val route = routes.firstOrNull { it.trackId == id } ?: return@LaunchedEffect
        val size = viewSize ?: return@LaunchedEffect
        val usable = size.usable(frameInsets) ?: return@LaunchedEffect
        // Null for a single point, which is left where the camera already is.
        extentOf(listOf(route), null, emptyList())?.let { target ->
            frameTo(fit(target, usable, frameInsets, map.viewport().maxScale, map.mapPosition.bearing), size)
        }
        hasFramed = true
        framed()
    }

    // Last, so a map asked for from settings wins over the remembered camera.
    LaunchedEffect(map, frameMap, frameInsets, viewSize) {
        val target = frameMap?.bounds ?: return@LaunchedEffect
        val size = viewSize ?: return@LaunchedEffect
        val usable = size.usable(frameInsets) ?: return@LaunchedEffect
        frameTo(fit(target, usable, frameInsets, map.viewport().maxScale, map.mapPosition.bearing), size)
        hasFramed = true
        onMapFramed()
    }

    // Nudge the least distance rather than re-centring, so scrubbing doesn't pan the map constantly.
    LaunchedEffect(map, focusedTrackId, selectedIndex, insets) {
        val at = focusedPoints(focusedTrackId, currentRoutes, currentLiveRoute, currentTrim)
            ?.getOrNull(selectedIndex ?: -1) ?: return@LaunchedEffect
        // A trim's end moves by metres, which only show close in: zoomed to once, then nudged like the rest.
        val onTrimEnd = currentTrim?.let { selectedIndex == it.kept.first || selectedIndex == it.kept.last } == true
        if (onTrimEnd && map.mapPosition.scale < TRIM_END_SCALE.coerceAtMost(map.viewport().maxScale)) {
            centreOn(at, zoomIn = true, scale = TRIM_END_SCALE)
        } else {
            map.nudgeIntoView(at, insets, followMargin)
        }
    }
}

private fun routeFor(trackId: Long?, routes: List<RouteOverlay>, liveRoute: RouteOverlay?) =
    liveRoute?.takeIf { it.trackId == trackId } ?: routes.firstOrNull { it.trackId == trackId }

/** What a chart index points into: the whole track while trimming, not the part drawn as it. */
private fun focusedPoints(trackId: Long?, routes: List<RouteOverlay>, liveRoute: RouteOverlay?, trim: TrimMarks?) =
    trim?.points ?: routeFor(trackId, routes, liveRoute)?.points

/** A trim's [kept] range of the focused track's whole [points]. */
@Immutable
class TrimMarks(val points: TrackPoints, val kept: IntRange) {
    /** Where an end has moved; one left alone is the track's own, plain to see. */
    val start: TrackPoint? get() = points.getOrNull(kept.first).takeIf { kept.first > 0 }
    val end: TrackPoint? get() = points.getOrNull(kept.last).takeIf { kept.last < points.size - 1 }

    /** Something to save, or to lose. */
    val moved: Boolean get() = kept.first > 0 || kept.last < points.size - 1
}

/** A [MapView] tied to the lifecycle; it owns a GL thread and surface that would otherwise leak. */
@Composable
private fun rememberMapViewWithLifecycle(): MapView {
    val context = LocalContext.current
    val mapView = remember { MapView(context) }
    // Remembered first, so destroyed last, after the effects that unbind from it.
    DisposableEffect(mapView) { onDispose { mapView.onDestroy() } }
    LifecycleResumeEffect(mapView) {
        mapView.onResume()
        mapView.map().resumeRedraws()
        onPauseOrDispose {
            mapView.map().pauseRedraws()
            mapView.onPause()
        }
    }
    return mapView
}

private val BoundingBoxSaver = Saver<BoundingBox?, DoubleArray>(
    save = { it?.run { doubleArrayOf(minLatitude, minLongitude, maxLatitude, maxLongitude) } },
    restore = { BoundingBox(it[0], it[1], it[2], it[3]) },
)

/** About a fingertip. */
private const val TAP_REACH_DP = 40f

/** Within this of a trim's end mark, the scrub dot would cover it. */
private const val TRIM_END_REACH_DP = 14f

/** How far inside the uncovered box a scrubbed point is kept. */
private const val FOLLOW_MARGIN_DP = 36f

/** Street level, for finding yourself; 2^15. */
private const val LOCATE_SCALE = 32768.0

/** A few hundred metres across, where a trim's step of a point or two shows; 2^17. */
private const val TRIM_END_SCALE = 131072.0

/** Used when no map is shown. */
private const val DEFAULT_MAX_ZOOM = 18

private const val NORTH_UP_MS = 300L

/** Finer turns aren't worth a redraw. */
private const val HEADING_STEP_DEGREES = 1.0

private fun markerLayer(map: Map) =
    ItemizedLayer(map, MarkerSymbol(AndroidBitmap(1, 1, 0), MarkerSymbol.HotspotPlace.CENTER))

/**
 * Replaces the layer's markers. Via addItems even when empty: removeAllItems(false) skips the
 * repopulate, so a layer emptied that way kept drawing its last markers.
 */
private fun ItemizedLayer.show(items: List<MarkerInterface>) {
    removeAllItems(false)
    addItems(items)
    update()
}

/** Camera moves asked of the map from outside it, wired once it's composed. */
@Stable
class MapController {
    internal var zoomBy: (Double) -> Boolean = { false }
    internal var showAll: () -> Boolean = { false }
    internal var centre: (TrackPoint, Boolean) -> CentreResult = { _, _ -> CentreResult.NotLaidOut }
    internal var northUp: () -> Unit = {}

    fun zoomIn() = zoomBy(2.0)
    fun zoomOut() = zoomBy(0.5)
    fun showAllTracks() = showAll()
    fun turnNorthUp() = northUp()

    /** [zoomIn] to street level, if further out. */
    fun centreOn(point: TrackPoint, zoomIn: Boolean) = centre(point, zoomIn)
}

enum class CentreResult { Centred, OutOfBounds, NotLaidOut }

/** Drag per doubling of scale in a double-tap-and-drag zoom. */
private const val QUICK_ZOOM_DOUBLING_DP = 100f
