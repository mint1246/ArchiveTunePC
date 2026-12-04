package moe.rukamori.archivetune.desktop.platform

import kotlin.test.Test
import kotlin.test.assertEquals
import org.json.JSONObject

class DesktopModelRuntimeTest {
    @Test
    fun `new manifest keeps legacy stem root and exposes chord bundle`() {
        val root =
            JSONObject(
                java.nio.file.Files.readString(
                    java.nio.file.Path.of("..", "models", "manifest.json").toAbsolutePath().normalize(),
                ),
            )
        val stems = validateDesktopModelManifest(parseDesktopModelManifest(root, DesktopModels.STEMS), DesktopModels.STEMS)
        val chords = validateDesktopModelManifest(parseDesktopModelManifest(root, DesktopModels.CHORDS), DesktopModels.CHORDS)
        val lyricsExtractor = validateDesktopModelManifest(parseDesktopModelManifest(root, DesktopModels.LYRICS_EXTRACTOR), DesktopModels.LYRICS_EXTRACTOR)
        val linkScorer = validateDesktopModelManifest(parseDesktopModelManifest(root, DesktopModels.LINK_SCORER), DesktopModels.LINK_SCORER)
        val aligner = validateDesktopModelManifest(parseDesktopModelManifest(root, DesktopModels.ALIGNER_ZIPA), DesktopModels.ALIGNER_ZIPA)
        val renikud = validateDesktopModelManifest(parseDesktopModelManifest(root, DesktopModels.G2P_RENIKUD), DesktopModels.G2P_RENIKUD)

        assertEquals(DesktopModels.STEMS.file, stems.file)
        assertEquals(DesktopModels.CHORDS.file, chords.file)
        assertEquals(DesktopModels.CHORDS.assets.size, chords.assets.size)
        assertEquals(23_896L, chords.assets.getValue("cqtPlan").size)
        assertEquals(DesktopModels.LYRICS_EXTRACTOR.file, lyricsExtractor.file)
        assertEquals(DesktopModels.LINK_SCORER.file, linkScorer.file)
        assertEquals(DesktopModels.ALIGNER_ZIPA.file, aligner.file)
        assertEquals(DesktopModels.G2P_RENIKUD.file, renikud.file)
    }

    @Test
    fun `legacy one-model manifest still validates for stems`() {
        val root =
            JSONObject(
                """
                {
                  "version": "htdemucs-6s-1s-dml-v1",
                  "file": "htdemucs-6s-core-1s-dml.onnx",
                  "size": 110858418,
                  "sha256": "30ef61623d5d3a768f12dd87faadfdaaca26c5b8ef6a1c73f26b8c949b6e047c"
                }
                """.trimIndent(),
            )
        val entry = parseDesktopModelManifest(root, DesktopModels.STEMS)
        assertEquals(DesktopModels.STEMS.file, validateDesktopModelManifest(entry, DesktopModels.STEMS).file)
    }
}
