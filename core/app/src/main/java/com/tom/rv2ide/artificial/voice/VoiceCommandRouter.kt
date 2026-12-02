/*
 * Lightweight specialist routing for voice-issued coding tasks.
 * The selected role is passed as context to the existing configured AI provider.
 */
package com.tom.rv2ide.artificial.voice

data class RoutedVoiceCommand(
    val specialist: String,
    val prompt: String,
    val requiresTeamWorkflow: Boolean
)

object VoiceCommandRouter {
    fun route(command: String): RoutedVoiceCommand {
        val value = command.lowercase()
        val specialist = when {
            listOf("build", "gradle", "apk", "compile", "বিল্ড", "এপিকে", "কম্পাইল").any(value::contains) ->
                "Build & Release Agent"
            listOf("error", "bug", "crash", "fix", "debug", "ত্রুটি", "সমস্যা", "ভুল", "ঠিক কর").any(value::contains) ->
                "Debugging Agent"
            listOf("ui", "screen", "button", "design", "layout", "ইউআই", "স্ক্রিন", "বাটন", "ডিজাইন").any(value::contains) ->
                "Android UI Agent"
            listOf("architecture", "refactor", "module", "structure", "আর্কিটেকচার", "মডিউল").any(value::contains) ->
                "Architecture Agent"
            else -> "Android Coding Agent"
        }
        val requiresTeamWorkflow = listOf(
            "build", "create", "implement", "refactor", "fix", "debug", "apk",
            "তৈরি", "যোগ কর", "ফিচার", "সংশোধন", "ঠিক কর", "বিল্ড", "এপিকে"
        ).any(value::contains)

        val prompt = """
You are acting as the $specialist within a coordinated Android development team.
Handle this task as the assigned specialist. Inspect the actual project context, preserve
working features, make only necessary changes, and clearly report any tests you did not run.
Do not claim a build or test passed unless it was actually executed and verified.

USER VOICE COMMAND:
$command
        """.trimIndent()
        return RoutedVoiceCommand(specialist, prompt, requiresTeamWorkflow)
    }
}
