package com.flappedear.betterdriver.timing.venue.map

import com.flappedear.betterdriver.timing.geo.GeoPoint
import com.flappedear.betterdriver.timing.geo.LocalFrame
import com.flappedear.betterdriver.timing.geo.Xy
import kotlin.math.ceil
import kotlin.math.floor

// The venue map from an aerial image (FBBD-515, Confluence "Model line"): the image of a place as
// a grid in the venue's own metres (VenueRaster), where to ask for it (orthoTiles: Poland's
// orthophoto of the national geodetic service, GUGiK), and the track's edges read from it along a
// line that was driven (venueFromTrace). Fetching and decoding an image is the platform's; all
// the reading is here, the same on both.

/**
 * An aerial image in a venue's metres: [width] by [height] pixels, each [metersPerPixel] square,
 * colours as 0xRRGGBB in [rgb] row by row from the north-west corner, whose place is [westMeters]
 * east and [northMeters] north of the venue's origin.
 */
class VenueRaster(
    val width: Int,
    val height: Int,
    val rgb: IntArray,
    val westMeters: Double,
    val northMeters: Double,
    val metersPerPixel: Double,
) {
    init {
        require(width > 0 && height > 0 && rgb.size == width * height) { "a raster has one colour per pixel" }
        require(metersPerPixel > 0.0) { "a pixel has a size" }
    }

    /** The colour at [x] m east and [y] m north of the origin; null outside the image. */
    fun at(x: Double, y: Double): Int? {
        val col = floor((x - westMeters) / metersPerPixel).toInt()
        val row = floor((northMeters - y) / metersPerPixel).toInt()
        return if (col in 0 until width && row in 0 until height) rgb[row * width + col] else null
    }
}

/**
 * One image to ask a map service for: [url], [widthPx] by [heightPx], covering [west]..[east] and
 * [south]..[north] in degrees; [col] and [row] say where it lies among its neighbours, from the
 * north-west.
 */
@Suppress("LongParameterList") // A tile's address and its place.
class OrthoTile(
    val url: String,
    val col: Int,
    val row: Int,
    val widthPx: Int,
    val heightPx: Int,
    val west: Double,
    val south: Double,
    val east: Double,
    val north: Double,
)

/** The orthophoto of Poland of the national geodetic service (GUGiK), as a WMS: free to use, no key. */
const val GugikOrthoWms = "https://mapy.geoportal.gov.pl/wss/service/PZGIK/ORTO/WMS/StandardResolution"

/** The service's name in a venue's sources. */
const val GugikProvider = "GUGiK orthophoto (WMS StandardResolution)"

/**
 * The images that cover the square of [halfSizeMeters] around [origin] at [metersPerPixel], none
 * larger than [tilePx] a side: WMS 1.3.0 GetMap requests in EPSG:4326, whose bounding box is
 * written south, west, north, east. Row by row from the north-west.
 */
fun orthoTiles(
    origin: GeoPoint,
    halfSizeMeters: Double,
    metersPerPixel: Double = DefaultOrthoMetersPerPixel,
    tilePx: Int = DefaultTilePx,
    service: String = GugikOrthoWms,
): List<OrthoTile> {
    require(halfSizeMeters > 0.0 && metersPerPixel > 0.0 && tilePx > 0) { "a map has a size" }
    val frame = LocalFrame(origin)
    val side = ceil(2 * halfSizeMeters / metersPerPixel).toInt()
    val count = ceil(side.toDouble() / tilePx).toInt()
    return (0 until count).flatMap { row ->
        (0 until count).map { col ->
            val w = minOf(tilePx, side - col * tilePx)
            val h = minOf(tilePx, side - row * tilePx)
            val west = -halfSizeMeters + col * tilePx * metersPerPixel
            val north = halfSizeMeters - row * tilePx * metersPerPixel
            val nw = frame.toGeo(Xy(west, north))
            val se = frame.toGeo(Xy(west + w * metersPerPixel, north - h * metersPerPixel))
            val url = "$service?SERVICE=WMS&VERSION=1.3.0&REQUEST=GetMap&LAYERS=Raster&STYLES=&CRS=EPSG:4326" +
                "&BBOX=${se.lat},${nw.lon},${nw.lat},${se.lon}&WIDTH=$w&HEIGHT=$h&FORMAT=image/jpeg"
            OrthoTile(url, col, row, w, h, nw.lon, se.lat, se.lon, nw.lat)
        }
    }
}

/**
 * The images of [tiles] (each [OrthoTile] with its decoded colours, 0xRRGGBB row by row) as one
 * raster around the origin they were asked for; null when one is missing or of another size. Over
 * a venue's couple of kilometres a degree is as good as straight, so the tiles are laid side by
 * side as they were cut.
 */
fun mosaic(tiles: List<Pair<OrthoTile, IntArray>>, halfSizeMeters: Double, metersPerPixel: Double): VenueRaster? {
    val cols = (tiles.maxOfOrNull { it.first.col } ?: -1) + 1
    val rows = (tiles.maxOfOrNull { it.first.row } ?: -1) + 1
    val byPlace = tiles.associateBy { it.first.col to it.first.row }
    val whole = byPlace.size == cols * rows && tiles.all { it.second.size == it.first.widthPx * it.first.heightPx }
    if (!whole || tiles.isEmpty()) return null
    val widths = (0 until cols).map { byPlace.getValue(it to 0).first.widthPx }
    val heights = (0 until rows).map { byPlace.getValue(0 to it).first.heightPx }
    val width = widths.sum()
    val out = IntArray(width * heights.sum())
    var top = 0
    for (row in 0 until rows) {
        var left = 0
        for (col in 0 until cols) {
            val (tile, pixels) = byPlace.getValue(col to row)
            for (y in 0 until tile.heightPx) {
                pixels.copyInto(out, (top + y) * width + left, y * tile.widthPx, (y + 1) * tile.widthPx)
            }
            left += widths[col]
        }
        top += heights[row]
    }
    return VenueRaster(width, heights.sum(), out, -halfSizeMeters, halfSizeMeters, metersPerPixel)
}

/** A quarter of a metre a pixel: the standard orthophoto's own, and a track's edge to within a tyre's width. */
const val DefaultOrthoMetersPerPixel = 0.25

/** Images of 2048 pixels a side: half a kilometre each, well inside what the service gives at once. */
const val DefaultTilePx = 2048
