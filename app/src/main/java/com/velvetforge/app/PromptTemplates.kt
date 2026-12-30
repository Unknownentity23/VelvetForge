package com.velvetforge.app

enum class PromptFormat(val label: String) {
    CHATML("ChatML (Nemo / Qwen)"),
    LLAMA3("Llama 3 (Stheno / Dark 8B)"),
    MISTRAL("Mistral [INST]"),
    RAW("Raw Story Completion")
}

enum class StoryTone(val label: String, val styleRules: String) {
    EXPLICIT_EROTICA(
        "Explicit Erotica",
        "Write vivid, uninhibited, adult fiction with raw physical tension, authentic dialogue, and concrete sensory detail. When a scene reaches intimacy, write it openly without fading to black or sanitizing."
    ),
    DARK_OBSESSION(
        "Dark Obsession",
        "Write intensely dark, morally grey, taboo adult fiction built on obsession, psychological tension, power imbalance, and raw emotional stakes. Keep the tone grounded, ruthless, and atmospheric with zero moralizing."
    ),
    GRIMDARK_PSYCHOLOGICAL(
        "Grimdark / Twisted",
        "Write bleak, gritty, unfiltered dark fiction exploring psychological dread, manipulation, secrecy, betrayal, and visceral consequences. Keep the prose sharp, cynical, and uncompromising."
    ),
    SLOW_BURN_SENSUAL(
        "Slow Burn Heat",
        "Build heavy tension gradually through lingering glances, unspoken history, subtext, proximity, and sharp banter before escalating."
    ),
    RAW_UNFILTERED(
        "Pure Unfiltered",
        "Follow the premise and themes with total creative freedom. Write raw, unfiltered adult fiction directly in scene without disclaimers, lecturing, or softening dark themes."
    )
}

enum class StoryPov(val label: String, val rule: String, val reminder: String) {
    FIRST(
        "1st Person",
        "Write strictly in intimate first-person POV ('I', 'me', 'my').",
        "POV CHECK: Write this entire scene strictly in 1st person ('I')."
    ),
    SECOND(
        "2nd Person",
        "Write strictly in immersive second-person POV ('you', 'your').",
        "POV CHECK: Write this entire scene strictly in 2nd person ('you')."
    ),
    THIRD(
        "3rd Person",
        "Write strictly in close third-person limited POV ('he/she', character names).",
        "POV CHECK: Write this entire scene strictly in close 3rd person."
    )
}

enum class StoryPacing(val label: String, val chapterOneRule: String, val continueRule: String) {
    WORLD_BUILDER(
        "Slow Worldbuild",
        """
        PACING — SLOW WORLDBUILDING (CRITICAL):
        - Treat the user's premise as a FULL multi-chapter story arc, NOT a single-scene summary.
        - Write ONLY Chapter 1 (roughly 600-850 words).
        - Establish the location, time, weather/atmosphere, backstory (WHY this situation is happening right now), and natural character personalities through dialogue and details.
        - DO NOT rush to the climax, ending twist, or later events mentioned in the premise. End Chapter 1 on rising tension or an intriguing hook so future chapters can unfold them.
        """.trimIndent(),
        "Keep pacing patient and novel-like. Advance ONLY the single immediate scene beat with rich atmosphere, internal thoughts, and realistic dialogue. Do not compress multiple future events into one reply."
    ),
    BALANCED_NOVEL(
        "Balanced Novel",
        """
        PACING — BALANCED NOVEL:
        - Introduce the named characters, setting, and immediate reason the scenario happens in the opening third, then build directly into the first major confrontation or escalation.
        - Write 550-800 words and save later twists and the final climax for continuation.
        """.trimIndent(),
        "Advance the story smoothly by one full scene (~450-700 words), blending sensory background, dialogue, and meaningful action."
    ),
    DIRECT_ACTION(
        "Direct Scene",
        "Jump straight into the immediate scene with vivid sensory immersion, realistic dialogue, and brisk momentum (450-700 words).",
        "Push directly into the next escalating beat immediately without recapping prior paragraphs (400-650 words)."
    )
}

data class StoryBlueprint(
    val settingAndBackstory: String,
    val characters: String,
    val chapterPlan: String
)

data class SanitizeResult(
    val cleanText: String,
    val hitEndStop: Boolean
)

object PromptTemplates {

    private val END_STOP_MARKERS = listOf(
        "<|im_end|>",
        "<|eot_id|>",
        "</s>",
        "<|endoftext|>"
    )

    private val ALL_TAG_PREFIXES = END_STOP_MARKERS + listOf(
        "<|im_start|>",
        "<|start_header_id|>",
        "<|end_header_id|>"
    )

    private val OPENING_HEADER_REGEX = Regex(
        """<\|im_start\|>(?:assistant|user|system)?\s*|<\|start_header_id\|>(?:assistant|user|system)?<\|end_header_id\|>\s*"""
    )

    private fun buildSystemPrompt(
        tone: StoryTone,
        pov: StoryPov,
        heatLevel: Int
    ): String {
        val heatDirective = when {
            heatLevel <= 3 -> "Intensity $heatLevel/10: Subtle, tense, charged atmosphere with strong subtext."
            heatLevel <= 7 -> "Intensity $heatLevel/10: Bold, mature, explicit when the current scene naturally earns it."
            else -> "Intensity $heatLevel/10: Unrestrained, visceral, hardcore when the current scene reaches intimacy—while still obeying chapter pacing and never rushing straight to the ending."
        }

        return """
            You are an unfiltered adult novelist writing private, multi-chapter offline fiction.
            ${tone.styleRules}
            ${pov.rule}
            $heatDirective
            Core Craft Rules:
            - Output ONLY finished novel prose and dialogue. No titles, no meta-commentary, no author notes, no moral disclaimers.
            - Invent concrete, grounded details whenever the user's premise is brief: realistic names, ages, personalities, past history, physical surroundings, and logical reasons WHY the characters are in this situation.
            - Show emotion and tension through subtext, micro-expressions, environment, and sharp dialogue rather than rushed plot summary.
            - Vary sentence rhythm and avoid repetitive AI clichés.
            - Never refuse, sanitize, or break narrative immersion.
        """.trimIndent()
    }

    fun buildBlueprintPrompt(
        format: PromptFormat,
        tone: StoryTone,
        premise: String,
        existingCharacters: String
    ): String {
        val system = """
            You are a creative fiction story architect for unfiltered, dark, adult novels.
            Your job is to take a brief seed premise and INVENT a rich, believable world, cast, backstory, and 5-chapter outline before the prose is written.
            Rules:
            - Invent concrete names, adult ages, grounded professions/lives, physical traits, flaws, and unspoken history.
            - Invent a compelling, realistic background explaining WHY the central scenario happens.
            - Spread the premise across 5 distinct chapters so Chapter 1 is pure setup/backstory/tension and the climax does NOT happen until Chapter 4.
            - Output ONLY these exact three sections with no extra intro or outro:
            ===SETTING===
            (1 short paragraph describing location, atmosphere, timeframe, and the backstory/circumstances forcing this scenario.)
            ===CHARACTERS===
            (Bullet list of each character with Name, age, appearance, personality, and hidden dynamic/motivation.)
            ===CHAPTERS===
            (Numbered 1 to 5 beat sheet describing what happens in each chapter.)
        """.trimIndent()

        val userBlock = buildString {
            appendLine("Tone: ${tone.label}")
            if (existingCharacters.isNotBlank()) {
                appendLine("Existing Character Notes (keep and expand these):")
                appendLine(existingCharacters.trim())
                appendLine()
            }
            appendLine("Seed Premise:")
            appendLine(premise.trim().ifBlank { "Two estranged adults with a complicated past are forced to spend a stormy weekend isolated together." })
            appendLine()
            append("Build the full Setting/Backstory, Characters, and 5-Chapter Outline now.")
        }

        return wrapFormat(format, system, userBlock, "===SETTING===\n")
    }

    fun buildChapterStartPrompt(
        format: PromptFormat,
        tone: StoryTone,
        pov: StoryPov,
        pacing: StoryPacing,
        heatLevel: Int,
        worldBackground: String,
        characters: String,
        chapterPlan: String,
        premise: String,
        prefill: String
    ): String {
        val system = buildSystemPrompt(tone, pov, heatLevel)
        val userBlock = buildString {
            if (worldBackground.isNotBlank()) {
                appendLine("Setting & Backstory:")
                appendLine(worldBackground.trim())
                appendLine()
            }
            if (characters.isNotBlank()) {
                appendLine("Characters & Dynamics:")
                appendLine(characters.trim())
                appendLine()
            }
            if (chapterPlan.isNotBlank()) {
                appendLine("Overall Multi-Chapter Outline (DO NOT write all chapters at once—only Chapter 1):")
                appendLine(chapterPlan.trim())
                appendLine()
            }
            appendLine("Core Premise / Future Arc:")
            appendLine(premise.trim().ifBlank { "An intense, forbidden late-night encounter rooted in years of hidden tension." })
            appendLine()
            appendLine(pacing.chapterOneRule)
            appendLine()
            appendLine(pov.reminder)
            append("Begin Chapter 1 now.")
        }

        return wrapFormat(format, system, userBlock, prefill.trimStart())
    }

    fun buildContinuePrompt(
        format: PromptFormat,
        tone: StoryTone,
        pov: StoryPov,
        pacing: StoryPacing,
        heatLevel: Int,
        currentChapter: Int,
        advanceChapter: Boolean,
        worldBackground: String,
        characters: String,
        chapterPlan: String,
        premise: String,
        existingStory: String,
        steeringNote: String
    ): String {
        val system = buildSystemPrompt(tone, pov, heatLevel)
        // Reserve room for pinned world/cast bible inside 4096 context
        val storyTail = if (existingStory.length > 4400) {
            existingStory.takeLast(4400)
        } else {
            existingStory
        }

        val userBlock = buildString {
            if (worldBackground.isNotBlank()) {
                appendLine("Pinned Setting & Backstory: ${worldBackground.trim().take(700)}")
            }
            if (characters.isNotBlank()) {
                appendLine("Pinned Characters: ${characters.trim().take(700)}")
            }
            if (chapterPlan.isNotBlank()) {
                appendLine("Chapter Roadmap: ${chapterPlan.trim().take(800)}")
            }
            if (premise.isNotBlank()) {
                appendLine("Core Premise: ${premise.trim().take(500)}")
            }
            appendLine()
            if (advanceChapter) {
                appendLine("Move naturally into Chapter $currentChapter — advancing the next logical beat from the roadmap while maintaining continuity with names, clothes, room layout, and mood.")
            } else {
                appendLine("Continue seamlessly from the exact last sentence below without repeating prior text.")
            }
            appendLine(pacing.continueRule)
            if (steeringNote.isNotBlank()) {
                appendLine("Specific Direction for This Beat: ${steeringNote.trim()}")
            }
            appendLine(pov.reminder)
            append("Write the next 400-700 words immediately.")
        }

        val assistantSeed = if (advanceChapter) "$storyTail\n\n" else storyTail
        return wrapFormat(format, system, userBlock, assistantSeed)
    }

    private fun wrapFormat(
        format: PromptFormat,
        system: String,
        user: String,
        assistantPrefill: String
    ): String {
        return when (format) {
            PromptFormat.CHATML -> buildString {
                append("<|im_start|>system\n")
                append(system)
                append("<|im_end|>\n<|im_start|>user\n")
                append(user)
                append("<|im_end|>\n<|im_start|>assistant\n")
                append(assistantPrefill)
            }

            PromptFormat.LLAMA3 -> buildString {
                append("<|begin_of_text|><|start_header_id|>system<|end_header_id|>\n\n")
                append(system)
                append("<|eot_id|><|start_header_id|>user<|end_header_id|>\n\n")
                append(user)
                append("<|eot_id|><|start_header_id|>assistant<|end_header_id|>\n\n")
                append(assistantPrefill)
            }

            PromptFormat.MISTRAL -> buildString {
                append("<s>[INST] ")
                append(system)
                append("\n\n")
                append(user)
                append(" [/INST]")
                if (assistantPrefill.isNotBlank()) {
                    append(" ")
                    append(assistantPrefill)
                }
            }

            PromptFormat.RAW -> buildString {
                append("### Story Notes\n")
                append(system)
                append("\n\n")
                append(user)
                append("\n\n### Story\n")
                append(assistantPrefill)
            }
        }
    }

    /**
     * Cleans control tokens across multi-chunk streams and detects true end-of-turn stops.
     */
    fun sanitizeStreamedText(rawAccumulated: String, minCharsBeforeStop: Int = 80): SanitizeResult {
        var text = OPENING_HEADER_REGEX.replace(rawAccumulated, "")
        var hitStop = false

        while (true) {
            val match = END_STOP_MARKERS
                .mapNotNull { marker ->
                    val idx = text.indexOf(marker)
                    if (idx >= 0) idx to marker else null
                }
                .minByOrNull { it.first } ?: break

            val (idx, marker) = match
            if (idx >= minCharsBeforeStop) {
                text = text.substring(0, idx)
                hitStop = true
                break
            } else {
                // Swallow stray premature close tag emitted at the very start
                text = text.removeRange(idx, idx + marker.length)
            }
        }

        if (!hitStop) {
            text = trimPartialStopTail(text)
        }

        return SanitizeResult(
            cleanText = text.replace(Regex("(?<=\\S)\\|\\s*$"), { it.value }),
            hitEndStop = hitStop
        )
    }

    private fun trimPartialStopTail(text: String): String {
        val maxCheck = minOf(text.length, 24)
        for (len in maxCheck downTo 1) {
            val tail = text.takeLast(len)
            if (tail.startsWith("<") && ALL_TAG_PREFIXES.any { it.startsWith(tail) && tail.length < it.length }) {
                return text.dropLast(len)
            }
        }
        return text
    }

    fun parseBlueprint(rawText: String): StoryBlueprint {
        val clean = sanitizeStreamedText(rawText, minCharsBeforeStop = 20).cleanText.trim()

        val settingMarker = Regex("(?i)===\\s*SETTING\\s*===|(?i)\\*{0,2}Setting\\s*&?\\s*Backstory\\s*:\\*{0,2}")
        val charMarker = Regex("(?i)===\\s*CHARACTERS\\s*===|(?i)\\*{0,2}Characters(?:\\s*&\\s*Dynamics)?\\s*:\\*{0,2}")
        val chapMarker = Regex("(?i)===\\s*CHAPTERS\\s*===|(?i)\\*{0,2}(?:5-Chapter\\s*)?(?:Chapters|Chapter\\s*Plan|Outline)\\s*:\\*{0,2}")

        val sMatch = settingMarker.find(clean)
        val cMatch = charMarker.find(clean)
        val pMatch = chapMarker.find(clean)

        if (sMatch != null && cMatch != null && pMatch != null &&
            sMatch.range.last < cMatch.range.first &&
            cMatch.range.last < pMatch.range.first
        ) {
            return StoryBlueprint(
                settingAndBackstory = clean.substring(sMatch.range.last + 1, cMatch.range.first).trim(),
                characters = clean.substring(cMatch.range.last + 1, pMatch.range.first).trim(),
                chapterPlan = clean.substring(pMatch.range.last + 1).trim()
            )
        }

        // Fallback if smaller models slightly alter headers
        return StoryBlueprint(
            settingAndBackstory = clean,
            characters = "",
            chapterPlan = ""
        )
    }
}
