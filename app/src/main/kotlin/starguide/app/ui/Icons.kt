package starguide.app.ui

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.PathParser
import androidx.compose.ui.unit.dp

/** Собственные контурные иконки (24×24), чтобы не тянуть большой набор material-icons-extended. */
object AppIcons {
    private fun icon(name: String, vararg paths: String, filled: Set<Int> = emptySet()): ImageVector {
        val b = ImageVector.Builder(name, 24.dp, 24.dp, 24f, 24f)
        paths.forEachIndexed { i, d ->
            val nodes = PathParser().parsePathString(d).toNodes()
            if (i in filled) {
                b.addPath(nodes, fill = SolidColor(Color.Black))
            } else {
                b.addPath(nodes, stroke = SolidColor(Color.Black), strokeLineWidth = 1.8f, strokeLineCap = StrokeCap.Round, strokeLineJoin = StrokeJoin.Round)
            }
        }
        return b.build()
    }

    val Plan = icon("plan", "M4,6 h16 v14 h-16 z", "M4,10 h16", "M8,3 v4", "M16,3 v4", "M8,14 h2", "M14,14 h2", "M8,17 h2")
    val Atlas = icon("atlas", "M5,4 h11 a3,3 0 0 1 3,3 v13 h-11 a3,3 0 0 1 -3,-3 z", "M5,17 a3,3 0 0 1 3,-3 h11", "M12,6.5 l0.9,1.9 l2.1,0.3 l-1.5,1.5 l0.4,2.1 l-1.9,-1 l-1.9,1 l0.4,-2.1 l-1.5,-1.5 l2.1,-0.3 z")
    val Sky = icon("sky", "M12,4 a8,8 0 1 0 0.01,0 z", "M12,1 v3", "M12,20 v3", "M1,12 h3", "M20,12 h3", "M12,9 l0.8,2.2 l2.2,0.8 l-2.2,0.8 l-0.8,2.2 l-0.8,-2.2 l-2.2,-0.8 l2.2,-0.8 z", filled = setOf(5))
    val Capture = icon("capture", "M3,8 h4 l2,-3 h6 l2,3 h4 v11 h-18 z", "M12,10 a3.5,3.5 0 1 0 0.01,0 z")
    val Journal = icon("journal", "M6,3 h12 v18 h-12 z", "M9,3 v18", "M12,8 h4", "M12,12 h4")
    val Eye = icon("eye", "M2,12 c3,-6 17,-6 20,0 c-3,6 -17,6 -20,0 z", "M12,9.5 a2.5,2.5 0 1 0 0.01,0 z")
    val Settings = icon("settings", "M12,8.5 a3.5,3.5 0 1 0 0.01,0 z", "M12,2 v3", "M12,19 v3", "M2,12 h3", "M19,12 h3", "M4.9,4.9 l2.1,2.1", "M17,17 l2.1,2.1", "M4.9,19.1 l2.1,-2.1", "M17,7 l2.1,-2.1")
    val Pin = icon("pin", "M12,21 c-4,-5 -7,-8 -7,-11 a7,7 0 0 1 14,0 c0,3 -3,6 -7,11 z", "M12,7.5 a2.5,2.5 0 1 0 0.01,0 z")
    val Back = icon("back", "M15,5 l-7,7 l7,7")
    val Chevron = icon("chevron", "M9,5 l7,7 l-7,7")
    val Plus = icon("plus", "M12,5 v14", "M5,12 h14")
    val Share = icon("share", "M12,3 v12", "M7,8 l5,-5 l5,5", "M5,13 v7 h14 v-7")
    val Calendar = icon("calendar", "M4,6 h16 v14 h-16 z", "M4,10 h16", "M8,3 v4", "M16,3 v4", "M12,13 v4", "M10,15 h4")
    val Moon = icon("moon", "M20,14 a8,8 0 1 1 -10,-10 a6.5,6.5 0 0 0 10,10 z")
    val Layers = icon("layers", "M12,3 l9,5 l-9,5 l-9,-5 z", "M3,13 l9,5 l9,-5")
    val Stack = icon("stack", "M4,7 h12 v12 h-12 z", "M8,4 h12 v12", "M7,13 l3,-3 l3,3")
    val Solve = icon("solve", "M10,10 m-6,0 a6,6 0 1 0 12,0 a6,6 0 1 0 -12,0", "M14.5,14.5 l5.5,5.5", "M8,9 l1,1 M11,8 l0.01,0 M9,12 l0.01,0")
    val Trash = icon("trash", "M4,7 h16", "M9,7 v-3 h6 v3", "M6,7 l1,13 h10 l1,-13", "M10,11 v6", "M14,11 v6")
    val Edit = icon("edit", "M4,20 h4 l11,-11 l-4,-4 l-11,11 z", "M13,7 l4,4")
    val Close = icon("close", "M6,6 l12,12", "M18,6 l-12,12")
    val Target = icon("target", "M12,5 a7,7 0 1 0 0.01,0 z", "M12,9 a3,3 0 1 0 0.01,0 z", "M12,1 v4", "M12,19 v4", "M1,12 h4", "M19,12 h4")
    val Clock = icon("clock", "M12,3 a9,9 0 1 0 0.01,0 z", "M12,7 v5 l3,2")
    val Info = icon("info", "M12,3 a9,9 0 1 0 0.01,0 z", "M12,11 v6", "M12,7.5 v0.5")
    val Warning = icon("warning", "M12,3.5 l9.5,16.5 h-19 z", "M12,10 v4.5", "M12,17 v0.5")
    val More = icon("more", "M5,12 h0.01", "M12,12 h0.01", "M19,12 h0.01")
    val Refresh = icon("refresh", "M20,11 a8,8 0 1 0 -2.3,5.7", "M20,5 v6 h-6")
}
