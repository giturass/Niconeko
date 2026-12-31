package io.ericlee.niconeko.ui.components

import androidx.compose.material3.Icon
import androidx.compose.material3.LocalContentColor
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.PathParser
import androidx.compose.ui.unit.dp

enum class NicoSymbol(private val path: String) {
    Home("M12,3 L2,11 L4,11 L4,21 L10,21 L10,15 L14,15 L14,21 L20,21 L20,11 L22,11 Z"),
    Back("M20,11 L7.8,11 L13.4,5.4 L12,4 L4,12 L12,20 L13.4,18.6 L7.8,13 L20,13 Z"),
    Ranking("M3,12 L8,12 L8,21 L3,21 Z M10,3 L15,3 L15,21 L10,21 Z M17,8 L22,8 L22,21 L17,21 Z"),
    Activity("M6,4 L18,4 Q21,4 21,7 L21,17 Q21,20 18,20 L6,20 Q3,20 3,17 L3,7 Q3,4 6,4 Z M6,6 L18,6 Q19,6 19,7 L19,17 Q19,18 18,18 L6,18 Q5,18 5,17 L5,7 Q5,6 6,6 Z M7,9 L17,9 L17,11 L7,11 Z M7,13.5 L14,13.5 L14,15.5 L7,15.5 Z"),
    Link("M10,7 L7,7 A5,5 0,0 0,7 17 L10,17 L10,15 L7,15 A3,3 0,0 1,7 9 L10,9 Z M14,7 L17,7 A5,5 0,0 1,17 17 L14,17 L14,15 L17,15 A3,3 0,0 0,17 9 L14,9 Z M8,11 L16,11 L16,13 L8,13 Z"),
    More("M5,10 A2,2 0,1 0,5 14 A2,2 0,1 0,5 10 M12,10 A2,2 0,1 0,12 14 A2,2 0,1 0,12 10 M19,10 A2,2 0,1 0,19 14 A2,2 0,1 0,19 10"),
    MoreVertical("M12,3 A2,2 0,1 0,12 7 A2,2 0,1 0,12 3 M12,10 A2,2 0,1 0,12 14 A2,2 0,1 0,12 10 M12,17 A2,2 0,1 0,12 21 A2,2 0,1 0,12 17"),
    Person("M12,2 A5,5 0,1 0,12 12 A5,5 0,1 0,12 2 M3,22 L3,19 Q3,14 12,14 Q21,14 21,19 L21,22 Z"),
    Bell("M12,2 A2,2 0,0 1,14 4 L14,4.3 Q19,5.4 19,11 L19,16 L21,18 L21,19 L3,19 L3,18 L5,16 L5,11 Q5,5.4 10,4.3 L10,4 A2,2 0,0 1,12 2 Z M10,20 L14,20 A2,2 0,0 1,10 20 Z"),
    Search("M10,2 A8,8 0,1 0,14.9 16.3 L20.6,22 L22,20.6 L16.3,14.9 A8,8 0,0 0,10 2 M10,4 A6,6 0,1 1,10 16 A6,6 0,1 1,10 4"),
    Library("M4,3 L4,21 L6,21 L6,3 Z M8,3 L8,21 L10,21 L10,3 Z M13,3 L11,3.5 L16,21 L18,20.5 Z M20,3 L20,21 L22,21 L22,3 Z"),
    Settings("M12,2 L14,2 L14.7,5 L17,6.3 L20,5.5 L22,9 L19.7,11 L19.7,13 L22,15 L20,18.5 L17,17.7 L14.7,19 L14,22 L10,22 L9.3,19 L7,17.7 L4,18.5 L2,15 L4.3,13 L4.3,11 L2,9 L4,5.5 L7,6.3 L9.3,5 L10,2 Z M12,8 A4,4 0,1 0,12 16 A4,4 0,1 0,12 8"),
    Play("M8,5 L19,12 L8,19 Z"),
    Bookmark("M6,2 L18,2 Q20,2 20,4 L20,22 L12,18 L4,22 L4,4 Q4,2 6,2 Z"),
    BookmarkOutline("M6,2 L18,2 Q20,2 20,4 L20,22 L12,18 L4,22 L4,4 Q4,2 6,2 M6,4 L6,18.8 L12,15.8 L18,18.8 L18,4 Z"),
    Arrow("M13,5 L11.6,6.4 L16.2,11 L3,11 L3,13 L16.2,13 L11.6,17.6 L13,19 L20,12 Z"),
    ChevronRight("M8.6,4.6 L7.2,6 L13.2,12 L7.2,18 L8.6,19.4 L16,12 Z"),
    Refresh("M17.7,6.3 A8,8 0,1 0,20 14 L18,14 A6,6 0,1 1,16.3 7.7 L13,11 L21,11 L21,3 Z"),
    Close("M6,4.6 L12,10.6 L18,4.6 L19.4,6 L13.4,12 L19.4,18 L18,19.4 L12,13.4 L6,19.4 L4.6,18 L10.6,12 L4.6,6 Z"),
    Delete("M9,3 L15,3 L16,5 L20,5 L20,7 L4,7 L4,5 L8,5 Z M6,8 L18,8 L17.2,19.2 Q17.1,21 15.3,21 L8.7,21 Q6.9,21 6.8,19.2 Z M8.1,10 L8.7,19 L15.3,19 L15.9,10 Z M10,11.5 L11.4,11.5 L11.4,17.5 L10,17.5 Z M12.6,11.5 L14,11.5 L14,17.5 L12.6,17.5 Z"),
    Tune("M3,6 L7,6 L7,3 L9,3 L9,11 L7,11 L7,8 L3,8 Z M11,6 L21,6 L21,8 L11,8 Z M3,16 L13,16 L13,18 L3,18 Z M15,13 L17,13 L17,16 L21,16 L21,18 L17,18 L17,21 L15,21 Z"),
    History("M12,3 A9,9 0,1 1,3.5 15 L5.5,15 A7,7 0,1 0,6 8 L9,11 L2,11 L2,4 L4.5,6.5 A9,9 0,0 1,12 3 M11,7 L13,7 L13,12 L17,14.4 L16,16 L11,13 Z"),
    WatchLater("M12,2 A10,10 0,1 0,12 22 A10,10 0,1 0,12 2 M12,4 A8,8 0,1 1,12 20 A8,8 0,1 1,12 4 M11,7 L13,7 L13,12.2 L16.8,14.5 L15.8,16.2 L11,13.3 Z"),
    Spark("M12,2 L14.7,9.3 L22,12 L14.7,14.7 L12,22 L9.3,14.7 L2,12 L9.3,9.3 Z"),
    Comment("M4,3 L20,3 Q22,3 22,5 L22,17 Q22,19 20,19 L8,19 L2,23 L2,5 Q2,3 4,3 M6,7 L6,9 L18,9 L18,7 Z M6,12 L6,14 L15,14 L15,12 Z"),
    Smile("M12,2 A10,10 0,1 0,12 22 A10,10 0,1 0,12 2 M12,4 A8,8 0,1 1,12 20 A8,8 0,1 1,12 4 M8.5,8.5 A1.5,1.5 0,1 0,8.5 11.5 A1.5,1.5 0,1 0,8.5 8.5 M15.5,8.5 A1.5,1.5 0,1 0,15.5 11.5 A1.5,1.5 0,1 0,15.5 8.5 M8,14 Q12,18 16,14 L15,13 Q12,16 9,13 Z"),
    Crown("M3,18 L2,7 L7.5,11.5 L12,5 L16.5,11.5 L22,7 L21,18 Z M4,20 L20,20 L20,22 L4,22 Z"),
    Tv("M8,1 L12,5 L16,1 L17.4,2.4 L14.8,5 L20,5 Q22,5 22,7 L22,20 Q22,22 20,22 L4,22 Q2,22 2,20 L2,7 Q2,5 4,5 L9.2,5 L6.6,2.4 Z M4,7 L4,20 L20,20 L20,7 Z M9,10 L16,13.5 L9,17 Z"),
    SwitchAccount("M7,7 L17,7 L14.4,4.4 L15.8,3 L20.8,8 L15.8,13 L14.4,11.6 L17,9 L7,9 Z M17,17 L7,17 L9.6,19.6 L8.2,21 L3.2,16 L8.2,11 L9.6,12.4 L7,15 L17,15 Z"),
    Login("M11,7 L9.6,8.4 L12.2,11 L2,11 L2,13 L12.2,13 L9.6,15.6 L11,17 L16,12 Z M19,19 L12,19 L12,21 L19,21 Q21,21 21,19 L21,5 Q21,3 19,3 L12,3 L12,5 L19,5 Z"),
    Logout("M17,7 L15.6,8.4 L18.2,11 L8,11 L8,13 L18.2,13 L15.6,15.6 L17,17 L22,12 Z M5,5 L12,5 L12,3 L5,3 Q3,3 3,5 L3,19 Q3,21 5,21 L12,21 L12,19 L5,19 Z");

    val vector: ImageVector by lazy {
        ImageVector.Builder(name, 24.dp, 24.dp, 24f, 24f)
            .addPath(PathParser().parsePathString(path).toNodes(), fill = SolidColor(Color.Black),
                pathFillType = androidx.compose.ui.graphics.PathFillType.EvenOdd)
            .build()
    }
}

@Composable
fun NicoIcon(
    symbol: NicoSymbol,
    modifier: Modifier = Modifier,
    tint: Color = LocalContentColor.current,
) {
    NicoIcon(symbol, description = null, modifier = modifier, tint = tint)
}

@Composable
fun NicoIcon(
    symbol: NicoSymbol,
    description: String?,
    modifier: Modifier = Modifier,
    tint: Color = LocalContentColor.current,
) {
    Icon(symbol.vector, contentDescription = description, modifier = modifier, tint = tint)
}
