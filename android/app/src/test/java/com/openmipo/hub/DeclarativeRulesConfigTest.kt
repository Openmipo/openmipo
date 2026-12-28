package com.openmipo.hub

import com.openmipo.hub.core.DeclarativeRulesParser
import com.openmipo.hub.core.MipoRulesConfig
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class DeclarativeRulesConfigTest {

    @Test
    fun parsesBundledDefaultYamlAsset() {
        val candidates = listOf(
            // Gradle runs Android unit tests with the app module as the working directory.
            // The shared cross-platform source of truth lives in openmipo/config/ and is bundled
            // into assets/config/rules/ by the bundleSharedConfig Gradle task.
            File("../../config/rules/mipo_rules.yaml"),
            File("../config/rules/mipo_rules.yaml"),
            File("config/rules/mipo_rules.yaml"),
            File("src/main/assets/config/mipo_rules.yaml"),
            File("app/src/main/assets/config/mipo_rules.yaml"),
        )
        val yamlFile = candidates.firstOrNull { it.isFile }
        assertTrue("Expected bundled mipo_rules.yaml asset to exist", yamlFile != null)

        val parsed = DeclarativeRulesParser.parse(yamlFile!!.readText()).getOrThrow()
        assertEquals("yolo26n-pose", parsed.model.id)
        assertEquals("yolo26n-pose.onnx", parsed.model.filename)
        assertEquals(640, parsed.model.inputSize)
        assertEquals(1.10f, parsed.detection.aspectRatioThreshold, 1e-4f)
        assertEquals(10.0, parsed.detection.dwellSeconds, 1e-4)
        assertTrue(parsed.pose.enabled)
        assertEquals(52.0f, parsed.pose.torsoFallAngleDeg, 1e-3f)
        assertEquals(35.0f, parsed.pose.wallSlumpMinTorsoTiltDeg, 1e-3f)
        assertEquals(0.25f, parsed.pose.wallSlumpHipAnkleSpanRatio, 1e-3f)
        assertEquals(0.55f, parsed.pose.wallSlumpHeightDropRatio, 1e-3f)
        assertTrue(parsed.safety.prolongedDownOverrideEnabled)
        assertEquals(150.0, parsed.safety.prolongedDownOverrideSeconds, 1e-4)
        assertEquals(3072, parsed.safety.aiMaxTokens)
        assertTrue(parsed.alerts.fallProlongedOverrideBody.contains("{down_duration_minutes}"))

        // Also confirm the shared cross-platform Cloud AI prompt exists and places "reason" before "is_fall"
        val promptCandidates = listOf(
            File("../../config/prompts/verify_system.txt"),
            File("../config/prompts/verify_system.txt"),
            File("config/prompts/verify_system.txt"),
        )
        val promptFile = promptCandidates.firstOrNull { it.isFile }
        assertTrue("Expected shared openmipo/config/prompts/verify_system.txt to exist", promptFile != null)
        val promptText = promptFile!!.readText()
        val reasonIdx = promptText.indexOf("\"reason\"")
        val isFallIdx = promptText.indexOf("\"is_fall\"")
        assertTrue("Expected verify_system.txt to contain \"reason\" and \"is_fall\"", reasonIdx >= 0 && isFallIdx >= 0)
        assertTrue("Expected \"reason\" to precede \"is_fall\" in verify_system.txt", reasonIdx < isFallIdx)
    }

    @Test
    fun parsesJsonEquivalentAndClampsOutOfRangeValues() {
        val json = """
            {
              "schema_version": 1,
              "model": { "id": "custom-pose", "input_size": 9999 },
              "safety": {
                "prolonged_down_override_seconds": 999.0,
                "ai_max_tokens": 50
              },
              "alerts": {
                "fall_confirmed_body": "Line 1\nLine 2: \"{ai_reason}\""
              }
            }
        """.trimIndent()

        val parsed = DeclarativeRulesParser.parse(json).getOrThrow()
        assertEquals("custom-pose", parsed.model.id)
        assertEquals(1280, parsed.model.inputSize)
        assertEquals(180.0, parsed.safety.prolongedDownOverrideSeconds, 1e-4)
        assertEquals(256, parsed.safety.aiMaxTokens)
        assertEquals("Line 1\nLine 2: \"{ai_reason}\"", parsed.alerts.fallConfirmedBody)
    }

    @Test
    fun handlesCommentsQuotesUnknownKeysAndRoundTripsYaml() {
        val original = MipoRulesConfig()
        val yaml = DeclarativeRulesParser.toYaml(original) + "\n# trailing comment\nunknown_section:\n  ignored_key: 123\n"
        val parsed = DeclarativeRulesParser.parse(yaml).getOrThrow()
        assertEquals(original.model.id, parsed.model.id)
        assertEquals(original.safety.prolongedDownOverrideSeconds, parsed.safety.prolongedDownOverrideSeconds, 1e-4)
        assertEquals(original.safety.aiMaxTokens, parsed.safety.aiMaxTokens)
        assertEquals(original.alerts.fallProlongedOverrideBody, parsed.alerts.fallProlongedOverrideBody)
    }

    @Test
    fun rejectsEmptyOrMalformedInputAndSafelyFallsBackToFactoryDefaults() {
        assertFalse(DeclarativeRulesParser.parse("   ").isSuccess)
        assertFalse(DeclarativeRulesParser.parse("not valid yaml without colon").isSuccess)
        assertFalse(DeclarativeRulesParser.parse("safety:\n  ai_max_tokens: abc").isSuccess)
        assertFalse(DeclarativeRulesParser.parse("{\"bad\": }").isSuccess)
        assertFalse(DeclarativeRulesParser.parse("{\"schema_version\": 1} GARBAGE").isSuccess)

        val defaultYaml = DeclarativeRulesParser.toYaml(MipoRulesConfig())
        val brokenJson = DeclarativeRulesParser.parseWithFallback("{\"model\": { BROKEN", defaultYaml)
        assertTrue("Malformed JSON must fall back safely", brokenJson.fellBackToDefault)
        assertEquals("yolo26n-pose", brokenJson.config.model.id)
        assertTrue(!brokenJson.errorMessage.isNullOrBlank())

        val brokenYaml = DeclarativeRulesParser.parseWithFallback("model:\n\tbad_tab: true", defaultYaml)
        assertTrue("Malformed YAML must fall back safely", brokenYaml.fellBackToDefault)
        assertEquals(150.0, brokenYaml.config.safety.prolongedDownOverrideSeconds, 1e-4)

        val validOverride = DeclarativeRulesParser.parseWithFallback("{\"detection\": {\"dwell_seconds\": 8.0}}", defaultYaml)
        assertFalse(validOverride.fellBackToDefault)
        assertEquals(8.0, validOverride.config.detection.dwellSeconds, 1e-4)
    }
}
