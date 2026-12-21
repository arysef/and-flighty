package dev.airframe

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.PathFillType
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.path
import androidx.compose.ui.unit.dp

// A tower identifies airport conditions. The plane is reserved for My Flights.
internal val airportTower:ImageVector by lazy {
    ImageVector.Builder("Airport tower",24.dp,24.dp,24f,24f).apply {
        path(fill=SolidColor(Color.White),pathFillType=PathFillType.EvenOdd) {
            moveTo(10.95f,1.8f)
            curveTo(10.95f,.48f,13.05f,.48f,13.05f,1.8f)
            lineTo(13.05f,4.5f);lineTo(15.2f,4.5f);lineTo(15.2f,3f)
            curveTo(15.2f,2.06f,16.72f,2.06f,16.72f,3f)
            lineTo(16.72f,4.5f);lineTo(17.9f,4.5f)
            curveTo(18.8f,4.5f,18.85f,5.32f,18.85f,6.12f)
            lineTo(20.3f,6.12f)
            curveTo(21.55f,6.12f,21.7f,7.12f,21.15f,8.3f)
            lineTo(18.84f,14.4f)
            curveTo(18.42f,15.44f,17.8f,15.72f,16.52f,15.72f)
            lineTo(7.48f,15.72f)
            curveTo(6.2f,15.72f,5.58f,15.44f,5.16f,14.4f)
            lineTo(2.85f,8.3f)
            curveTo(2.3f,7.12f,2.45f,6.12f,3.7f,6.12f)
            lineTo(5.15f,6.12f)
            curveTo(5.15f,5.32f,5.2f,4.5f,6.1f,4.5f)
            lineTo(7.28f,4.5f);lineTo(7.28f,3f)
            curveTo(7.28f,2.06f,8.8f,2.06f,8.8f,3f)
            lineTo(8.8f,4.5f);lineTo(10.95f,4.5f);close()
            moveTo(5.17f,8.13f);lineTo(8.16f,8.13f);lineTo(8.98f,13.2f)
            lineTo(7.08f,13.2f);close()
            moveTo(10.22f,8.13f);lineTo(13.78f,8.13f);lineTo(13.24f,13.2f)
            lineTo(10.76f,13.2f);close()
            moveTo(15.84f,8.13f);lineTo(18.83f,8.13f);lineTo(16.92f,13.2f)
            lineTo(15.02f,13.2f);close()
            moveTo(9.18f,17.05f);lineTo(14.82f,17.05f);lineTo(15.4f,22.04f)
            curveTo(15.5f,22.7f,15.0f,23f,14.28f,23f);lineTo(9.72f,23f)
            curveTo(9f,23f,8.5f,22.7f,8.6f,22.04f);close()
        }
    }.build()
}
