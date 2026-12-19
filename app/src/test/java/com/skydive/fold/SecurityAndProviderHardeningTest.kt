package com.skydive.fold

import com.skydive.fold.core.config.SecretStoragePolicy
import com.skydive.fold.core.device.BankingAppDetector
import com.skydive.fold.core.llm.LlmProviderKind
import com.skydive.fold.core.llm.ProviderAdapters
import com.skydive.fold.core.perception.NodeRect
import com.skydive.fold.core.perception.UiNode
import com.skydive.fold.core.routing.ActionRiskLevel
import com.skydive.fold.core.safety.OnDeviceConfirmationPolicy
import com.skydive.fold.core.safety.SensitiveFrameRedactor
import com.skydive.fold.core.shizuku.ShizukuCommandValidator
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SecurityAndProviderHardeningTest {

    @Test
    fun confirmationPolicyIgnoresModelFlagsAndUsesOnDeviceSignals() {
        OnDeviceConfirmationPolicy.ignoreModelFlags(modelConfirmed = true, modelSensitive = false)
        val send = OnDeviceConfirmationPolicy.classify(
            OnDeviceConfirmationPolicy.TargetContext(
                packageName = "com.whatsapp",
                text = "Send",
                contentDescription = "Send message",
                viewId = "com.whatsapp:id/send",
                actionType = "tap"
            )
        )
        assertTrue(send != ActionRiskLevel.NONE)

        val pay = OnDeviceConfirmationPolicy.classify(
            OnDeviceConfirmationPolicy.TargetContext(
                packageName = "com.android.chrome",
                text = "Pay now",
                viewId = "btn_pay",
                actionType = "tap"
            )
        )
        assertEquals(ActionRiskLevel.HIGH_HARD_CONFIRM, pay)

        val harmless = OnDeviceConfirmationPolicy.classify(
            OnDeviceConfirmationPolicy.TargetContext(
                packageName = "com.google.android.youtube",
                text = "Search",
                actionType = "tap"
            )
        )
        assertEquals(ActionRiskLevel.NONE, harmless)
    }

    @Test
    fun redactionDetectsPasswordsOtpCardsAndKeys() {
        assertTrue(SensitiveFrameRedactor.redactText("hunter2", isPassword = true).contains("REDACTED"))
        assertTrue(SensitiveFrameRedactor.redactText("OTP code 849201").contains("REDACTED"))
        assertTrue(SensitiveFrameRedactor.redactText("4111 1111 1111 1111").contains("REDACTED"))
        assertTrue(SensitiveFrameRedactor.redactText("sk-or-v1-abcdefghijklmnopqrstuvwxyz").contains("REDACTED"))
        assertTrue(SensitiveFrameRedactor.isSensitiveViewId("com.bank:id/cvv_input"))

        val nodes = listOf(
            UiNode(
                somId = 1,
                text = "849201",
                contentDescription = "OTP",
                viewId = "otp_code",
                isPassword = false,
                boundsPx = NodeRect(10, 10, 80, 40),
                boundsNorm = NodeRect(10, 10, 80, 40)
            )
        )
        assertTrue(SensitiveFrameRedactor.sensitiveRectsFromNodes(nodes).isNotEmpty())
    }

    @Test
    fun sensitiveAppDetectorCoversUsBanksPaymentsAndPasswordManagers() {
        assertTrue(BankingAppDetector.isSensitiveApp("com.chase.sig.android"))
        assertTrue(BankingAppDetector.isSensitiveApp("com.infonow.bofa"))
        assertTrue(BankingAppDetector.isSensitiveApp("com.wf.wellsfargomobile"))
        assertTrue(BankingAppDetector.isSensitiveApp("com.venmo"))
        assertTrue(BankingAppDetector.isSensitiveApp("com.squareup.cash"))
        assertTrue(BankingAppDetector.isSensitiveApp("com.paypal.android.p2pmobile"))
        assertTrue(BankingAppDetector.isSensitiveApp("com.robinhood.android"))
        assertTrue(BankingAppDetector.isSensitiveApp("com.google.android.apps.walletnfcrel"))
        assertTrue(BankingAppDetector.isSensitiveApp("com.x8bit.bitwarden"))
        assertTrue(BankingAppDetector.isSensitiveApp("com.onepassword.android"))
        assertTrue(BankingAppDetector.isSensitiveApp("com.example.custombank", setOf("com.example.custombank")))
        assertFalse(BankingAppDetector.isSensitiveApp("com.whatsapp"))
        assertFalse(BankingAppDetector.isSensitiveApp("com.google.android.youtube"))
    }

    @Test
    fun shizukuValidatorAcceptsNamedOpsAndRejectsGenericOrUnsafeUris() {
        assertNotNull(
            ShizukuCommandValidator.validateNamedOperation(
                "SET_WIFI",
                listOf("true")
            )
        )
        assertNull(ShizukuCommandValidator.validateNamedOperation("settings", listOf("put", "system", "foo", "1")))
        assertTrue(ShizukuCommandValidator.rejectGenericArgs(arrayOf("settings", "put", "system", "foo", "1")))
        assertTrue(ShizukuCommandValidator.isSafeLaunchUri("https://maps.google.com/?q=coffee"))
        assertFalse(ShizukuCommandValidator.isSafeLaunchUri("javascript:alert(1)"))
        assertFalse(ShizukuCommandValidator.isSafeLaunchUri("file:///sdcard/secret"))
        assertFalse(ShizukuCommandValidator.isSafeLaunchUri("intent://scan/#Intent;end"))
        assertNull(
            ShizukuCommandValidator.validateNamedOperation(
                "LAUNCH_URI",
                listOf("javascript:alert(1)")
            )
        )
    }

    @Test
    fun providerAdaptersBuildHeaderAuthAndParseToolCalls() {
        assertEquals(
            "https://api.openai.com/v1/chat/completions",
            ProviderAdapters.openAiChatCompletionsUrl("https://api.openai.com/v1")
        )
        assertEquals(
            "https://api.anthropic.com/v1/messages",
            ProviderAdapters.anthropicMessagesUrl("https://api.anthropic.com")
        )
        val openAiHeaders = ProviderAdapters.openAiAuthHeaders("sk-test")
        assertEquals("Bearer sk-test", openAiHeaders["Authorization"])
        assertFalse(openAiHeaders.values.any { it.contains("?key=") })

        val anthropicHeaders = ProviderAdapters.anthropicAuthHeaders("ant-test")
        assertEquals("ant-test", anthropicHeaders["x-api-key"])

        val openAiBody = ProviderAdapters.buildOpenAiRequest("gpt-4.1-mini", "sys", "tap send", "abc123")
        assertTrue(openAiBody.toString().contains("image_url"))
        val anthropicBody = ProviderAdapters.buildAnthropicRequest("claude-sonnet-4-5", "sys", "tap send", "abc123")
        assertTrue(anthropicBody.toString().contains("image"))

        val openAiRaw = """
            {"choices":[{"message":{"tool_calls":[{"function":{"arguments":"{\"action\":\"done\",\"answer\":\"OK\"}"}}]}}]}
        """.trimIndent()
        assertTrue(ProviderAdapters.extractOpenAiText(openAiRaw).contains("\"action\":\"done\""))

        val anthropicRaw = """
            {"content":[{"type":"tool_use","name":"android_action","input":{"action":"done","answer":"OK"}}]}
        """.trimIndent()
        assertTrue(ProviderAdapters.extractAnthropicText(anthropicRaw).contains("done"))

        assertEquals("OpenAI-compatible", LlmProviderKind.OPENAI_COMPATIBLE.label)
    }

    @Test
    fun keystorePolicyFailsClosedAndNeverPersistsPlaintext() {
        assertEquals("", SecretStoragePolicy.persistableCiphertext(Result.failure(IllegalStateException("keystore"))))
        assertEquals("", SecretStoragePolicy.persistableCiphertext(Result.success("plaintext-secret")))
        assertEquals("enc:v1:abc", SecretStoragePolicy.persistableCiphertext(Result.success("enc:v1:abc")))
        assertTrue(SecretStoragePolicy.shouldRefusePlaintextWrite("AIzaPlaintextKey"))
        assertFalse(SecretStoragePolicy.shouldRefusePlaintextWrite("enc:v1:abc"))
    }
}
