package com.toxon.companion.service

import android.accessibilityservice.AccessibilityService
import android.content.Intent
import android.util.Log
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import com.toxon.companion.state.CompanionBridge
import com.toxon.companion.state.MapsUiCue
import com.toxon.protocol.ManeuverType
import java.util.Locale
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

/**
 * Read-only AccessibilityService strictly scoped to `com.google.android.apps.maps`.
 *
 * Uses O(1) view-ID lookups and bounded tree inspection to extract live TurnCard elements
 * (`distance_text`, `top_cue_text`, `bottom_cue_text`, `next_step_instruction`, footer remaining
 * distance/ETA) and search/directions destination text. Also polls periodically while no route
 * polyline has been fetched yet.
 */
class MapsAccessibilityService : AccessibilityService() {

    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var periodicPollJob: Job? = null
    private var trailingPollJob: Job? = null

    private var lastProcessedMs = 0L
    private var lastLoggedSignature = ""

    override fun onServiceConnected() {
        super.onServiceConnected()
        Log.i(TAG, "MapsAccessibilityService connected")
        activeInstance = this
        CompanionBridge.setAccessibilityBound(true)
        pollMapsWindowsNow()
        startPeriodicPolling()
    }

    override fun onUnbind(intent: Intent?): Boolean {
        if (activeInstance === this) activeInstance = null
        periodicPollJob?.cancel()
        trailingPollJob?.cancel()
        CompanionBridge.setAccessibilityBound(false)
        return super.onUnbind(intent)
    }

    override fun onDestroy() {
        super.onDestroy()
        if (activeInstance === this) activeInstance = null
        periodicPollJob?.cancel()
        trailingPollJob?.cancel()
        serviceScope.cancel()
        CompanionBridge.setAccessibilityBound(false)
    }

    override fun onInterrupt() = Unit

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        if (event == null) return
        val pkg = event.packageName?.toString() ?: return
        if (pkg != MAPS_PACKAGE) return

        val now = System.currentTimeMillis()
        if (now - lastProcessedMs < DEBOUNCE_MS) {
            if (trailingPollJob?.isActive != true) {
                trailingPollJob = serviceScope.launch {
                    delay(DEBOUNCE_MS)
                    lastProcessedMs = System.currentTimeMillis()
                    pollMapsWindowsNow()
                }
            }
            return
        }
        trailingPollJob?.cancel()
        lastProcessedMs = now

        val root = rootInActiveWindow ?: findMapsRootFromWindows() ?: return
        if (root.packageName?.toString() != MAPS_PACKAGE) return
        try {
            inspectMapsHierarchy(root, now)
        } catch (t: Throwable) {
            Log.w(TAG, "Failed reading Maps accessibility tree: ${t.message}")
        }
    }

    private fun startPeriodicPolling() {
        periodicPollJob?.cancel()
        periodicPollJob = serviceScope.launch {
            while (isActive) {
                delay(POLL_INTERVAL_MS)
                if (CompanionBridge.activeRoute.value == null) {
                    pollMapsWindowsNow()
                }
            }
        }
    }

    internal fun pollMapsWindowsNow(): Boolean {
        val root = findMapsRootNode() ?: return false
        return try {
            inspectMapsHierarchy(root, System.currentTimeMillis())
            true
        } catch (t: Throwable) {
            Log.w(TAG, "Periodic Maps poll failed: ${t.message}")
            false
        }
    }

    private fun findMapsRootNode(): AccessibilityNodeInfo? {
        val active = rootInActiveWindow
        if (active?.packageName?.toString() == MAPS_PACKAGE) {
            return active
        }
        return findMapsRootFromWindows()
    }

    private fun findMapsRootFromWindows(): AccessibilityNodeInfo? {
        val windowList = runCatching { windows }.getOrNull().orEmpty()
        for (window in windowList) {
            val root = runCatching { window.root }.getOrNull() ?: continue
            if (root.packageName?.toString() == MAPS_PACKAGE) {
                return root
            }
        }
        return null
    }

    private fun inspectMapsHierarchy(root: AccessibilityNodeInfo, nowMs: Long) {
        val distanceText = findBestTextById(root, "$MAPS_PACKAGE:id/distance_text")
        val topCueText = findBestTextById(root, "$MAPS_PACKAGE:id/top_cue_text")
        val bottomCueText = findBestTextById(root, "$MAPS_PACKAGE:id/bottom_cue_text")

        val cleanedNextStep = sequenceOf(
            "$MAPS_PACKAGE:id/next_step_instruction",
            "$MAPS_PACKAGE:id/next_step_instruction_container",
        ).map { id -> cleanNextStepText(findRicherDescOrTextById(root, id)) }
            .firstOrNull { it.isNotBlank() }
            .orEmpty()

        val timeRemainingNode = findBestVisibleNodeById(root)
        val timeRemainingText = timeRemainingNode?.let(::nodeTextOrDesc).orEmpty()

        var distanceRemaining = findBestTextById(root, "$MAPS_PACKAGE:id/navigation_distance_remaining_label")
            .ifBlank { findBestTextById(root, "$MAPS_PACKAGE:id/distance_remaining_label") }
        var etaText = findBestTextById(root, "$MAPS_PACKAGE:id/navigation_eta_label")
            .ifBlank { findBestTextById(root, "$MAPS_PACKAGE:id/eta_label") }

        // Google Maps places "24 km · 3:38 PM" in an unnamed sibling TextView inside the footer container
        if (timeRemainingNode != null && (distanceRemaining.isBlank() || etaText.isBlank())) {
            val footerTexts = collectFooterContainerTexts(timeRemainingNode)
            for (text in footerTexts) {
                if (distanceRemaining.isBlank()) {
                    DISTANCE_REGEX.find(text)?.value?.replace('\u00A0', ' ')?.let { distanceRemaining = it }
                }
                if (etaText.isBlank()) {
                    ETA_REGEX.find(text)?.value?.let { etaText = it }
                }
            }
        }

        val treeSnapshot = scanMapsSemanticTree(root)
        val navSheetDestination = findArrivalDestination(treeSnapshot.navSheetTexts)
        val destinationCandidate = findBestDestinationCandidate(
            root = root,
            semanticFallback = navSheetDestination.ifBlank { treeSnapshot.destinationCandidate },
        )

        val cueTexts = buildList {
            if (topCueText.isNotBlank()) add(topCueText)
            if (bottomCueText.isNotBlank()) add(bottomCueText)
            if (cleanedNextStep.isNotBlank()) add(cleanedNextStep)
        }
        val viaRoadHint = OsrmRouteEngine.extractViaRoadHint(
            treeSnapshot.navSheetTexts + treeSnapshot.collectedTexts + cueTexts,
        )
        val corridorRoads = (
            OsrmRouteEngine.extractRoadHintsFromTexts(cueTexts, allowStandaloneRoads = true) +
                OsrmRouteEngine.extractRoadHintsFromTexts(treeSnapshot.navSheetTexts, allowStandaloneRoads = true) +
                OsrmRouteEngine.extractRoadHintsFromTexts(treeSnapshot.collectedTexts, allowStandaloneRoads = false)
            ).distinctBy(OsrmRouteEngine::corridorRoadKey)

        if (destinationCandidate.isNotBlank()) {
            CompanionBridge.onMapsDestinationObserved(
                candidate = destinationCandidate,
                corridorRoads = corridorRoads,
                viaRoadHint = viaRoadHint,
            )
        } else if (corridorRoads.isNotEmpty() || viaRoadHint.isNotBlank()) {
            CompanionBridge.onMapsCorridorRoadsObserved(
                roads = corridorRoads,
                viaRoadHint = viaRoadHint,
            )
        }

        val hasTurnCard = topCueText.isNotBlank() || distanceText.isNotBlank() || cleanedNextStep.isNotBlank()

        val corridorSummary = corridorRoads.take(6).joinToString(",")
        val sig = "$distanceText|$topCueText|$cleanedNextStep|$distanceRemaining|$etaText|$destinationCandidate|$viaRoadHint|${corridorRoads.size}|$corridorSummary"
        if (sig != lastLoggedSignature && sig.replace("|", "").isNotBlank()) {
            lastLoggedSignature = sig
            Log.i(
                TAG,
                "Maps UI cue: dist='$distanceText', top='$topCueText', next='$cleanedNextStep', rem='$distanceRemaining', eta='$etaText', dest='$destinationCandidate', via='$viaRoadHint', roads=${corridorRoads.size}[$corridorSummary]",
            )
        }

        if (hasTurnCard) {
            val nextManeuver = if (cleanedNextStep.isNotBlank()) {
                NavigationNotificationParser.inferManeuver(cleanedNextStep)
            } else {
                ManeuverType.NONE
            }
            val mergedEta = etaText.ifBlank { timeRemainingText }
            CompanionBridge.updateMapsUiCue(
                MapsUiCue(
                    distanceToTurnText = distanceText.replace('\u00A0', ' '),
                    primaryInstruction = topCueText,
                    secondaryInstruction = bottomCueText,
                    nextStepInstruction = cleanedNextStep,
                    nextStepManeuver = nextManeuver,
                    etaText = mergedEta,
                    remainingDistanceText = distanceRemaining,
                    destinationLabel = destinationCandidate,
                    updatedAtEpochMs = nowMs,
                ),
            )
        }
    }

    private fun findBestDestinationCandidate(
        root: AccessibilityNodeInfo,
        semanticFallback: String,
    ): String {
        val firstMatchIds = listOf(
            "$MAPS_PACKAGE:id/directions_endpoint_textbox",
            "$MAPS_PACKAGE:id/directions_dest_textbox",
            "$MAPS_PACKAGE:id/directions_destination_textbox",
            "$MAPS_PACKAGE:id/directions_destination_text",
            "$MAPS_PACKAGE:id/destination_textbox",
            "$MAPS_PACKAGE:id/search_omnibox_text_box",
            "$MAPS_PACKAGE:id/search_omnibox_edit_text",
            "$MAPS_PACKAGE:id/search_omnibox_text",
            "$MAPS_PACKAGE:id/place_title",
            "$MAPS_PACKAGE:id/title_textbox",
        )
        for (id in firstMatchIds) {
            val text = findBestTextOrDescById(root, id)
            if (isValidDestinationCandidate(text)) {
                return text
            }
        }

        // Waypoint rows often share an ID for origin + destination; pick the last valid non-origin row.
        val lastMatchIds = listOf(
            "$MAPS_PACKAGE:id/directions_waypoint_textbox",
            "$MAPS_PACKAGE:id/waypoint_textbox",
            "$MAPS_PACKAGE:id/directions_search_box",
        )
        for (id in lastMatchIds) {
            val nodes = runCatching { root.findAccessibilityNodeInfosByViewId(id) }.getOrNull().orEmpty()
            val lastDest = nodes.asReversed()
                .map(::nodeTextOrDesc)
                .firstOrNull(::isValidDestinationCandidate)
            if (!lastDest.isNullOrBlank()) {
                return lastDest
            }
        }

        return semanticFallback
    }

    private data class SemanticTreeSnapshot(
        val destinationCandidate: String,
        val collectedTexts: List<String>,
        val navSheetTexts: List<String>,
    )

    private fun scanMapsSemanticTree(root: AccessibilityNodeInfo): SemanticTreeSnapshot {
        val queue = ArrayDeque<Pair<AccessibilityNodeInfo, Boolean>>()
        queue.addLast(root to isNavSheetContainer(root))
        var visited = 0
        var lastSemanticCandidate = ""
        var arriveDestination = ""
        val collectedTexts = ArrayList<String>(48)
        val navSheetTexts = ArrayList<String>(48)

        while (queue.isNotEmpty() && visited < MAX_SEMANTIC_SCAN_NODES) {
            val (node, parentInSheet) = queue.removeFirst()
            if (node !== root && !node.isVisibleToUser) continue
            if (isMapCanvasNode(node)) continue
            visited++
            val inNavSheet = parentInSheet || isNavSheetContainer(node)
            val desc = node.contentDescription?.toString()?.trim().orEmpty()
            val text = node.text?.toString()?.trim().orEmpty()

            if (desc.isNotBlank()) {
                if (inNavSheet) navSheetTexts.add(desc) else collectedTexts.add(desc)
                val destMatch = SEMANTIC_DEST_DESC_REGEX.find(desc)?.groupValues?.getOrNull(1)?.trim()
                if (!destMatch.isNullOrBlank() && isValidDestinationCandidate(destMatch)) {
                    lastSemanticCandidate = destMatch
                }
                if (arriveDestination.isBlank()) {
                    val arriveMatch = SEMANTIC_ARRIVE_REGEX.find(desc)?.groupValues?.getOrNull(1)?.trim()
                    if (!arriveMatch.isNullOrBlank() && isValidDestinationCandidate(arriveMatch)) {
                        arriveDestination = arriveMatch
                    }
                }
            }
            if (text.isNotBlank()) {
                if (inNavSheet) navSheetTexts.add(text) else collectedTexts.add(text)
                if (arriveDestination.isBlank()) {
                    val arriveTextMatch = SEMANTIC_ARRIVE_REGEX.find(text)?.groupValues?.getOrNull(1)?.trim()
                    if (!arriveTextMatch.isNullOrBlank() && isValidDestinationCandidate(arriveTextMatch)) {
                        arriveDestination = arriveTextMatch
                    }
                }
            }

            for (i in 0 until node.childCount) {
                val child = node.getChild(i) ?: continue
                if (child.isVisibleToUser && !isMapCanvasNode(child)) {
                    queue.addLast(child to inNavSheet)
                }
            }
        }
        return SemanticTreeSnapshot(
            destinationCandidate = arriveDestination.ifBlank { lastSemanticCandidate },
            collectedTexts = collectedTexts,
            navSheetTexts = navSheetTexts,
        )
    }

    private fun isNavSheetContainer(node: AccessibilityNodeInfo): Boolean {
        val viewId = node.viewIdResourceName
        if (viewId == NAV_SHEET_CONTENT_VIEW_ID ||
            viewId == NAV_SHEET_VIEW_ID ||
            viewId == DETAILS_CARDLIST_VIEW_ID
        ) {
            return true
        }
        return node.className?.toString() == GMM_RECYCLER_VIEW_CLASS
    }

    private fun findArrivalDestination(texts: Iterable<String>): String {
        for (t in texts) {
            val match = SEMANTIC_ARRIVE_REGEX.find(t)?.groupValues?.getOrNull(1)?.trim()
            if (!match.isNullOrBlank() && isValidDestinationCandidate(match)) {
                return match
            }
        }
        return ""
    }

    private fun isMapCanvasNode(node: AccessibilityNodeInfo): Boolean {
        if (node.viewIdResourceName == MAP_FRAME_VIEW_ID) return true
        val cls = node.className?.toString().orEmpty()
        return cls == MAP_VIEW_CONTAINER_CLASS
    }

    private fun collectFooterContainerTexts(timeNode: AccessibilityNodeInfo): List<String> {
        val parent = timeNode.parent ?: return emptyList()
        val grandParent = parent.parent ?: parent
        val texts = mutableListOf<String>()
        val stack = ArrayDeque<AccessibilityNodeInfo>()
        stack.addLast(grandParent)
        var count = 0
        while (stack.isNotEmpty() && count < 24) {
            val n = stack.removeLast()
            count++
            val t = nodeTextOrDesc(n)
            if (t.isNotBlank()) texts.add(t)
            for (i in 0 until n.childCount) {
                n.getChild(i)?.let(stack::addLast)
            }
        }
        return texts
    }

    private fun findBestVisibleNodeById(root: AccessibilityNodeInfo): AccessibilityNodeInfo? {
        val fullId = "$MAPS_PACKAGE:id/navigation_time_remaining_label"
        val nodes = runCatching { root.findAccessibilityNodeInfosByViewId(fullId) }.getOrNull().orEmpty()
        return nodes.firstOrNull { it.isVisibleToUser && nodeTextOrDesc(it).isNotBlank() }
            ?: nodes.firstOrNull { it.isVisibleToUser }
            ?: nodes.firstOrNull { nodeTextOrDesc(it).isNotBlank() }
    }

    private fun findBestTextById(root: AccessibilityNodeInfo, fullId: String): String {
        val nodes = runCatching { root.findAccessibilityNodeInfosByViewId(fullId) }.getOrNull().orEmpty()
        val visible = nodes.firstOrNull { it.isVisibleToUser && !it.text.isNullOrBlank() }?.text?.toString()?.trim()
        if (!visible.isNullOrBlank()) return visible
        return nodes.firstOrNull { !it.text.isNullOrBlank() }?.text?.toString()?.trim().orEmpty()
    }

    private fun findBestTextOrDescById(root: AccessibilityNodeInfo, fullId: String): String {
        val nodes = runCatching { root.findAccessibilityNodeInfosByViewId(fullId) }.getOrNull().orEmpty()
        val visible = nodes.firstOrNull { it.isVisibleToUser && nodeTextOrDesc(it).isNotBlank() }
        if (visible != null) return nodeTextOrDesc(visible)
        return nodes.firstOrNull { nodeTextOrDesc(it).isNotBlank() }?.let(::nodeTextOrDesc).orEmpty()
    }

    private fun findRicherDescOrTextById(root: AccessibilityNodeInfo, fullId: String): String {
        val nodes = runCatching { root.findAccessibilityNodeInfosByViewId(fullId) }.getOrNull().orEmpty()
        val preferred = nodes.firstOrNull { it.isVisibleToUser && richerNodeDescOrText(it).isNotBlank() }
            ?: nodes.firstOrNull { richerNodeDescOrText(it).isNotBlank() }
        return preferred?.let(::richerNodeDescOrText).orEmpty()
    }

    private fun richerNodeDescOrText(node: AccessibilityNodeInfo): String {
        val desc = node.contentDescription?.toString()?.trim().orEmpty()
        val text = node.text?.toString()?.trim().orEmpty()
        if (desc.length > text.length) return desc
        if (text.isNotBlank()) return text
        if (desc.isNotBlank()) return desc
        for (i in 0 until node.childCount) {
            val child = node.getChild(i) ?: continue
            val childVal = richerNodeDescOrText(child)
            if (childVal.isNotBlank()) return childVal
        }
        return ""
    }

    private fun nodeTextOrDesc(node: AccessibilityNodeInfo): String {
        val direct = node.text?.toString()?.trim().orEmpty()
        if (direct.isNotBlank()) return direct
        val desc = node.contentDescription?.toString()?.trim().orEmpty()
        if (desc.isNotBlank()) return desc
        for (i in 0 until node.childCount) {
            val child = node.getChild(i) ?: continue
            val childText = child.text?.toString()?.trim().orEmpty()
            if (childText.isNotBlank()) return childText
            val childDesc = child.contentDescription?.toString()?.trim().orEmpty()
            if (childDesc.isNotBlank()) return childDesc
        }
        return ""
    }

    private fun cleanNextStepText(raw: String): String {
        val trimmed = raw.trim()
        if (trimmed.isBlank()) return ""
        val withoutThen = trimmed.replace(Regex("""^then(?:\s+|$)""", RegexOption.IGNORE_CASE), "").trim()
        if (withoutThen.isBlank()) return ""
        return withoutThen.replaceFirstChar { ch ->
            if (ch.isLowerCase()) ch.titlecase(Locale.US) else ch.toString()
        }
    }

    private fun isValidDestinationCandidate(candidate: String): Boolean {
        if (candidate.length < 3) return false
        val lower = candidate.lowercase(Locale.US)
        return lower !in IGNORED_TEXTS &&
            !lower.startsWith("search here") &&
            !lower.startsWith("choose destination") &&
            !lower.startsWith("choose starting") &&
            !lower.startsWith("your location") &&
            !lower.startsWith("your destination") &&
            !lower.startsWith("add destination") &&
            lower != "destination"
    }

    companion object {
        private const val TAG = "ToxonMapsA11y"
        private const val MAPS_PACKAGE = "com.google.android.apps.maps"
        private const val MAP_FRAME_VIEW_ID = "$MAPS_PACKAGE:id/map_frame"
        private const val NAV_SHEET_VIEW_ID = "$MAPS_PACKAGE:id/nav_sheet"
        private const val NAV_SHEET_CONTENT_VIEW_ID = "$MAPS_PACKAGE:id/nav_sheet_content"
        private const val DETAILS_CARDLIST_VIEW_ID = "$MAPS_PACKAGE:id/details_cardlist"
        private const val MAP_VIEW_CONTAINER_CLASS = "com.google.android.apps.gmm.base.views.map.MapViewContainer"
        private const val GMM_RECYCLER_VIEW_CLASS =
            "com.google.android.apps.gmm.base.components.gmmrecyclerview.GmmRecyclerView"
        private const val DEBOUNCE_MS = 400L
        private const val POLL_INTERVAL_MS = 4_000L
        private const val MAX_SEMANTIC_SCAN_NODES = 1400

        @Volatile
        private var activeInstance: MapsAccessibilityService? = null

        fun requestPollNow(): Boolean {
            val service = activeInstance ?: return false
            service.serviceScope.launch {
                service.pollMapsWindowsNow()
            }
            return true
        }

        private val DISTANCE_REGEX = Regex("""\b(\d+(?:[.,]\d+)?\s?(?:km|m|mi|ft|yd))\b""", RegexOption.IGNORE_CASE)
        private val ETA_REGEX = Regex("""\b(\d{1,2}:\d{2}(?:\s?[AP]M)?)\b""", RegexOption.IGNORE_CASE)
        private val SEMANTIC_DEST_DESC_REGEX = Regex(
            """^(?:Destination|To)\s*[,:]\s*(.+)$""",
            RegexOption.IGNORE_CASE,
        )
        private val SEMANTIC_ARRIVE_REGEX = Regex(
            """^(?:Arriving at|Arrive at)\s+(.+)$""",
            RegexOption.IGNORE_CASE,
        )

        private val IGNORED_TEXTS = setOf(
            "search",
            "search here",
            "search along route",
            "directions",
            "start",
            "exit",
            "re-center",
            "overview",
            "mute",
            "add a report",
            "share trip progress",
            "destination",
            "your destination",
        )
    }
}
