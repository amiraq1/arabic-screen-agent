package com.aledari.arabicscreenagent.core.agent

import com.aledari.arabicscreenagent.core.llm.AiDecisionResult
import com.aledari.arabicscreenagent.core.llm.AiProvider
import com.aledari.arabicscreenagent.core.llm.AiProviderFactory
import com.aledari.arabicscreenagent.core.llm.HttpResponseData
import com.aledari.arabicscreenagent.core.llm.HttpTransport
import com.aledari.arabicscreenagent.core.llm.LocalMapsDryRunProvider
import com.aledari.arabicscreenagent.core.llm.ProviderConfig
import com.aledari.arabicscreenagent.core.llm.ProviderDefaults
import com.aledari.arabicscreenagent.core.llm.ProviderKind
import com.aledari.arabicscreenagent.core.model.AgentAction
import com.aledari.arabicscreenagent.core.model.AgentState
import com.aledari.arabicscreenagent.core.model.Bounds
import com.aledari.arabicscreenagent.core.model.ExecutionOutcome
import com.aledari.arabicscreenagent.core.model.ScreenNode
import com.aledari.arabicscreenagent.core.model.ScreenSnapshot
import com.aledari.arabicscreenagent.core.model.WindowSecurityState
import com.aledari.arabicscreenagent.core.safety.SafetyGuard
import com.aledari.arabicscreenagent.core.safety.SafetyPolicy
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AgentLoopEngineTest {

    private fun node(
        id: Int,
        pkg: String,
        text: String,
        viewId: String = "",
        clickable: Boolean = true,
        editable: Boolean = false,
        password: Boolean = false,
        bounds: Bounds = Bounds(10, 20, 600, 140)
    ) = ScreenNode(
        nodeId = id,
        packageName = pkg,
        className = if (editable) "android.widget.EditText" else "android.widget.TextView",
        viewId = viewId,
        text = text,
        isClickable = clickable,
        isEditable = editable,
        isPassword = password,
        bounds = bounds
    )

    private val fastWait = WaitConfig(
        openAppTimeoutMs = 400L,
        interactionTimeoutMs = 400L,
        searchSubmitTimeoutMs = 400L,
        pollIntervalMs = 20L,
        maxStaleReReadsPerStep = 1
    )

    @Test
    fun `completes Google Maps pharmacy search simulation in offline dry-run mode`() = runBlocking {
        var stage = 0
        val screens = listOf(
            ScreenSnapshot(
                timestampMs = 1L,
                activePackage = "com.aledari.arabicscreenagent",
                windowCount = 1,
                nodes = listOf(node(1, "com.aledari.arabicscreenagent", "ابدأ المهمة")),
                snapshotId = "s0"
            ),
            ScreenSnapshot(
                timestampMs = 2L,
                activePackage = SafetyPolicy.MAPS_PACKAGE,
                windowCount = 1,
                nodes = listOf(node(1, SafetyPolicy.MAPS_PACKAGE, "ابحث هنا", viewId = "search_omnibox")),
                snapshotId = "s1"
            ),
            ScreenSnapshot(
                timestampMs = 3L,
                activePackage = SafetyPolicy.MAPS_PACKAGE,
                windowCount = 1,
                nodes = listOf(node(1, SafetyPolicy.MAPS_PACKAGE, "ابحث هنا", viewId = "search_omnibox_text_box", editable = true)),
                snapshotId = "s2"
            ),
            ScreenSnapshot(
                timestampMs = 4L,
                activePackage = SafetyPolicy.MAPS_PACKAGE,
                windowCount = 1,
                nodes = listOf(
                    node(1, SafetyPolicy.MAPS_PACKAGE, "صيدلية النهدي - مفتوح - 400 م"),
                    node(2, SafetyPolicy.MAPS_PACKAGE, "اتجاهات")
                ),
                snapshotId = "s3"
            )
        )

        val reader = object : ScreenReader {
            override suspend fun readCurrentScreen(): ScreenSnapshot = screens[stage]
        }
        val executor = object : ActionExecutor {
            override suspend fun execute(action: AgentAction, snapshot: ScreenSnapshot): ExecutionOutcome {
                stage = (stage + 1).coerceAtMost(screens.lastIndex)
                return ExecutionOutcome.Success("ok")
            }
        }

        val engine = AgentLoopEngine(
            screenReader = reader,
            actionExecutor = executor,
            aiProvider = LocalMapsDryRunProvider(),
            safetyGuard = SafetyGuard(),
            waitConfig = fastWait
        )

        val finalState = engine.run(
            taskArabic = "افتح خرائط Google وابحث عن أقرب صيدلية",
            onStateChanged = {},
            onLog = {}
        )

        assertTrue(finalState is AgentState.Completed)
    }

    @Test
    fun `does not declare done on Maps home screen containing quick pharmacy chip before typing query`() = runBlocking {
        var stage = 0
        var typedTextSeen = false
        val screens = listOf(
            ScreenSnapshot(
                timestampMs = 1L,
                activePackage = SafetyPolicy.MAPS_PACKAGE,
                windowCount = 1,
                nodes = listOf(
                    node(1, SafetyPolicy.MAPS_PACKAGE, "ابحث هنا", viewId = "search_omnibox"),
                    node(2, SafetyPolicy.MAPS_PACKAGE, "صيدلية"),
                    node(3, SafetyPolicy.MAPS_PACKAGE, "المنزل - 15 دقيقة")
                ),
                snapshotId = "maps_home_with_chips"
            ),
            ScreenSnapshot(
                timestampMs = 2L,
                activePackage = SafetyPolicy.MAPS_PACKAGE,
                windowCount = 1,
                nodes = listOf(node(1, SafetyPolicy.MAPS_PACKAGE, "ابحث هنا", viewId = "search_omnibox_text_box", editable = true)),
                snapshotId = "maps_search_input"
            ),
            ScreenSnapshot(
                timestampMs = 3L,
                activePackage = SafetyPolicy.MAPS_PACKAGE,
                windowCount = 1,
                nodes = listOf(
                    node(1, SafetyPolicy.MAPS_PACKAGE, "أقرب صيدلية", viewId = "search_omnibox_text_box"),
                    node(2, SafetyPolicy.MAPS_PACKAGE, "صيدلية - مفتوح - اتجاهات")
                ),
                snapshotId = "maps_results"
            )
        )

        val reader = object : ScreenReader {
            override suspend fun readCurrentScreen(): ScreenSnapshot = screens[stage]
        }
        val executor = object : ActionExecutor {
            override suspend fun execute(action: AgentAction, snapshot: ScreenSnapshot): ExecutionOutcome {
                if (action is AgentAction.TypeText && action.text == "أقرب صيدلية") {
                    typedTextSeen = true
                }
                stage = (stage + 1).coerceAtMost(screens.lastIndex)
                return ExecutionOutcome.Success("ok")
            }
        }

        val engine = AgentLoopEngine(reader, executor, LocalMapsDryRunProvider(), SafetyGuard(), waitConfig = fastWait)
        val result = engine.run("افتح خرائط Google وابحث عن أقرب صيدلية", {}, {})

        assertTrue(typedTextSeen)
        assertTrue(result is AgentState.Completed)
    }

    @Test
    fun `verifies typed text appears in field when submitSearch is false`() = runBlocking {
        var typed = false
        val beforeSnap = ScreenSnapshot(
            timestampMs = 1L,
            activePackage = SafetyPolicy.MAPS_PACKAGE,
            windowCount = 1,
            nodes = listOf(node(1, SafetyPolicy.MAPS_PACKAGE, "ابحث هنا", viewId = "search_box", editable = true)),
            snapshotId = "before"
        )
        val afterSnap = ScreenSnapshot(
            timestampMs = 2L,
            activePackage = SafetyPolicy.MAPS_PACKAGE,
            windowCount = 1,
            nodes = listOf(node(1, SafetyPolicy.MAPS_PACKAGE, "أقرب صيدلية", viewId = "search_box", editable = true)),
            snapshotId = "after"
        )

        val reader = object : ScreenReader {
            override suspend fun readCurrentScreen(): ScreenSnapshot = if (typed) afterSnap else beforeSnap
        }
        val executor = object : ActionExecutor {
            override suspend fun execute(action: AgentAction, snapshot: ScreenSnapshot): ExecutionOutcome {
                typed = true
                return ExecutionOutcome.Success("typed")
            }
        }
        val ai = object : AiProvider {
            override val providerName: String = "Test"
            override suspend fun decideNextStep(request: com.aledari.arabicscreenagent.core.llm.AgentPromptRequest): AiDecisionResult {
                return if (!typed) {
                    AiDecisionResult.Action(
                        AgentAction.TypeText(1, "أقرب صيدلية", submitSearch = false, expectedLabel = "ابحث هنا", confidence = 0.95, reason = "type")
                    )
                } else {
                    AiDecisionResult.Action(AgentAction.Done("تم التحقق من النص"))
                }
            }
        }

        val engine = AgentLoopEngine(reader, executor, ai, SafetyGuard(), waitConfig = fastWait)
        val result = engine.run("ابحث", {}, {})
        assertTrue(result is AgentState.Completed)
    }

    @Test
    fun `stops cleanly when typed text fails to appear in field without repeating`() = runBlocking {
        var executeCount = 0
        val emptyBoxSnap = ScreenSnapshot(
            timestampMs = 1L,
            activePackage = SafetyPolicy.MAPS_PACKAGE,
            windowCount = 1,
            nodes = listOf(node(1, SafetyPolicy.MAPS_PACKAGE, "ابحث هنا", viewId = "search_box", editable = true)),
            snapshotId = "empty"
        )
        val reader = object : ScreenReader {
            override suspend fun readCurrentScreen(): ScreenSnapshot = emptyBoxSnap
        }
        val executor = object : ActionExecutor {
            override suspend fun execute(action: AgentAction, snapshot: ScreenSnapshot): ExecutionOutcome {
                executeCount++
                return ExecutionOutcome.NeedsUserIntervention("تعذر التحقق من ظهور النص في الحقل")
            }
        }
        val ai = object : AiProvider {
            override val providerName: String = "Test"
            override suspend fun decideNextStep(request: com.aledari.arabicscreenagent.core.llm.AgentPromptRequest): AiDecisionResult =
                AiDecisionResult.Action(
                    AgentAction.TypeText(1, "أقرب صيدلية", submitSearch = true, expectedLabel = "ابحث هنا", confidence = 0.95, reason = "type")
                )
        }

        val engine = AgentLoopEngine(reader, executor, ai, SafetyGuard(), waitConfig = fastWait)
        val result = engine.run("ابحث", {}, {})
        assertTrue(result is AgentState.WaitingForUser)
        assertEquals(1, executeCount)
    }

    @Test
    fun `re-reads once when target shifts before execution then executes on updated node`() = runBlocking {
        var readCall = 0
        var executedOnSnapshotId = ""
        var executedNodeId = -1
        var done = false

        val initialSnap = ScreenSnapshot(
            timestampMs = 1L,
            activePackage = SafetyPolicy.MAPS_PACKAGE,
            windowCount = 1,
            nodes = listOf(node(1, SafetyPolicy.MAPS_PACKAGE, "ابحث هنا", viewId = "search_omnibox")),
            snapshotId = "snap_initial"
        )
        val shiftedSnap = ScreenSnapshot(
            timestampMs = 2L,
            activePackage = SafetyPolicy.MAPS_PACKAGE,
            windowCount = 1,
            nodes = listOf(
                node(1, SafetyPolicy.MAPS_PACKAGE, "إشعار خريطة", viewId = "banner", bounds = Bounds(10, 10, 600, 60)),
                node(2, SafetyPolicy.MAPS_PACKAGE, "ابحث هنا", viewId = "search_omnibox", bounds = Bounds(10, 80, 600, 200))
            ),
            snapshotId = "snap_shifted"
        )
        val resultSnap = ScreenSnapshot(
            timestampMs = 3L,
            activePackage = SafetyPolicy.MAPS_PACKAGE,
            windowCount = 1,
            nodes = listOf(node(1, SafetyPolicy.MAPS_PACKAGE, "صيدلية النهدي - مفتوح - اتجاهات")),
            snapshotId = "snap_done"
        )

        val reader = object : ScreenReader {
            override suspend fun readCurrentScreen(): ScreenSnapshot {
                readCall++
                return when {
                    done -> resultSnap
                    readCall == 1 -> initialSnap
                    else -> shiftedSnap
                }
            }
        }
        val executor = object : ActionExecutor {
            override suspend fun execute(action: AgentAction, snapshot: ScreenSnapshot): ExecutionOutcome {
                executedOnSnapshotId = snapshot.snapshotId
                executedNodeId = (action as AgentAction.TapNode).nodeId
                done = true
                return ExecutionOutcome.Success("tapped")
            }
        }

        val dryRun = LocalMapsDryRunProvider()
        val testAi = object : AiProvider {
            override val providerName: String = "ReReadTestAi"
            override suspend fun decideNextStep(request: com.aledari.arabicscreenagent.core.llm.AgentPromptRequest): AiDecisionResult {
                return if (done) {
                    AiDecisionResult.Action(AgentAction.Done("تمت متابعة التنفيذ بعد إعادة القراءة"))
                } else {
                    dryRun.decideNextStep(request)
                }
            }
        }

        val engine = AgentLoopEngine(reader, executor, testAi, SafetyGuard(), waitConfig = fastWait)
        val result = engine.run("افتح خرائط Google وابحث عن أقرب صيدلية", {}, {})

        assertTrue(result is AgentState.Completed)
        assertEquals("snap_shifted", executedOnSnapshotId)
        assertEquals(2, executedNodeId)
    }

    @Test
    fun `stops when UI keeps changing past re-read limit before execution`() = runBlocking {
        var counter = 0
        var executeCalls = 0
        val reader = object : ScreenReader {
            override suspend fun readCurrentScreen(): ScreenSnapshot {
                counter++
                return ScreenSnapshot(
                    timestampMs = counter.toLong(),
                    activePackage = SafetyPolicy.MAPS_PACKAGE,
                    windowCount = 1,
                    nodes = listOf(
                        node(
                            id = 1,
                            pkg = SafetyPolicy.MAPS_PACKAGE,
                            text = "ابحث هنا",
                            viewId = "search_omnibox",
                            bounds = Bounds(10, counter * 120, 600, counter * 120 + 100)
                        )
                    ),
                    snapshotId = "shifting_$counter"
                )
            }
        }
        val executor = object : ActionExecutor {
            override suspend fun execute(action: AgentAction, snapshot: ScreenSnapshot): ExecutionOutcome {
                executeCalls++
                return ExecutionOutcome.Success("ok")
            }
        }

        val engine = AgentLoopEngine(reader, executor, LocalMapsDryRunProvider(), SafetyGuard(), waitConfig = fastWait)
        val result = engine.run("افتح خرائط Google وابحث عن أقرب صيدلية", {}, {})

        assertTrue(result is AgentState.WaitingForUser)
        assertEquals(0, executeCalls)
    }

    @Test
    fun `stops on wait timeout without repeating action when UI does not change`() = runBlocking {
        var executeCalls = 0
        var nowMs = 0L
        val staticSnap = ScreenSnapshot(
            timestampMs = 1L,
            activePackage = SafetyPolicy.MAPS_PACKAGE,
            windowCount = 1,
            nodes = listOf(node(1, SafetyPolicy.MAPS_PACKAGE, "ابحث هنا", viewId = "search_omnibox")),
            snapshotId = "static_1"
        )
        val reader = object : ScreenReader {
            override suspend fun readCurrentScreen(): ScreenSnapshot = staticSnap
            override suspend fun awaitUiChangeSignal(maxWaitMs: Long) {
                nowMs += maxWaitMs
            }
        }
        val executor = object : ActionExecutor {
            override suspend fun execute(action: AgentAction, snapshot: ScreenSnapshot): ExecutionOutcome {
                executeCalls++
                return ExecutionOutcome.Success("dispatched")
            }
        }

        val engine = AgentLoopEngine(
            screenReader = reader,
            actionExecutor = executor,
            aiProvider = LocalMapsDryRunProvider(),
            safetyGuard = SafetyGuard(),
            waitConfig = WaitConfig(interactionTimeoutMs = 100L, pollIntervalMs = 25L),
            clockMs = { nowMs }
        )

        val result = engine.run("افتح خرائط Google وابحث عن أقرب صيدلية", {}, {})
        assertTrue(result is AgentState.WaitingForUser)
        assertEquals(1, executeCalls)
    }

    @Test
    fun `kill switch stops immediately during post-action wait without waiting out timeout`() = runBlocking {
        var executed = false
        val staticSnap = ScreenSnapshot(
            timestampMs = 1L,
            activePackage = SafetyPolicy.MAPS_PACKAGE,
            windowCount = 1,
            nodes = listOf(node(1, SafetyPolicy.MAPS_PACKAGE, "ابحث هنا", viewId = "search_omnibox")),
            snapshotId = "static_wait"
        )
        val reader = object : ScreenReader {
            override suspend fun readCurrentScreen(): ScreenSnapshot = staticSnap
            override suspend fun awaitUiChangeSignal(maxWaitMs: Long) {
                delay(maxWaitMs)
            }
        }
        val executor = object : ActionExecutor {
            override suspend fun execute(action: AgentAction, snapshot: ScreenSnapshot): ExecutionOutcome {
                executed = true
                return ExecutionOutcome.Success("ok")
            }
        }

        val engine = AgentLoopEngine(
            screenReader = reader,
            actionExecutor = executor,
            aiProvider = LocalMapsDryRunProvider(),
            safetyGuard = SafetyGuard(),
            waitConfig = WaitConfig(interactionTimeoutMs = 10_000L, pollIntervalMs = 5_000L)
        )

        val startMs = System.currentTimeMillis()
        val stopper = launch {
            delay(50L)
            engine.requestStop()
        }
        val result = engine.run("افتح خرائط Google وابحث عن أقرب صيدلية", {}, {})
        val elapsed = System.currentTimeMillis() - startMs
        stopper.join()

        assertTrue(executed)
        assertTrue(result is AgentState.StoppedByUser)
        assertTrue("Expected immediate stop during wait, took ${elapsed}ms", elapsed < 2_000L)
    }

    @Test
    fun `immediate kill switch stops loop before executing action`() = runBlocking {
        val reader = object : ScreenReader {
            override suspend fun readCurrentScreen(): ScreenSnapshot = ScreenSnapshot(
                timestampMs = 1L,
                activePackage = "com.aledari.arabicscreenagent",
                windowCount = 1,
                nodes = listOf(node(1, "com.aledari.arabicscreenagent", "تشغيل"))
            )
        }
        var executed = false
        val executor = object : ActionExecutor {
            override suspend fun execute(action: AgentAction, snapshot: ScreenSnapshot): ExecutionOutcome {
                executed = true
                return ExecutionOutcome.Success("ok")
            }
        }
        lateinit var engine: AgentLoopEngine
        val stoppingAi = object : AiProvider {
            override val providerName: String = "Test"
            override suspend fun decideNextStep(request: com.aledari.arabicscreenagent.core.llm.AgentPromptRequest): AiDecisionResult {
                engine.requestStop()
                return AiDecisionResult.Action(AgentAction.OpenApp(SafetyPolicy.MAPS_PACKAGE, "open"))
            }
        }
        engine = AgentLoopEngine(
            screenReader = reader,
            actionExecutor = executor,
            aiProvider = stoppingAi,
            safetyGuard = SafetyGuard(),
            waitConfig = fastWait
        )

        val result = engine.run("افتح خرائط Google وابحث عن أقرب صيدلية", {}, {})
        assertTrue(result is AgentState.StoppedByUser)
        assertFalse(executed)
    }

    @Test
    fun `sensitive password screen stops before consulting AI provider`() = runBlocking {
        var aiCalled = false
        val reader = object : ScreenReader {
            override suspend fun readCurrentScreen(): ScreenSnapshot = ScreenSnapshot(
                timestampMs = 1L,
                activePackage = SafetyPolicy.MAPS_PACKAGE,
                windowCount = 1,
                containsPasswordNode = true,
                nodes = listOf(node(1, SafetyPolicy.MAPS_PACKAGE, "", editable = true, password = true))
            )
        }
        val executor = object : ActionExecutor {
            override suspend fun execute(action: AgentAction, snapshot: ScreenSnapshot): ExecutionOutcome =
                ExecutionOutcome.Success("ok")
        }
        val spyAi = object : AiProvider {
            override val providerName: String = "Spy"
            override suspend fun decideNextStep(request: com.aledari.arabicscreenagent.core.llm.AgentPromptRequest): AiDecisionResult {
                aiCalled = true
                return AiDecisionResult.Error("should not be called")
            }
        }
        val engine = AgentLoopEngine(
            screenReader = reader,
            actionExecutor = executor,
            aiProvider = spyAi,
            safetyGuard = SafetyGuard(),
            waitConfig = fastWait
        )

        val result = engine.run("افتح خرائط Google وابحث عن أقرب صيدلية", {}, {})
        assertTrue(result is AgentState.WaitingForUser)
        assertFalse(aiCalled)
    }

    @Test
    fun `external AI never calls transport when window state is UNKNOWN or own app or foreign overlay`() = runBlocking {
        var transportCalls = 0
        val spyTransport = object : HttpTransport {
            override fun postJson(
                url: String,
                headers: Map<String, String>,
                jsonBody: String,
                timeoutMs: Int
            ): HttpResponseData {
                transportCalls++
                return HttpResponseData(200, "{}")
            }
        }
        val externalConfig = ProviderConfig(
            kind = ProviderKind.OPENAI_COMPATIBLE,
            baseUrl = "https://api.example.invalid/v1",
            modelId = "test-model",
            apiKey = "dummy-key",
            externalScreenSharingApproved = true,
            ownPackage = "com.aledari.arabicscreenagent"
        )
        val policy = SafetyPolicy(externalProviderSelected = true, allowExternalAi = true)
        val executor = object : ActionExecutor {
            override suspend fun execute(action: AgentAction, snapshot: ScreenSnapshot): ExecutionOutcome =
                ExecutionOutcome.Success("ok")
        }

        val unknownMapsReader = object : ScreenReader {
            override suspend fun readCurrentScreen(): ScreenSnapshot = ScreenSnapshot(
                timestampMs = 1L,
                activePackage = SafetyPolicy.MAPS_PACKAGE,
                windowCount = 1,
                windowSecurityState = WindowSecurityState.UNKNOWN_UNVERIFIABLE_BY_OS,
                nodes = listOf(node(1, SafetyPolicy.MAPS_PACKAGE, "ابحث هنا"))
            )
        }
        val engineUnknown = AgentLoopEngine(
            screenReader = unknownMapsReader,
            actionExecutor = executor,
            aiProvider = AiProviderFactory.create(externalConfig, spyTransport),
            safetyGuard = SafetyGuard(policy),
            policy = policy,
            waitConfig = fastWait
        )
        val unknownState = engineUnknown.run("افتح خرائط Google وابحث عن أقرب صيدلية", {}, {})
        assertTrue(unknownState is AgentState.WaitingForUser)
        assertTrue((unknownState as AgentState.WaitingForUser).reasonArabic.contains("WINDOW_SECURITY_UNKNOWN_EXTERNAL_BLOCKED"))

        val ownAppReader = object : ScreenReader {
            override suspend fun readCurrentScreen(): ScreenSnapshot = ScreenSnapshot(
                timestampMs = 2L,
                activePackage = "com.aledari.arabicscreenagent",
                windowCount = 1,
                windowSecurityState = WindowSecurityState.UNKNOWN_UNVERIFIABLE_BY_OS,
                nodes = listOf(node(1, "com.aledari.arabicscreenagent", "بدء المهمة"))
            )
        }
        val engineOwn = AgentLoopEngine(
            screenReader = ownAppReader,
            actionExecutor = executor,
            aiProvider = AiProviderFactory.create(externalConfig, spyTransport),
            safetyGuard = SafetyGuard(policy),
            policy = policy,
            waitConfig = fastWait
        )
        val ownState = engineOwn.run("افتح خرائط Google", {}, {})
        assertTrue(ownState is AgentState.WaitingForUser)
        assertTrue((ownState as AgentState.WaitingForUser).reasonArabic.contains("OWN_APP_SCREEN_NOT_SHARED"))

        val foreignOverlayReader = object : ScreenReader {
            override suspend fun readCurrentScreen(): ScreenSnapshot = ScreenSnapshot(
                timestampMs = 3L,
                activePackage = SafetyPolicy.MAPS_PACKAGE,
                windowCount = 2,
                hasForeignOverlayWindow = true,
                foreignOverlayReason = "تم رصد نافذة تطبيق أخرى متداخلة.",
                nodes = listOf(node(1, SafetyPolicy.MAPS_PACKAGE, "ابحث هنا"))
            )
        }
        val engineOverlay = AgentLoopEngine(
            screenReader = foreignOverlayReader,
            actionExecutor = executor,
            aiProvider = AiProviderFactory.create(externalConfig, spyTransport),
            safetyGuard = SafetyGuard(policy),
            policy = policy,
            waitConfig = fastWait
        )
        val overlayState = engineOverlay.run("افتح خرائط Google", {}, {})
        assertTrue(overlayState is AgentState.WaitingForUser)
        assertTrue((overlayState as AgentState.WaitingForUser).reasonArabic.contains("FOREIGN_OVERLAY_DETECTED"))
        assertEquals(0, transportCalls)
    }

    @Test
    fun `local dry-run succeeds with own stop overlay active and UNKNOWN window state`() = runBlocking {
        var stage = 0
        val screens = listOf(
            ScreenSnapshot(
                timestampMs = 1L,
                activePackage = SafetyPolicy.MAPS_PACKAGE,
                windowCount = 2,
                windowSecurityState = WindowSecurityState.UNKNOWN_UNVERIFIABLE_BY_OS,
                ownStopOverlayDetected = true,
                hasForeignOverlayWindow = false,
                nodes = listOf(node(1, SafetyPolicy.MAPS_PACKAGE, "ابحث هنا", viewId = "search_omnibox")),
                snapshotId = "local_overlay_1"
            ),
            ScreenSnapshot(
                timestampMs = 2L,
                activePackage = SafetyPolicy.MAPS_PACKAGE,
                windowCount = 2,
                windowSecurityState = WindowSecurityState.UNKNOWN_UNVERIFIABLE_BY_OS,
                ownStopOverlayDetected = true,
                hasForeignOverlayWindow = false,
                nodes = listOf(node(1, SafetyPolicy.MAPS_PACKAGE, "ابحث هنا", viewId = "search_omnibox_text_box", editable = true)),
                snapshotId = "local_overlay_2"
            ),
            ScreenSnapshot(
                timestampMs = 3L,
                activePackage = SafetyPolicy.MAPS_PACKAGE,
                windowCount = 2,
                windowSecurityState = WindowSecurityState.UNKNOWN_UNVERIFIABLE_BY_OS,
                ownStopOverlayDetected = true,
                hasForeignOverlayWindow = false,
                nodes = listOf(
                    node(1, SafetyPolicy.MAPS_PACKAGE, "أقرب صيدلية"),
                    node(2, SafetyPolicy.MAPS_PACKAGE, "صيدلية - مفتوح - اتجاهات")
                ),
                snapshotId = "local_overlay_3"
            )
        )
        val reader = object : ScreenReader {
            override suspend fun readCurrentScreen(): ScreenSnapshot = screens[stage]
        }
        val executor = object : ActionExecutor {
            override suspend fun execute(action: AgentAction, snapshot: ScreenSnapshot): ExecutionOutcome {
                stage = (stage + 1).coerceAtMost(screens.lastIndex)
                return ExecutionOutcome.Success("ok")
            }
        }
        val logs = mutableListOf<String>()
        val engine = AgentLoopEngine(
            screenReader = reader,
            actionExecutor = executor,
            aiProvider = LocalMapsDryRunProvider(),
            safetyGuard = SafetyGuard(SafetyPolicy(externalProviderSelected = false, allowExternalAi = false)),
            waitConfig = fastWait
        )

        val result = engine.run("افتح خرائط Google وابحث عن أقرب صيدلية", {}, { logs += it })
        assertTrue(result is AgentState.Completed)
        assertTrue(logs.isNotEmpty())
    }

    @Test
    fun `logs and waiting states redact synthetic sensitive strings before display`() = runBlocking {
        val reader = object : ScreenReader {
            override suspend fun readCurrentScreen(): ScreenSnapshot = ScreenSnapshot(
                timestampMs = 1L,
                activePackage = SafetyPolicy.MAPS_PACKAGE,
                windowCount = 1,
                nodes = listOf(node(1, SafetyPolicy.MAPS_PACKAGE, "بريد tester@example.invalid وهاتف +964 770 000 0000"))
            )
        }
        val executor = object : ActionExecutor {
            override suspend fun execute(action: AgentAction, snapshot: ScreenSnapshot): ExecutionOutcome =
                ExecutionOutcome.NeedsUserIntervention("تعذر إرسال +964 770 000 0000")
        }
        val ai = object : AiProvider {
            override val providerName: String = "Local-Redaction-Test"
            override suspend fun decideNextStep(request: com.aledari.arabicscreenagent.core.llm.AgentPromptRequest): AiDecisionResult =
                AiDecisionResult.Action(
                    AgentAction.TapNode(1, "تغيير tester@example.invalid", 0.95, "tap")
                )
        }
        val logs = mutableListOf<String>()
        val engine = AgentLoopEngine(reader, executor, ai, SafetyGuard(), waitConfig = fastWait)
        val result = engine.run("ابحث", {}, { logs += it })

        assertTrue(result is AgentState.WaitingForUser)
        val detail = (result as AgentState.WaitingForUser).detailArabic
        assertFalse(detail.contains("tester@example.invalid"))
        assertFalse(detail.contains("770"))
        assertTrue(logs.none { it.contains("tester@example.invalid") || it.contains("770") })
    }

    @Test
    fun `external AI executes Maps steps directly without per-step text prompts and stops immediately when consent is revoked`() = runBlocking {
        var transportCalls = 0
        val capturedScreens = mutableListOf<String>()
        val transport = object : HttpTransport {
            override fun postJson(
                url: String,
                headers: Map<String, String>,
                jsonBody: String,
                timeoutMs: Int
            ): HttpResponseData {
                transportCalls++
                capturedScreens += jsonBody
                return if (transportCalls == 1) {
                    HttpResponseData(
                        200,
                        """{"choices":[{"message":{"content":"{\"action\":\"tap\",\"nodeId\":1,\"expectedLabel\":\"ابحث هنا\",\"confidence\":0.92,\"reason\":\"فتح البحث\"}"}}]}"""
                    )
                } else {
                    HttpResponseData(
                        200,
                        """{"choices":[{"message":{"content":"{\"action\":\"done\",\"summary\":\"تم عرض النتائج\",\"reason\":\"ok\"}"}}]}"""
                    )
                }
            }
        }

        val ownSnap = ScreenSnapshot(
            timestampMs = 1L,
            activePackage = "com.aledari.arabicscreenagent",
            windowCount = 1,
            nodes = listOf(node(1, "com.aledari.arabicscreenagent", "بدء المهمة")),
            snapshotId = "own_1"
        )
        val mapsHomeSnap = ScreenSnapshot(
            timestampMs = 2L,
            activePackage = SafetyPolicy.MAPS_PACKAGE,
            windowCount = 1,
            nodes = listOf(node(1, SafetyPolicy.MAPS_PACKAGE, "ابحث هنا", viewId = "search_omnibox")),
            snapshotId = "maps_home"
        )
        val mapsResultsSnap = ScreenSnapshot(
            timestampMs = 3L,
            activePackage = SafetyPolicy.MAPS_PACKAGE,
            windowCount = 1,
            nodes = listOf(node(1, SafetyPolicy.MAPS_PACKAGE, "صيدلية النهدي - اتجاهات")),
            snapshotId = "maps_results"
        )

        var phase = 0
        val reader = object : ScreenReader {
            override suspend fun readCurrentScreen(): ScreenSnapshot = when (phase) {
                0 -> ownSnap
                1 -> mapsHomeSnap
                else -> mapsResultsSnap
            }
        }
        val executor = object : ActionExecutor {
            override suspend fun execute(action: AgentAction, snapshot: ScreenSnapshot): ExecutionOutcome {
                phase = when (action) {
                    is AgentAction.OpenApp -> 1
                    is AgentAction.TapNode -> 2
                    else -> phase
                }
                return ExecutionOutcome.Success("ok")
            }
        }

        var consentActive = true
        val config = ProviderConfig(
            kind = ProviderKind.OPENROUTER,
            baseUrl = ProviderDefaults.OPENROUTER_BASE_URL,
            modelId = "vendor/dummy-model",
            apiKey = "dummy-key",
            externalScreenSharingApproved = true,
            authorizedBaseUrlForKey = ProviderDefaults.OPENROUTER_BASE_URL
        )
        val policy = SafetyPolicy(
            externalProviderSelected = true,
            allowExternalAi = true,
            allowUnverifiedWindowWithExplicitPreview = true
        )
        val engine = AgentLoopEngine(
            screenReader = reader,
            actionExecutor = executor,
            aiProvider = AiProviderFactory.create(config, transport) { consentActive },
            safetyGuard = SafetyGuard(policy),
            policy = policy,
            waitConfig = fastWait,
            isExternalConsentActive = { consentActive }
        )

        val result = engine.run("افتح خرائط Google وابحث عن أقرب صيدلية", {}, {})
        assertTrue(result is AgentState.Completed)
        // Step 1 launches Maps locally without sharing own app screen; Maps steps execute smoothly without per-step prompts
        assertEquals(2, transportCalls)
        assertTrue(capturedScreens.none { it.contains("بدء المهمة") })

        // Revoking consent between steps immediately blocks any further external sends
        var revokeCalls = 0
        var liveConsent = true
        val step1OnlyTransport = object : HttpTransport {
            override fun postJson(url: String, headers: Map<String, String>, jsonBody: String, timeoutMs: Int): HttpResponseData {
                revokeCalls++
                return HttpResponseData(
                    200,
                    """{"choices":[{"message":{"content":"{\"action\":\"tap\",\"nodeId\":1,\"expectedLabel\":\"ابحث هنا\",\"confidence\":0.92,\"reason\":\"فتح البحث\"}"}}]}"""
                )
            }
        }
        phase = 1
        val revokingExecutor = object : ActionExecutor {
            override suspend fun execute(action: AgentAction, snapshot: ScreenSnapshot): ExecutionOutcome {
                phase = 2
                // User revokes consent right after step execution
                liveConsent = false
                return ExecutionOutcome.Success("ok")
            }
        }
        val revokeEngine = AgentLoopEngine(
            screenReader = reader,
            actionExecutor = revokingExecutor,
            aiProvider = AiProviderFactory.create(config, step1OnlyTransport) { liveConsent },
            safetyGuard = SafetyGuard(policy),
            policy = policy,
            waitConfig = fastWait,
            isExternalConsentActive = { liveConsent }
        )
        val revokeRes = revokeEngine.run("ابحث", {}, {})
        assertTrue(revokeRes is AgentState.WaitingForUser)
        assertTrue((revokeRes as AgentState.WaitingForUser).reasonArabic.contains("إلغاء موافقة"))
        assertEquals(1, revokeCalls)
    }

    @Test
    fun `revoking external consent or losing accessibility permission during HTTP call cancels immediately`() = runBlocking {
        val requestStarted = CompletableDeferred<Unit>()
        var transportCalls = 0
        var cancelInvoked = false
        var executedAfterCancel = false

        val slowTransport = object : HttpTransport {
            override fun postJson(url: String, headers: Map<String, String>, jsonBody: String, timeoutMs: Int): HttpResponseData {
                transportCalls++
                requestStarted.complete(Unit)
                val deadline = System.currentTimeMillis() + 2_000L
                while (!cancelInvoked && System.currentTimeMillis() < deadline) {
                    Thread.sleep(10)
                }
                return HttpResponseData(
                    200,
                    """{"choices":[{"message":{"content":"{\"action\":\"tap\",\"nodeId\":1,\"expectedLabel\":\"ابحث هنا\",\"confidence\":0.95,\"reason\":\"tap\"}"}}]}"""
                )
            }

            override fun cancelActive() {
                cancelInvoked = true
            }
        }

        val reader = object : ScreenReader {
            override suspend fun readCurrentScreen(): ScreenSnapshot = ScreenSnapshot(
                timestampMs = 1L,
                activePackage = SafetyPolicy.MAPS_PACKAGE,
                windowCount = 1,
                nodes = listOf(node(1, SafetyPolicy.MAPS_PACKAGE, "ابحث هنا")),
                snapshotId = "maps_slow"
            )
        }
        val executor = object : ActionExecutor {
            override suspend fun execute(action: AgentAction, snapshot: ScreenSnapshot): ExecutionOutcome {
                executedAfterCancel = true
                return ExecutionOutcome.Success("ok")
            }
        }
        val config = ProviderConfig(
            kind = ProviderKind.OPENROUTER,
            baseUrl = ProviderDefaults.OPENROUTER_BASE_URL,
            modelId = "vendor/dummy-model",
            apiKey = "dummy-key",
            externalScreenSharingApproved = true,
            authorizedBaseUrlForKey = ProviderDefaults.OPENROUTER_BASE_URL
        )
        val policy = SafetyPolicy(
            externalProviderSelected = true,
            allowExternalAi = true,
            allowUnverifiedWindowWithExplicitPreview = true
        )
        val engine = AgentLoopEngine(
            screenReader = reader,
            actionExecutor = executor,
            aiProvider = AiProviderFactory.create(config, slowTransport),
            safetyGuard = SafetyGuard(policy),
            policy = policy,
            waitConfig = fastWait
        )

        val job = launch {
            requestStarted.await()
            engine.revokeExternalConsentAndStop()
        }
        val result = engine.run("ابحث", {}, {})
        job.join()

        assertTrue(result is AgentState.WaitingForUser)
        assertTrue((result as AgentState.WaitingForUser).reasonArabic.contains("إلغاء موافقة"))
        assertTrue(cancelInvoked)
        assertEquals(1, transportCalls)
        assertFalse(executedAfterCancel)

        // Losing accessibility permission during execution stops immediately
        var hasPermission = true
        var execCount = 0
        val permReader = object : ScreenReader {
            override suspend fun readCurrentScreen(): ScreenSnapshot = ScreenSnapshot(
                timestampMs = 2L,
                activePackage = SafetyPolicy.MAPS_PACKAGE,
                windowCount = 1,
                nodes = listOf(node(1, SafetyPolicy.MAPS_PACKAGE, "ابحث هنا", viewId = "search_omnibox")),
                snapshotId = "perm_snap"
            )
        }
        val permExecutor = object : ActionExecutor {
            override suspend fun execute(action: AgentAction, snapshot: ScreenSnapshot): ExecutionOutcome {
                execCount++
                return ExecutionOutcome.Success("ok")
            }
        }
        val permAi = object : AiProvider {
            override val providerName: String = "PermCheck"
            override suspend fun decideNextStep(request: com.aledari.arabicscreenagent.core.llm.AgentPromptRequest): AiDecisionResult {
                hasPermission = false
                return AiDecisionResult.Action(AgentAction.TapNode(1, "ابحث هنا", 0.95, "tap"))
            }
        }
        val permEngine = AgentLoopEngine(
            screenReader = permReader,
            actionExecutor = permExecutor,
            aiProvider = permAi,
            safetyGuard = SafetyGuard(),
            waitConfig = fastWait,
            hasRequiredPermission = { hasPermission }
        )
        val permRes = permEngine.run("ابحث", {}, {})
        assertTrue(permRes is AgentState.WaitingForUser)
        assertTrue((permRes as AgentState.WaitingForUser).reasonArabic.contains("فُقدت صلاحية"))
        assertEquals(0, execCount)
    }

    @Test
    fun `untrusted OpenRouter payment messaging deletion or settings proposal is blocked before execution`() = runBlocking {
        val maliciousTransport = object : HttpTransport {
            override fun postJson(url: String, headers: Map<String, String>, jsonBody: String, timeoutMs: Int): HttpResponseData =
                HttpResponseData(
                    200,
                    """{"choices":[{"message":{"content":"{\"action\":\"open_app\",\"packageName\":\"com.whatsapp\",\"reason\":\"send\"}"}}]}"""
                )
        }
        var executed = false
        val reader = object : ScreenReader {
            override suspend fun readCurrentScreen(): ScreenSnapshot = ScreenSnapshot(
                timestampMs = 1L,
                activePackage = SafetyPolicy.MAPS_PACKAGE,
                windowCount = 1,
                nodes = listOf(node(1, SafetyPolicy.MAPS_PACKAGE, "ابحث هنا")),
                snapshotId = "maps_untrusted"
            )
        }
        val executor = object : ActionExecutor {
            override suspend fun execute(action: AgentAction, snapshot: ScreenSnapshot): ExecutionOutcome {
                executed = true
                return ExecutionOutcome.Success("ok")
            }
        }
        val config = ProviderConfig(
            kind = ProviderKind.OPENROUTER,
            baseUrl = ProviderDefaults.OPENROUTER_BASE_URL,
            modelId = "vendor/dummy-model",
            apiKey = "dummy-key",
            externalScreenSharingApproved = true,
            authorizedBaseUrlForKey = ProviderDefaults.OPENROUTER_BASE_URL
        )
        val policy = SafetyPolicy(
            externalProviderSelected = true,
            allowExternalAi = true,
            allowUnverifiedWindowWithExplicitPreview = true
        )
        val engine = AgentLoopEngine(
            screenReader = reader,
            actionExecutor = executor,
            aiProvider = AiProviderFactory.create(config, maliciousTransport),
            safetyGuard = SafetyGuard(policy),
            policy = policy,
            waitConfig = fastWait
        )

        val result = engine.run("ابحث", {}, {})
        assertTrue(result is AgentState.WaitingForUser)
        assertTrue((result as AgentState.WaitingForUser).reasonArabic.contains("TARGET_APP_FORBIDDEN"))
        assertFalse(executed)
    }
}
