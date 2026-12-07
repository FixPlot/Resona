package com.aidj.app

import org.junit.Assert.*
import org.junit.Test

class VisualizerCodecTest {

    @Test
    fun rvisRoundTripPreservesConfigAndCustomGlsl() {
        val preset = VisualizerPreset(
            id = "test_1",
            name = "Neon Pulse",
            category = VisualizerCategory.CUSTOM,
            builtInKey = "prism_lasers",
            customGlsl = "void mainImage(out vec4 fragColor, in vec2 fragCoord) { fragColor = vec4(1.0); }",
            isCustom = true
        )
        val cfg = VisualizerConfig(
            palette = VisualizerPalette.CYBER,
            sensitivity = 1.65f,
            speed = 1.25f,
            feedback = 0.88f,
            brightness = 1.15f,
            opacity = 0.78f
        )
        val json = VisualizerCodec.exportRvisJson(preset, cfg)
        val parsed = VisualizerCodec.parseImportedText(json, "ignored.rvis")
        assertNotNull(parsed)
        assertEquals("Neon Pulse", parsed!!.name)
        assertEquals("prism_lasers", parsed.builtInKey)
        assertEquals(VisualizerPalette.CYBER, parsed.savedPalette)
        assertEquals(1.65f, parsed.defaultSensitivity, 0.01f)
        assertTrue(parsed.customGlsl.contains("mainImage"))
    }

    @Test
    fun shadertoyGlslWrapsIntoGles300EntryPoint() {
        val raw = """
            void mainImage(out vec4 fragColor, in vec2 fragCoord) {
                vec2 uv = fragCoord / iResolution.xy;
                fragColor = vec4(uv, 0.5, 1.0);
            }
        """.trimIndent()
        val parsed = VisualizerCodec.parseImportedText(raw, "MyShader.glsl")
        assertNotNull(parsed)
        assertEquals("MyShader", parsed!!.name)
        val wrapped = VisualizerCodec.wrapCustomGlsl(parsed.customGlsl)
        assertTrue(wrapped.startsWith("#version 300 es"))
        assertTrue(wrapped.contains("void main()"))
        assertTrue(wrapped.contains("mainImage(_c, gl_FragCoord.xy)"))
    }

    @Test
    fun allBuiltInPresetsCompileSourceWithoutLegacyGles2Syntax() {
        assertTrue(VisualizerShaders.builtInPresets.size >= 10)
        for (p in VisualizerShaders.builtInPresets) {
            val src = VisualizerShaders.fragmentSourceFor(p)
            assertTrue("${p.id} missing #version 300 es", src.startsWith("#version 300 es"))
            assertTrue("${p.id} missing void main()", src.contains("void main()"))
            assertFalse("${p.id} uses legacy gl_FragColor", src.contains("gl_FragColor"))
            assertFalse("${p.id} uses legacy texture2D", src.contains("texture2D("))
        }
    }
}
