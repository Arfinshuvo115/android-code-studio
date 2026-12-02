package com.tom.rv2ide.artificial.voice

import com.tom.rv2ide.artificial.agents.AIAgentManager
import kotlinx.coroutines.CompletableDeferred

/**
 * Runs a voice request through distinct specialist passes using the configured
 * provider. The passes are sequential; they are not separate model instances.
 */
class VoiceAgentOrchestrator(
    private val aiAgent: AIAgentManager,
    private val reportProgress: (String) -> Unit,
    private val reportFileModifying: (String, String) -> Unit,
    private val reportFileModified: (String, String, Boolean) -> Unit
) {
    suspend fun execute(command: String, specialist: String): String {
        val plan = runStage(
            "Planner Agent",
            """
You are the Planner Agent. Analyze the user's Android project task and create a concise,
ordered implementation plan. Do not edit or create files. Do not claim tests were run.
Return only the actionable plan.

USER REQUEST:
$command
            """.trimIndent()
        )

        reportProgress("Planner Agent completed. Handing off to $specialist…")
        val implementation = runStage(
            specialist,
            """
You are the $specialist, the implementation specialist in a sequential agent team.
Implement the user's request in the existing project using the supplied project context.
Preserve existing features and make the smallest safe changes. Follow this plan:
$plan

USER REQUEST:
$command

You may modify files only when required. Do not claim a build or test passed unless verified.
            """.trimIndent()
        )

        reportProgress("Implementation pass completed. Reviewer Agent is checking the result…")
        val review = runStage(
            "Reviewer Agent",
            """
You are the Reviewer Agent. Review the implementation made in the previous pass against
the original request and plan. Inspect the current project context supplied to you.
Do not modify files. Report concrete issues, missing requirements, and tests that still need
to be run. Never claim a test passed unless you actually ran it.

ORIGINAL REQUEST:
$command

IMPLEMENTATION REPORT:
$implementation

PLAN:
$plan
            """.trimIndent()
        )
        return """
Implementation summary:
$implementation

Reviewer report:
$review
        """.trimIndent()
    }

    private suspend fun runStage(role: String, prompt: String): String {
        val result = CompletableDeferred<String>()
        reportProgress("$role is working…")
        try {
            aiAgent.executeRequest(prompt, object : AIAgentManager.AIAgentCallback {
                override fun onProcessing(message: String) {
                    reportProgress("$role: $message")
                }

                override fun onFileModifying(filePath: String, fileName: String) {
                    reportFileModifying(filePath, fileName)
                }

                override fun onFileModified(filePath: String, fileName: String, success: Boolean) {
                    reportFileModified(filePath, fileName, success)
                }

                override fun onSuccess(
                    response: String,
                    modifications: List<AIAgentManager.ModificationResult>,
                    summary: AIAgentManager.ModificationSummary
                ) {
                    result.complete(response)
                }

                override fun onTextResponse(
                    response: String,
                    summary: AIAgentManager.ModificationSummary
                ) {
                    result.complete(response)
                }

                override fun onError(message: String) {
                    result.completeExceptionally(IllegalStateException(message))
                }

                override fun onRetry(attemptNumber: Int, message: String) {
                    reportProgress("$role retry $attemptNumber: $message")
                }
            })
        } catch (error: Exception) {
            result.completeExceptionally(error)
        }
        return result.await()
    }
}
