package dev.dshn.app.acp

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject
import org.junit.Assert.assertEquals
import org.junit.Test

class AcpRpcErrorTest {
    private fun err(json: String): JsonObject = Json.parseToJsonElement(json).jsonObject

    @Test
    fun internalErrorShowsTheSdkDetails() {
        assertEquals(
            "Internal error: No credentials for provider deepseek",
            AcpClient.describeRpcError(err("""{"code":-32603,"message":"Internal error","data":{"details":"No credentials for provider deepseek"}}"""))
        )
    }

    @Test
    fun stringDataAndNestedMessageAreUsed() {
        assertEquals("Internal error: boom", AcpClient.describeRpcError(err("""{"code":-32603,"message":"Internal error","data":"boom"}""")))
        assertEquals("Invalid params: bad cwd", AcpClient.describeRpcError(err("""{"code":-32602,"message":"Invalid params","data":{"message":"bad cwd"}}""")))
    }

    @Test
    fun emptyOrMissingDataKeepsTheMessage() {
        assertEquals("Internal error", AcpClient.describeRpcError(err("""{"code":-32603,"message":"Internal error","data":{}}""")))
        assertEquals("Internal error", AcpClient.describeRpcError(err("""{"code":-32603,"message":"Internal error"}""")))
        assertEquals("ACP error", AcpClient.describeRpcError(err("""{"code":-1}""")))
    }

    @Test
    fun unknownObjectDataFallsBackToCompactJsonAndLongDetailsAreClipped() {
        assertEquals(
            "Internal error: {\"code\":\"E42\"}",
            AcpClient.describeRpcError(err("""{"code":-32603,"message":"Internal error","data":{"code":"E42"}}"""))
        )
        val long = "x".repeat(700)
        val out = AcpClient.describeRpcError(err("""{"code":-32603,"message":"Internal error","data":{"details":"$long"}}"""))
        assertEquals("Internal error: " + "x".repeat(600) + "…", out)
    }

    @Test
    fun detailAlreadyInTheMessageIsNotRepeated() {
        assertEquals(
            "Internal error: boom",
            AcpClient.describeRpcError(err("""{"code":-32603,"message":"Internal error: boom","data":{"details":"boom"}}"""))
        )
    }
}
