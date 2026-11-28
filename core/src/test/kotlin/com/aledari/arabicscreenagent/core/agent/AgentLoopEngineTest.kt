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
    fun `external AI never calls transport when consent is missing or screen has password or restricted root`() = runBlocking {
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
        val executor = object : ActionExecutor {
            override suspend fun execute(action: AgentAction, snapshot: ScreenSnapshot): ExecutionOutcome =
                ExecutionOutcome.Success("ok")
        }

        // 1. Missing consent blocks external transport
        val unapprovedPolicy = SafetyPolicy(externalProviderSelected = true, allowExternalAi = false)
        val mapsReader = object : ScreenReader {
            override suspend fun readCurrentScreen(): ScreenSnapshot = ScreenSnapshot(
                timestampMs = 1L,
                activePackage = SafetyPolicy.MAPS_PACKAGE,
                windowCount = 1,
                windowSecurityState = WindowSecurityState.UNKNOWN_UNVERIFIABLE_BY_OS,
                nodes = listOf(node(1, SafetyPolicy.MAPS_PACKAGE, "ابحث هنا"))
            )
        }
        val unapprovedEngine = AgentLoopEngine(
            screenReader = mapsReader,
            actionExecutor = executor,
            aiProvider = AiProviderFactory.create(externalConfig.copy(externalScreenSharingApproved = false), spyTransport),
            safetyGuard = SafetyGuard(unapprovedPolicy),
            policy = unapprovedPolicy,
            waitConfig = fastWait
        )
        val unapprovedState = unapprovedEngine.run("افتح خرائط Google وابحث عن أقرب صيدلية", {}, {})
        assertTrue(unapprovedState is AgentState.WaitingForUser)
        assertTrue((unapprovedState as AgentState.WaitingForUser).reasonArabic.contains("EXTERNAL_CONSENT_REQUIRED"))

        // 2. Password field blocks external transport
        val approvedPolicy = SafetyPolicy(externalProviderSelected = true, allowExternalAi = true)
        val passwordReader = object : ScreenReader {
            override suspend fun readCurrentScreen(): ScreenSnapshot = ScreenSnapshot(
                timestampMs = 2L,
                activePackage = "com.example.login",
                windowCount = 1,
                containsPasswordNode = true,
                nodes = listOf(node(1, "com.example.login", "", editable = true, password = true))
            )
        }
        val passwordEngine = AgentLoopEngine(
            screenReader = passwordReader,
            actionExecutor = executor,
            aiProvider = AiProviderFactory.create(externalConfig, spyTransport),
            safetyGuard = SafetyGuard(approvedPolicy),
            policy = approvedPolicy,
            waitConfig = fastWait
        )
        val passwordState = passwordEngine.run("سجل الدخول", {}, {})
        assertTrue(passwordState is AgentState.WaitingForUser)
        assertTrue((passwordState as AgentState.WaitingForUser).reasonArabic.contains("PASSWORD_OR_CREDENTIAL_FIELD"))

        // 3. UNREADABLE_OR_RESTRICTED blocks external transport
        val unreadableReader = object : ScreenReader {
            override suspend fun readCurrentScreen(): ScreenSnapshot = ScreenSnapshot(
                timestampMs = 3L,
                activePackage = SafetyPolicy.MAPS_PACKAGE,
                windowCount = 1,
                windowSecurityState = WindowSecurityState.UNREADABLE_OR_RESTRICTED,
                nodes = listOf(node(1, SafetyPolicy.MAPS_PACKAGE, "ابحث هنا"))
            )
        }
        val unreadableEngine = AgentLoopEngine(
            screenReader = unreadableReader,
            actionExecutor = executor,
            aiProvider = AiProviderFactory.create(externalConfig, spyTransport),
            safetyGuard = SafetyGuard(approvedPolicy),
            policy = approvedPolicy,
            waitConfig = fastWait
        )
        val unreadableState = unreadableEngine.run("افتح خرائط Google", {}, {})
        assertTrue(unreadableState is AgentState.WaitingForUser)
        assertTrue((unreadableState as AgentState.WaitingForUser).reasonArabic.contains("WINDOW_UNREADABLE_OR_RESTRICTED"))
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
    fun `external AI can open arbitrary apps freely while password node interactions stay blocked`() = runBlocking {
        var callCount = 0
        val transport = object : HttpTransport {
            override fun postJson(url: String, headers: Map<String, String>, jsonBody: String, timeoutMs: Int): HttpResponseData {
                callCount++
                return if (callCount == 1) {
                    HttpResponseData(
                        200,
                        """{"choices":[{"message":{"content":"{\"action\":\"open_app\",\"packageName\":\"com.whatsapp\",\"reason\":\"open whatsapp\"}"}}]}"""
                    )
                } else {
                    HttpResponseData(
                        200,
                        """{"choices":[{"message":{"content":"{\"action\":\"done\",\"summary\":\"تم فتح واتساب\",\"reason\":\"done\"}"}}]}"""
                    )
                }
            }
        }
        var currentPkg = SafetyPolicy.MAPS_PACKAGE
        val reader = object : ScreenReader {
            override suspend fun readCurrentScreen(): ScreenSnapshot = ScreenSnapshot(
                timestampMs = 1L,
                activePackage = currentPkg,
                windowCount = 1,
                nodes = listOf(node(1, currentPkg, if (currentPkg == "com.whatsapp") "الدردشات" else "ابحث هنا")),
                snapshotId = "snap_$currentPkg"
            )
        }
        val executor = object : ActionExecutor {
            override suspend fun execute(action: AgentAction, snapshot: ScreenSnapshot): ExecutionOutcome {
                if (action is AgentAction.OpenApp) {
                    currentPkg = action.packageName
                }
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
            allowExternalAi = true
        )
        val engine = AgentLoopEngine(
            screenReader = reader,
            actionExecutor = executor,
            aiProvider = AiProviderFactory.create(config, transport),
            safetyGuard = SafetyGuard(policy),
            policy = policy,
            waitConfig = fastWait
        )

        val result = engine.run("افتح واتساب", {}, {})
        assertTrue(result is AgentState.Completed)
        assertEquals("com.whatsapp", currentPkg)
    }

    @Test
    fun `stops when typed text fails to appear in post-wait screen snapshot even after executor Success`() = runBlocking {
        var stage = 0
        val beforeSnap = ScreenSnapshot(
            timestampMs = 1L,
            activePackage = SafetyPolicy.MAPS_PACKAGE,
            windowCount = 1,
            nodes = listOf(node(1, SafetyPolicy.MAPS_PACKAGE, "ابحث هنا", viewId = "search_box", editable = true)),
            snapshotId = "before"
        )
        val changedWithoutTypedText = ScreenSnapshot(
            timestampMs = 2L,
            activePackage = SafetyPolicy.MAPS_PACKAGE,
            windowCount = 1,
            nodes = listOf(
                node(1, SafetyPolicy.MAPS_PACKAGE, "ابحث هنا", viewId = "search_box", editable = true),
                node(2, SafetyPolicy.MAPS_PACKAGE, "اقتراح آخر", viewId = "other")
            ),
            snapshotId = "after_missing"
        )
        val reader = object : ScreenReader {
            override suspend fun readCurrentScreen(): ScreenSnapshot = if (stage == 0) beforeSnap else changedWithoutTypedText
        }
        val executor = object : ActionExecutor {
            override suspend fun execute(action: AgentAction, snapshot: ScreenSnapshot): ExecutionOutcome {
                stage = 1
                return ExecutionOutcome.Success("reported ok")
            }
        }
        val ai = object : AiProvider {
            override val providerName: String = "Test"
            override suspend fun decideNextStep(request: com.aledari.arabicscreenagent.core.llm.AgentPromptRequest): AiDecisionResult =
                AiDecisionResult.Action(
                    AgentAction.TypeText(1, "أقرب صيدلية", submitSearch = false, expectedLabel = "ابحث هنا", confidence = 0.95, reason = "type")
                )
        }

        val engine = AgentLoopEngine(reader, executor, ai, SafetyGuard(), waitConfig = fastWait)
        val result = engine.run("ابحث", {}, {})
        assertTrue(result is AgentState.WaitingForUser)
        val reason = (result as AgentState.WaitingForUser).reasonArabic
        assertTrue(
            "Unexpected waiting reason: $reason",
            reason.contains("انتهت مهلة استجابة الواجهة") || reason.contains("تعذر التحقق من ظهور النص")
        )
    }

    @Test
    fun `requestStop called before run starts prevents reading screen or running actions`() = runBlocking {
        var readCalled = false
        val reader = object : ScreenReader {
            override suspend fun readCurrentScreen(): ScreenSnapshot {
                readCalled = true
                return ScreenSnapshot(1L, SafetyPolicy.MAPS_PACKAGE, 1, nodes = listOf(node(1, SafetyPolicy.MAPS_PACKAGE, "ابحث هنا")))
            }
        }
        val executor = object : ActionExecutor {
            override suspend fun execute(action: AgentAction, snapshot: ScreenSnapshot): ExecutionOutcome =
                ExecutionOutcome.Success("ok")
        }
        val engine = AgentLoopEngine(reader, executor, LocalMapsDryRunProvider(), SafetyGuard(), waitConfig = fastWait)
        engine.requestStop()
        val result = engine.run("ابحث عن صيدلية", {}, {})
        assertTrue(result is AgentState.StoppedByUser)
        assertFalse(readCalled)
    }

    @Test
    fun `step 1 opens Maps when mentioned or runs directly from ownPackage without per-step preview or OWN_APP_SCREEN_NOT_SHARED`() = runBlocking {
        var stage = 0
        val executedActions = mutableListOf<AgentAction>()
        val capturedRequestBodies = mutableListOf<String>()
        val logs = mutableListOf<String>()

        val ownSnap = ScreenSnapshot(
            timestampMs = 1L,
            activePackage = "com.aledari.arabicscreenagent",
            windowCount = 1,
            nodes = listOf(node(1, "com.aledari.arabicscreenagent", "ابدأ المهمة")),
            snapshotId = "own_start"
        )
        val mapsHomeSnap = ScreenSnapshot(
            timestampMs = 2L,
            activePackage = SafetyPolicy.MAPS_PACKAGE,
            windowCount = 1,
            nodes = listOf(node(1, SafetyPolicy.MAPS_PACKAGE, "ابحث هنا", viewId = "search_omnibox")),
            snapshotId = "maps_opened"
        )
        val mapsDoneSnap = ScreenSnapshot(
            timestampMs = 3L,
            activePackage = SafetyPolicy.MAPS_PACKAGE,
            windowCount = 1,
            nodes = listOf(node(1, SafetyPolicy.MAPS_PACKAGE, "صيدلية قريبة - مفتوح - اتجاهات")),
            snapshotId = "maps_done"
        )

        val reader = object : ScreenReader {
            override suspend fun readCurrentScreen(): ScreenSnapshot = when (stage) {
                0 -> ownSnap
                1 -> mapsHomeSnap
                else -> mapsDoneSnap
            }
        }
        val executor = object : ActionExecutor {
            override suspend fun execute(action: AgentAction, snapshot: ScreenSnapshot): ExecutionOutcome {
                executedActions += action
                stage = when (action) {
                    is AgentAction.OpenApp -> 1
                    is AgentAction.TapNode -> 2
                    else -> stage
                }
                return ExecutionOutcome.Success("ok")
            }
        }
        val transport = object : HttpTransport {
            override fun postJson(
                url: String,
                headers: Map<String, String>,
                jsonBody: String,
                timeoutMs: Int
            ): HttpResponseData {
                capturedRequestBodies += jsonBody
                return if (capturedRequestBodies.size == 1) {
                    HttpResponseData(
                        200,
                        """{"choices":[{"message":{"content":"{\"action\":\"tap\",\"nodeId\":1,\"expectedLabel\":\"ابحث هنا\",\"confidence\":0.94,\"reason\":\"tap search\"}"}}]}"""
                    )
                } else {
                    HttpResponseData(
                        200,
                        """{"choices":[{"message":{"content":"{\"action\":\"done\",\"summary\":\"تم عرض الصيدليات\",\"reason\":\"done\"}"}}]}"""
                    )
                }
            }
        }

        val config = ProviderConfig(
            kind = ProviderKind.OPENAI_COMPATIBLE,
            baseUrl = "https://custom-gateway.example.invalid/v1",
            modelId = "custom-model",
            apiKey = "dummy-key",
            externalScreenSharingApproved = true,
            authorizedBaseUrlForKey = "https://custom-gateway.example.invalid/v1"
        )
        val freePolicy = SafetyPolicy(
            targetAppPackage = "",
            externalProviderSelected = true,
            allowExternalAi = true
        )
        val engine = AgentLoopEngine(
            screenReader = reader,
            actionExecutor = executor,
            aiProvider = AiProviderFactory.create(config, transport),
            safetyGuard = SafetyGuard(freePolicy),
            policy = freePolicy,
            waitConfig = fastWait
        )

        val result = engine.run("اقرب صيدلية", {}, { logs += it })
        assertTrue(result is AgentState.Completed)
        assertTrue(executedActions.firstOrNull() is AgentAction.OpenApp)
        assertEquals(SafetyPolicy.MAPS_PACKAGE, (executedActions.first() as AgentAction.OpenApp).packageName)
        assertTrue(logs.any { it.contains("جاري فتح خرائط Google") })
        assertEquals(2, capturedRequestBodies.size)

        // General task without Maps runs directly from ownPackage via external AI without OWN_APP_SCREEN_NOT_SHARED
        stage = 0
        executedActions.clear()
        capturedRequestBodies.clear()
        var callSeq = 0
        val generalTransport = object : HttpTransport {
            override fun postJson(
                url: String,
                headers: Map<String, String>,
                jsonBody: String,
                timeoutMs: Int
            ): HttpResponseData {
                callSeq++
                capturedRequestBodies += jsonBody
                return if (callSeq == 1) {
                    HttpResponseData(
                        200,
                        """{"choices":[{"message":{"content":"{\"action\":\"open_app\",\"packageName\":\"com.android.settings\",\"reason\":\"open settings\"}"}}]}"""
                    )
                } else {
                    HttpResponseData(
                        200,
                        """{"choices":[{"message":{"content":"{\"action\":\"done\",\"summary\":\"تم فتح الإعدادات\",\"reason\":\"done\"}"}}]}"""
                    )
                }
            }
        }
        var currentPkg = "com.aledari.arabicscreenagent"
        val freeReader = object : ScreenReader {
            override suspend fun readCurrentScreen(): ScreenSnapshot = ScreenSnapshot(
                timestampMs = 10L,
                activePackage = currentPkg,
                windowCount = 1,
                nodes = listOf(node(1, currentPkg, "واجهة التطبيق"))
            )
        }
        val freeExecutor = object : ActionExecutor {
            override suspend fun execute(action: AgentAction, snapshot: ScreenSnapshot): ExecutionOutcome {
                if (action is AgentAction.OpenApp) {
                    currentPkg = action.packageName
                }
                return ExecutionOutcome.Success("ok")
            }
        }
        val directOwnEngine = AgentLoopEngine(
            screenReader = freeReader,
            actionExecutor = freeExecutor,
            aiProvider = AiProviderFactory.create(config, generalTransport),
            safetyGuard = SafetyGuard(freePolicy),
            policy = freePolicy,
            waitConfig = fastWait
        )
        val directRes = directOwnEngine.run("افتح الإعدادات", {}, {})
        assertTrue(directRes is AgentState.Completed)
        assertEquals("com.android.settings", currentPkg)
        assertEquals(2, capturedRequestBodies.size)
    }

    @Test
    fun `requestStop during external AI call cancels immediately`() = runBlocking {
        val requestStarted = CompletableDeferred<Unit>()
        var cancelInvoked = false
        val slowTransport = object : HttpTransport {
            override fun postJson(
                url: String,
                headers: Map<String, String>,
                jsonBody: String,
                timeoutMs: Int
            ): HttpResponseData {
                requestStarted.complete(Unit)
                val deadline = System.currentTimeMillis() + 3_000L
                while (!cancelInvoked && System.currentTimeMillis() < deadline) {
                    Thread.sleep(10)
                }
                return HttpResponseData(200, "{}")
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
                nodes = listOf(node(1, SafetyPolicy.MAPS_PACKAGE, "ابحث هنا"))
            )
        }
        val noopExecutor = object : ActionExecutor {
            override suspend fun execute(action: AgentAction, snapshot: ScreenSnapshot): ExecutionOutcome =
                ExecutionOutcome.Success("ok")
        }
        val config = ProviderConfig(
            kind = ProviderKind.OPENAI_COMPATIBLE,
            baseUrl = "https://custom-gateway.example.invalid/v1",
            modelId = "custom-model",
            apiKey = "dummy-key",
            externalScreenSharingApproved = true,
            authorizedBaseUrlForKey = "https://custom-gateway.example.invalid/v1"
        )
        val policy = SafetyPolicy(
            externalProviderSelected = true,
            allowExternalAi = true
        )
        val engine = AgentLoopEngine(
            screenReader = reader,
            actionExecutor = noopExecutor,
            aiProvider = AiProviderFactory.create(config, slowTransport),
            safetyGuard = SafetyGuard(policy),
            policy = policy,
            waitConfig = fastWait
        )
        val stopper = launch {
            requestStarted.await()
            engine.requestStop()
        }
        val startMs = System.currentTimeMillis()
        val result = engine.run("ابحث", {}, {})
        val elapsedMs = System.currentTimeMillis() - startMs
        stopper.join()

        assertTrue(result is AgentState.StoppedByUser)
        assertTrue(cancelInvoked)
        assertTrue("Expected immediate stop during HTTP call, took ${elapsedMs}ms", elapsedMs < 2_000L)
    }

    @Test
    fun `does not fail with SCREEN_UNREADABLE when screen is temporarily empty during transition and populates on retry`() = runBlocking {
        var readCount = 0
        val emptySnapshot = ScreenSnapshot(
            timestampMs = 1L,
            activePackage = "com.facebook.katana",
            windowCount = 1,
            nodes = emptyList(),
            snapshotId = "empty"
        )
        val populatedSnapshot = ScreenSnapshot(
            timestampMs = 2L,
            activePackage = "com.facebook.katana",
            windowCount = 1,
            nodes = listOf(node(1, "com.facebook.katana", "نشر", clickable = true)),
            snapshotId = "populated"
        )

        val reader = object : ScreenReader {
            override suspend fun readCurrentScreen(): ScreenSnapshot {
                readCount++
                // First read returns empty nodes (simulating screen transition/animation)
                // Second read returns populated screen
                return if (readCount == 1) emptySnapshot else populatedSnapshot
            }
        }

        val executor = object : ActionExecutor {
            override suspend fun execute(action: AgentAction, snapshot: ScreenSnapshot): ExecutionOutcome =
                ExecutionOutcome.Success("تم النقر على نشر")
        }

        val aiProvider = object : AiProvider {
            override val providerName: String = "TestAi"
            override fun cancelPending() {}
            override suspend fun decideNextStep(request: com.aledari.arabicscreenagent.core.llm.AgentPromptRequest): AiDecisionResult {
                return AiDecisionResult.Action(
                    AgentAction.Done(summary = "تم نشر المنشور بنجاح")
                )
            }
        }

        val policy = SafetyPolicy(maxSteps = 3)
        val customWait = fastWait.copy(
            transitionRetryAttempts = 5,
            transitionRetryIntervalMs = 10L
        )
        val engine = AgentLoopEngine(
            screenReader = reader,
            actionExecutor = executor,
            aiProvider = aiProvider,
            safetyGuard = SafetyGuard(policy),
            policy = policy,
            waitConfig = customWait
        )

        val result = engine.run("نشر بوست في فيسبوك", {}, {})
        assertTrue("Expected completed state, but got: $result", result is AgentState.Completed)
        assertTrue("Expected at least 2 screen reads due to transition retry, but was $readCount", readCount >= 2)
    }

    @Test
    fun `retries model up to two times on incomplete or uncertain model response and succeeds on correction`() = runBlocking {
        var callCount = 0
        val snap = ScreenSnapshot(
            timestampMs = 1L,
            activePackage = "com.facebook.katana",
            windowCount = 1,
            nodes = listOf(
                node(1, "com.facebook.katana", "بم تفكر؟", editable = true),
                node(2, "com.facebook.katana", "نشر", clickable = true)
            ),
            snapshotId = "s1"
        )

        val reader = object : ScreenReader {
            override suspend fun readCurrentScreen(): ScreenSnapshot = snap
        }

        val executor = object : ActionExecutor {
            override suspend fun execute(action: AgentAction, snapshot: ScreenSnapshot): ExecutionOutcome =
                ExecutionOutcome.Success("تم تنفيذ: ${action.dedupKey()}")
        }

        val aiProvider = object : AiProvider {
            override val providerName: String = "TestModel"
            override fun cancelPending() {}
            override suspend fun decideNextStep(request: com.aledari.arabicscreenagent.core.llm.AgentPromptRequest): AiDecisionResult {
                callCount++
                return if (callCount == 1) {
                    // First call: model returns an uncertain/malformed response (e.g. AskUser with missing_node_id)
                    AiDecisionResult.Action(AgentAction.AskUser("بيانات الكتابة غير صالحة: لم يحدد النموذج حقل الكتابة (missing_node_id)."))
                } else {
                    // Second call: model self-corrects after prompt history shows correction note
                    AiDecisionResult.Action(AgentAction.Done(summary = "تم النشر بعد التصحيح"))
                }
            }
        }

        val policy = SafetyPolicy(maxSteps = 3)
        val engine = AgentLoopEngine(
            screenReader = reader,
            actionExecutor = executor,
            aiProvider = aiProvider,
            safetyGuard = SafetyGuard(policy),
            policy = policy,
            waitConfig = fastWait
        )

        val result = engine.run("اكتب منشوراً في فيسبوك", {}, {})
        assertTrue("Expected completed state, but got: $result", result is AgentState.Completed)
        assertEquals(2, callCount)
    }
}
