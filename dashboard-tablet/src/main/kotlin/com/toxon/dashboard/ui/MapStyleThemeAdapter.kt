package com.toxon.dashboard.ui

import com.toxon.dashboard.state.MapStyleOption
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive

/**
 * Adapts OpenFreeMap's full vector style (`liberty`, 111 layers including 3D buildings, detailed
 * street hierarchy, POIs, and labels) into high-contrast automotive night themes.
 *
 * Upstream `styles/dark` and `styles/fiord` omit several detail layers and paint roads/buildings in
 * near-background shades (`#0a0a0a`–`#181818`), which become nearly invisible inside a dark HUD.
 */
internal object MapStyleThemeAdapter {

    private data class MapPalette(
        val background: String,
        val residential: String,
        val park: String,
        val parkOutline: String,
        val landOther: String,
        val aerowayFill: String,
        val water: String,
        val buildingFill: String,
        val buildingOutline: String,
        val building3d: String,
        val roadCasing: String,
        val motorway: String,
        val trunkPrimary: String,
        val secondaryTertiary: String,
        val minorRoad: String,
        val serviceTrack: String,
        val pathPedestrian: String,
        val tunnelMotorway: String,
        val tunnelMajor: String,
        val tunnelMinor: String,
        val rail: String,
        val railHatch: String,
        val boundary: String,
        val textPrimary: String,
        val textRoad: String,
        val textWater: String,
        val textPoi: String,
        val textHalo: String,
    )

    private val darkPalette = MapPalette(
        background = "#0B1220",
        residential = "#0F192E",
        park = "#102825",
        parkOutline = "#1E4D45",
        landOther = "#131F35",
        aerowayFill = "#17243B",
        water = "#0D2B4E",
        buildingFill = "#19263E",
        buildingOutline = "#2D4166",
        building3d = "#1E2E4A",
        roadCasing = "#070C17",
        motorway = "#E5892A",
        trunkPrimary = "#5A7CA8",
        secondaryTertiary = "#415A80",
        minorRoad = "#304463",
        serviceTrack = "#25354F",
        pathPedestrian = "#354766",
        tunnelMotorway = "#9C5B1A",
        tunnelMajor = "#354B6E",
        tunnelMinor = "#23324B",
        rail = "#475569",
        railHatch = "#1E293B",
        boundary = "#475569",
        textPrimary = "#F1F5F9",
        textRoad = "#CBD5E1",
        textWater = "#60A5FA",
        textPoi = "#94A3B8",
        textHalo = "#0B1220",
    )

    private val fiordPalette = MapPalette(
        background = "#12213D",
        residential = "#16294C",
        park = "#15384B",
        parkOutline = "#265E75",
        landOther = "#1A2E54",
        aerowayFill = "#1D345E",
        water = "#0A3E75",
        buildingFill = "#213A66",
        buildingOutline = "#395D99",
        building3d = "#274475",
        roadCasing = "#0B162B",
        motorway = "#38BDF8",
        trunkPrimary = "#60A5FA",
        secondaryTertiary = "#4C73AD",
        minorRoad = "#3A5887",
        serviceTrack = "#2D466E",
        pathPedestrian = "#3D5B8A",
        tunnelMotorway = "#1E78A8",
        tunnelMajor = "#365687",
        tunnelMinor = "#263E66",
        rail = "#64748B",
        railHatch = "#1E3A5F",
        boundary = "#6082B3",
        textPrimary = "#F8FAFC",
        textRoad = "#E0F2FE",
        textWater = "#7DD3FC",
        textPoi = "#BAE6FD",
        textHalo = "#12213D",
    )

    fun resolveStyleFetchUri(option: MapStyleOption): String =
        when (option) {
            MapStyleOption.DARK,
            MapStyleOption.FIORD,
            MapStyleOption.LIBERTY,
            -> MapStyleOption.LIBERTY.styleUri
        }

    fun adaptStyleJsonForTheme(rawStyleJson: String, option: MapStyleOption): String {
        val palette = when (option) {
            MapStyleOption.LIBERTY -> return rawStyleJson
            MapStyleOption.DARK -> darkPalette
            MapStyleOption.FIORD -> fiordPalette
        }

        val root = runCatching { Json.parseToJsonElement(rawStyleJson).jsonObject }.getOrNull()
            ?: return rawStyleJson
        val layers = root["layers"] as? JsonArray ?: return rawStyleJson

        val transformedLayers = JsonArray(
            layers.map { element ->
                val layerObj = element as? JsonObject ?: return@map element
                restyleLayer(layerObj, palette)
            },
        )

        return buildJsonObject {
            root.forEach { (key, value) ->
                if (key == "layers") {
                    put("layers", transformedLayers)
                } else {
                    put(key, value)
                }
            }
        }.toString()
    }

    private fun restyleLayer(layer: JsonObject, p: MapPalette): JsonObject {
        val id = layer["id"]?.jsonPrimitive?.content.orEmpty()
        val type = layer["type"]?.jsonPrimitive?.content.orEmpty()
        val paint = (layer["paint"] as? JsonObject)?.toMutableMap() ?: mutableMapOf()

        when (type) {
            "background" -> {
                paint["background-color"] = JsonPrimitive(p.background)
            }

            "raster" -> {
                if (id == "natural_earth") {
                    paint["raster-opacity"] = JsonPrimitive(0.0)
                }
            }

            "fill" -> restyleFillLayer(id, paint, p)
            "fill-extrusion" -> {
                if (id == "building-3d") {
                    paint["fill-extrusion-color"] = JsonPrimitive(p.building3d)
                    paint["fill-extrusion-opacity"] = JsonPrimitive(0.85)
                }
            }

            "line" -> restyleLineLayer(id, paint, p)
            "symbol" -> restyleSymbolLayer(id, paint, p)
        }

        return buildJsonObject {
            layer.forEach { (key, value) ->
                if (key == "paint") {
                    put("paint", JsonObject(paint))
                } else {
                    put(key, value)
                }
            }
            if (!layer.containsKey("paint") && paint.isNotEmpty()) {
                put("paint", JsonObject(paint))
            }
        }
    }

    private fun restyleFillLayer(
        id: String,
        paint: MutableMap<String, JsonElement>,
        p: MapPalette,
    ) {
        when {
            id == "water" -> paint["fill-color"] = JsonPrimitive(p.water)
            id == "building" -> {
                paint["fill-color"] = JsonPrimitive(p.buildingFill)
                paint["fill-outline-color"] = JsonPrimitive(p.buildingOutline)
            }
            id == "landuse_residential" -> paint["fill-color"] = JsonPrimitive(p.residential)
            id == "park" || id.startsWith("landcover_wood") || id == "landcover_grass" || id == "landuse_pitch" -> {
                paint["fill-color"] = JsonPrimitive(p.park)
                if (paint.containsKey("fill-outline-color")) {
                    paint["fill-outline-color"] = JsonPrimitive(p.parkOutline)
                }
            }
            id == "aeroway_fill" -> paint["fill-color"] = JsonPrimitive(p.aerowayFill)
            id == "road_area_pattern" -> {
                paint.remove("fill-pattern")
                paint["fill-color"] = JsonPrimitive(p.residential)
                paint["fill-opacity"] = JsonPrimitive(0.45)
            }
            id == "landcover_wetland" -> {
                paint["fill-opacity"] = JsonPrimitive(0.18)
            }
            id.startsWith("landuse_") || id.startsWith("landcover_") -> {
                paint["fill-color"] = JsonPrimitive(p.landOther)
            }
        }
    }

    private fun restyleLineLayer(
        id: String,
        paint: MutableMap<String, JsonElement>,
        p: MapPalette,
    ) {
        when {
            id == "park_outline" -> paint["line-color"] = JsonPrimitive(p.parkOutline)
            id.startsWith("waterway") -> paint["line-color"] = JsonPrimitive(p.water)
            id.startsWith("boundary") -> paint["line-color"] = JsonPrimitive(p.boundary)
            id.startsWith("aeroway_") -> paint["line-color"] = JsonPrimitive(p.secondaryTertiary)
            id.endsWith("_casing") -> paint["line-color"] = JsonPrimitive(p.roadCasing)
            id.endsWith("_hatching") -> paint["line-color"] = JsonPrimitive(p.railHatch)
            id.contains("rail") -> paint["line-color"] = JsonPrimitive(p.rail)
            id.startsWith("tunnel_") -> {
                val color = when {
                    id.contains("motorway") -> p.tunnelMotorway
                    id.contains("trunk_primary") || id.contains("secondary_tertiary") -> p.tunnelMajor
                    else -> p.tunnelMinor
                }
                paint["line-color"] = JsonPrimitive(color)
            }
            id.contains("motorway_link") || id.contains("trunk_primary") -> {
                paint["line-color"] = JsonPrimitive(p.trunkPrimary)
            }
            id.contains("motorway") -> paint["line-color"] = JsonPrimitive(p.motorway)
            id.contains("secondary_tertiary") || id.contains("link") -> {
                paint["line-color"] = JsonPrimitive(p.secondaryTertiary)
            }
            id.contains("minor") || id.contains("street") -> {
                paint["line-color"] = JsonPrimitive(p.minorRoad)
            }
            id.contains("service_track") -> paint["line-color"] = JsonPrimitive(p.serviceTrack)
            id.contains("path_pedestrian") -> paint["line-color"] = JsonPrimitive(p.pathPedestrian)
        }
    }

    private fun restyleSymbolLayer(
        id: String,
        paint: MutableMap<String, JsonElement>,
        p: MapPalette,
    ) {
        if (id.startsWith("road_one_way") || id.contains("shield")) {
            return
        }
        val textColor = when {
            id.startsWith("water") -> p.textWater
            id.startsWith("poi") -> p.textPoi
            id.startsWith("highway-name") -> p.textRoad
            else -> p.textPrimary
        }
        paint["text-color"] = JsonPrimitive(textColor)
        paint["text-halo-color"] = JsonPrimitive(p.textHalo)
        paint["text-halo-width"] = JsonPrimitive(1.5)
    }
}
