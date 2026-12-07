package com.toxon.dashboard.ui

import com.toxon.dashboard.state.MapStyleOption
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Test

class MapStyleThemeAdapterTest {

    private val sampleLibertyStyle = """
        {
          "version": 8,
          "layers": [
            {"id": "background", "type": "background", "paint": {"background-color": "#f8f4f0"}},
            {"id": "natural_earth", "type": "raster", "paint": {"raster-opacity": 1.0}},
            {"id": "water", "type": "fill", "paint": {"fill-color": "#a0c8f0"}},
            {"id": "building", "type": "fill", "paint": {"fill-color": "hsl(35,8%,85%)", "fill-outline-color": "hsl(35,6%,79%)"}},
            {"id": "building-3d", "type": "fill-extrusion", "paint": {"fill-extrusion-color": "hsl(35,8%,85%)", "fill-extrusion-opacity": 0.8}},
            {"id": "road_minor", "type": "line", "paint": {"line-color": "#ffffff", "line-width": 4}},
            {"id": "road_motorway", "type": "line", "paint": {"line-color": "#fc8", "line-width": 8}},
            {"id": "road_area_pattern", "type": "fill", "paint": {"fill-pattern": "pedestrian_polygon"}},
            {"id": "highway-name-minor", "type": "symbol", "paint": {"text-color": "#666", "text-halo-width": 1}}
          ]
        }
    """.trimIndent()

    @Test
    fun usesFullVectorTemplateForAllThemes() {
        assertEquals(MapStyleOption.LIBERTY.styleUri, MapStyleThemeAdapter.resolveStyleFetchUri(MapStyleOption.DARK))
        assertEquals(MapStyleOption.LIBERTY.styleUri, MapStyleThemeAdapter.resolveStyleFetchUri(MapStyleOption.FIORD))
        assertEquals(MapStyleOption.LIBERTY.styleUri, MapStyleThemeAdapter.resolveStyleFetchUri(MapStyleOption.LIBERTY))
    }

    @Test
    fun leavesLibertyUnchanged() {
        assertEquals(sampleLibertyStyle, MapStyleThemeAdapter.adaptStyleJsonForTheme(sampleLibertyStyle, MapStyleOption.LIBERTY))
    }

    @Test
    fun restylesDarkAndFiordWithHighContrastLayers() {
        val darkJson = MapStyleThemeAdapter.adaptStyleJsonForTheme(sampleLibertyStyle, MapStyleOption.DARK)
        val darkRoot = Json.parseToJsonElement(darkJson).jsonObject
        val darkLayers = darkRoot["layers"]!!.jsonArray.associateBy {
            it.jsonObject["id"]!!.jsonPrimitive.content
        }

        assertEquals("#0B1220", darkLayers["background"]!!.jsonObject["paint"]!!.jsonObject["background-color"]!!.jsonPrimitive.content)
        assertEquals("#304463", darkLayers["road_minor"]!!.jsonObject["paint"]!!.jsonObject["line-color"]!!.jsonPrimitive.content)
        assertEquals("#E5892A", darkLayers["road_motorway"]!!.jsonObject["paint"]!!.jsonObject["line-color"]!!.jsonPrimitive.content)
        assertEquals("#19263E", darkLayers["building"]!!.jsonObject["paint"]!!.jsonObject["fill-color"]!!.jsonPrimitive.content)
        assertEquals("#0B1220", darkLayers["highway-name-minor"]!!.jsonObject["paint"]!!.jsonObject["text-halo-color"]!!.jsonPrimitive.content)
        assertFalse(darkLayers["road_area_pattern"]!!.jsonObject["paint"]!!.jsonObject.containsKey("fill-pattern"))
        assertTrue(darkLayers["natural_earth"]!!.jsonObject["paint"]!!.jsonObject["raster-opacity"]!!.jsonPrimitive.content.toDouble() == 0.0)

        val fiordJson = MapStyleThemeAdapter.adaptStyleJsonForTheme(sampleLibertyStyle, MapStyleOption.FIORD)
        val fiordRoot = Json.parseToJsonElement(fiordJson).jsonObject
        val fiordLayers = fiordRoot["layers"]!!.jsonArray.associateBy {
            it.jsonObject["id"]!!.jsonPrimitive.content
        }
        assertEquals("#12213D", fiordLayers["background"]!!.jsonObject["paint"]!!.jsonObject["background-color"]!!.jsonPrimitive.content)
        assertEquals("#38BDF8", fiordLayers["road_motorway"]!!.jsonObject["paint"]!!.jsonObject["line-color"]!!.jsonPrimitive.content)
        assertEquals("#3A5887", fiordLayers["road_minor"]!!.jsonObject["paint"]!!.jsonObject["line-color"]!!.jsonPrimitive.content)
    }
}
